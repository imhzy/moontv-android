package tv.moon.redmi

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal enum class AdPosition { START, MIDDLE, END }

internal data class AdBreak(val startUs: Long, val endUs: Long, val position: AdPosition) {
    val startMs get() = (startUs + 999) / 1000
    val endMs get() = (endUs + 999) / 1000
    operator fun contains(ms: Long) = ms in startMs until endMs
}

internal data class AdOptions(
    val enabled: Boolean = true,
    val start: Boolean = true,
    val middle: Boolean = true,
    val end: Boolean = true,
    val notify: Boolean = true
) {
    fun allows(part: AdBreak) = enabled && when (part.position) {
        AdPosition.START -> start
        AdPosition.MIDDLE -> middle
        AdPosition.END -> end
    }
}

/** Positions in the player, cloud history and user marks always stay on the source timeline. */
internal class AdSession(val breaks: List<AdBreak>, var options: AdOptions) {
    private val passed = mutableSetOf<AdBreak>()
    var last: AdBreak? = null
        private set

    fun next(ms: Long): AdBreak? = breaks.firstOrNull {
        ms in it && it !in passed && options.allows(it)
    }

    fun skipped(part: AdBreak) {
        passed.add(part)
        last = part
    }

    fun manualSeek(ms: Long) {
        // Never fight a viewer trying to inspect or replay a suspected ad.
        breaks.firstOrNull { ms in it }?.let { passed.add(it) }
    }

    fun commentTime(ms: Long): Long {
        var time = ms
        for (part in breaks) {
            if (part.startMs >= ms) break
            if (options.allows(part)) time -= minOf(ms, part.endMs) - part.startMs
        }
        return time
    }
}

/** Only an identical, isolated group of whole segments repeated within this VOD qualifies. */
internal object AdFilter {
    data class Segment(val url: String, val durationUs: Long, val discontinuity: Int)
    private data class Block(val start: Long, val end: Long, val first: Int, val parts: List<Segment>)
    private const val SECOND = 1_000_000L
    private const val MIN_GAP = 60 * SECOND

    fun detect(baseUri: String, segments: List<Segment>): List<AdBreak> {
        if (segments.size !in 30..20_000) return emptyList()
        val base = baseUri.toHttpUrlOrNull() ?: return emptyList()
        val folders = HashMap<String, String>()
        val totals = HashMap<String, Long>()
        fun directory(url: String): String? {
            val path = url.substringBefore('?').substringBefore('#')
            val prefix = path.substring(0, path.lastIndexOf('/') + 1)
            return folders.getOrPut(prefix) {
                if (folders.size >= 32) return null
                base.resolve(prefix.ifEmpty { "./" })?.toString() ?: return null
            }
        }

        // Delimit blocks by discontinuities, including the first and last playlist edges.
        var time = 0L
        var first = 0
        var from = 0L
        val blocks = mutableListOf<Block>()
        for ((i, s) in segments.withIndex()) {
            if (s.durationUs !in 1..(60 * SECOND) || s.url.isBlank() || s.url.length > 4096) return emptyList()
            val dir = directory(s.url) ?: return emptyList()
            totals[dir] = (totals[dir] ?: 0L) + s.durationUs
            time += s.durationUs
            if (segments.getOrNull(i + 1)?.discontinuity == s.discontinuity) continue
            if (time - from in 5 * SECOND..45 * SECOND && i + 1 - first in 2..30) {
                blocks.add(Block(from, time, first, segments.subList(first, i + 1)))
            }
            first = i + 1
            from = time
        }
        if (time < 600 * SECOND || blocks.size !in 2..256) return emptyList()
        val main = totals.maxByOrNull { it.value } ?: return emptyList()
        if (main.value * 10 < time * 9) return emptyList()

        // Keep the complete URLs (even queries) in the comparison. Never retain them in the result.
        val groups = blocks.groupBy { b -> b.parts.map { it.url to it.durationUs } }
        val result = mutableListOf<AdBreak>()
        for ((signature, copies) in groups) {
            if (copies.size !in 2..12 || signature.distinctBy { it.first }.size != signature.size) continue
            val folder = directory(signature.first().first) ?: continue
            if (folder == main.key || signature.any { directory(it.first) != folder }) continue
            if (totals[folder] != copies.sumOf { it.end - it.start }) continue
            // A block must interrupt the main stream directly, without other unrelated material.
            if (copies.any { block ->
                val after = block.first + block.parts.size
                (block.first > 0 && directory(segments[block.first - 1].url) != main.key) ||
                    (after < segments.size && directory(segments[after].url) != main.key)
            }) continue
            // A title card and closing credits could be identical. Demand an internal repeat
            // and stronger evidence for anything that would change the opening or ending.
            if (copies.none { it.start > 0 && it.end < time }) continue
            if ((copies.first().start == 0L || copies.last().end == time) && copies.size < 3) continue
            if (copies.zipWithNext().any { (a, b) -> b.start - a.end < MIN_GAP }) continue
            for (block in copies) {
                val position = when {
                    block.start == 0L -> AdPosition.START
                    block.end == time -> AdPosition.END
                    else -> AdPosition.MIDDLE
                }
                result.add(AdBreak(block.start, block.end, position))
            }
        }
        return result.sortedBy { it.startUs }
    }
}
