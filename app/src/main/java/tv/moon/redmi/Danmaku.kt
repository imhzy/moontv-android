package tv.moon.redmi

import kotlinx.coroutines.CancellationException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import java.io.IOException
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.Reader

data class Comment(val ms: Long, val mode: Int, val color: Int, val text: String)
data class Track(val id: String, val title: String)
data class Series(val title: String, val tracks: List<Track>) {
    fun forEpisode(number: Int): Track? {
        val regular = tracks.filterNot { EpisodeGuide.isSpecial(it.title) }
        val numbered = regular.filter { it.number > 0 }
        return if (numbered.isEmpty()) regular.getOrNull(number - 1)
            else numbered.firstOrNull { it.number == number }
    }
}

private val Track.number get() = Danmaku.episode(title, -1)

// Remember the actual episode picked by the viewer, even in a reversed or sparse list.
internal class TrackSelection(private val series: Series, private val row: Int, private val episode: Int) {
    fun resolve(current: Int): Track? {
        val anchor = series.tracks[row]
        if (current == episode) return anchor
        if (EpisodeGuide.isSpecial(anchor.title)) return null
        val delta = current - episode
        if (anchor.number > 0) return series.forEpisode(anchor.number + delta)
        return series.tracks.getOrNull(row + delta)?.takeIf { it.number == 0 && !EpisodeGuide.isSpecial(it.title) }
    }
}

object Danmaku {
    private const val LIMIT = 40000
    private val seasonRe = Regex("""(?:season\s*|(?<![a-z])S)(\d{1,2})(?!\d)|第\s*([0-9一二三四五六七八九十两]+)\s*季""", RegexOption.IGNORE_CASE)
    private fun seasonNumber(title: String): Int {
        val match = seasonRe.find(title) ?: return 1
        val value = match.groupValues[1].ifEmpty { match.groupValues[2] }.replace("两", "二")
        value.toIntOrNull()?.let { return it.coerceAtLeast(1) }
        fun digit(s: String) = "零一二三四五六七八九".indexOf(s).coerceAtLeast(0)
        if ('十' !in value) return digit(value).coerceAtLeast(1)
        return digit(value.substringBefore('十')).coerceAtLeast(1) * 10 + digit(value.substringAfter('十'))
    }
    private val numberRe = Regex("""(?:第\s*|EP?\s*|^\s*)(\d{1,4})(?:\s*[集话期]|\b)""", RegexOption.IGNORE_CASE)
    private val onlyNumber = Regex("""(?:^|\D)(\d{1,4})(?:[集话期]|$)""")
    fun episode(label: String, index: Int) =
        (numberRe.find(label) ?: onlyNumber.find(label))?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 } ?: index + 1

    fun fileName(film: Film, index: Int, platform: String): String {
        val season = seasonNumber(film.title)
        val number = episode(film.label(index), index)
        return "${film.title} S${season}E$number" + if (platform.isNotBlank()) " @$platform" else ""
    }

    private fun comment(time: Double?, mode: Int?, color: Int?, text: String): Comment? {
        if (time == null || !time.isFinite() || time < 0 || time > 86400 || text.isBlank()) return null
        val msg = text.trim().replace('\n', ' ').replace('\r', ' ').take(96)
        return Comment((time * 1000).toLong(), mode ?: 1, (color ?: 0xffffff) or -0x1000000, msg)
    }

    fun xml(reader: Reader): List<Comment> {
        val parser = XmlPullParserFactory.newInstance().newPullParser()
        if (parser.getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL)) {
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        }
        parser.setInput(reader)
        val out = ArrayList<Comment>()
        while (parser.next() != XmlPullParser.END_DOCUMENT && out.size < LIMIT) {
            if (parser.eventType != XmlPullParser.START_TAG || parser.name != "d") continue
            val parts = parser.getAttributeValue(null, "p")?.split(',', limit = 5) ?: continue
            if (parts.size < 4) continue
            comment(parts[0].toDoubleOrNull(), parts[1].toIntOrNull(), parts[3].toIntOrNull(), parser.nextText())
                ?.let(out::add)
        }
        return out.apply { sortBy { it.ms } }
    }

    fun json(text: String): List<Comment> {
        val obj = JSONObject(text)
        val array = obj.optJSONArray("comments") ?: obj.optJSONArray("data")
        return array.objects().mapNotNull { c ->
            val p = c.str("p").split(',', limit = 4)
            val time = c.str("t").toDoubleOrNull() ?: c.str("time").toDoubleOrNull() ?: p[0].toDoubleOrNull()
            comment(time, p.getOrNull(1)?.toIntOrNull() ?: c.optInt("type", 1),
                p.getOrNull(2)?.toIntOrNull() ?: c.optInt("color", 0xffffff), c.str("m").ifEmpty { c.str("text") })
        }.take(LIMIT).sortedBy { it.ms }.toList()
    }
}

class DanmakuApi(base: String, api: MoonApi) {
    private val root = base.address()
    private val http = if (root == api.base) api.http else publicHttp

    suspend fun search(query: String): List<Series> = http.read(Request.Builder()
        .url(url(root, "/api/v2/search/episodes", "anime" to query)).build()) {
        JSONObject(it.body!!.string()).optJSONArray("animes").objects().map { o ->
            val tracks = o.optJSONArray("episodes").objects().map { e ->
                Track(e.str("episodeId"), e.str("episodeTitle"))
            }.filter { t -> t.id.isNotEmpty() }.toList()
            Series(listOf(o.str("animeTitle"), o.str("typeDescription")).filter { s -> s.isNotBlank() }
                .joinToString(" · "), tracks)
        }.filter { s -> s.tracks.isNotEmpty() }.toList()
    }

    private suspend fun match(film: Film, index: Int, platform: String, number: Int): Track? {
        val name = Danmaku.fileName(film, index, platform)
        val body = JSONObject().put("fileName", name).toString().toRequestBody("application/json".toMediaType())
        return http.read(Request.Builder().url("$root/api/v2/match").post(body).build()) {
            val result = JSONObject(it.body!!.string())
            if (!result.optBoolean("isMatched", true)) return@read null
            val candidates = result.optJSONArray("matches").objects()
                .map { o -> Track(o.str("episodeId"), o.str("episodeTitle")) }
                .filter { t -> t.id.isNotBlank() && !EpisodeGuide.isSpecial(t.title) }.toList()
            candidates.firstOrNull { t -> t.number == number }
                ?: candidates.firstOrNull { t -> t.number == 0 }
        }
    }

    // null means no track matched. An empty list means a track exists but has no comments.
    internal suspend fun automatic(film: Film, index: Int, platform: String, preferred: Track? = null): List<Comment>? {
        val number = Danmaku.episode(film.label(index), index)
        val tried = mutableSetOf<String>()
        var empty = false
        var failure: Exception? = null
        suspend fun <T> attempt(block: suspend () -> T): T? = try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = e
            null
        }
        suspend fun comments(track: Track?): List<Comment>? {
            if (track == null || !tried.add(track.id)) return null
            val items = attempt { load(track) } ?: return null
            if (items.isEmpty()) empty = true
            return items.takeIf { it.isNotEmpty() }
        }
        comments(preferred)?.let { return it }
        comments(attempt { match(film, index, platform, number) })?.let { return it }
        fun key(title: String) = title.filterNot { it.isWhitespace() }.lowercase()
        val title = key(film.title)
        val results = attempt { search(film.title) }.orEmpty()
        for (series in results) {
            if (key(series.title.substringBefore(" · ")) != title) continue
            comments(series.forEpisode(number))?.let { return it }
            if (tried.size >= 4) break
        }
        if (empty) return emptyList()
        failure?.let { if (it !is ServiceError || it.status !in listOf(404, 405)) throw it }
        return null
    }

    suspend fun load(track: Track): List<Comment> {
        require(track.id.matches(Regex("[a-zA-Z0-9_-]+"))) { "无效的弹幕编号" }
        suspend fun read(format: String) = http.read(Request.Builder()
            .url("$root/api/v2/comment/${track.id}?format=$format").build()) {
            // Stream XML without retaining the payload and the decoded strings simultaneously.
            val source = object : ForwardingSource(it.body!!.source()) {
                private var count = 0L
                override fun read(sink: Buffer, byteCount: Long): Long {
                    val n = super.read(sink, byteCount)
                    if (n > 0) count += n
                    if (count > (16L shl 20)) throw IOException("弹幕文件过大")
                    return n
                }
            }.buffer()
            source.request(64)
            val head = source.peek().readUtf8(minOf(64, source.buffer.size)).trimStart()
            if (head.startsWith("{") || it.body!!.contentType()?.subtype?.contains("json") == true) {
                if (source.request((4L shl 20) + 1)) throw IOException("JSON 弹幕文件过大")
                Danmaku.json(source.readUtf8())
            } else Danmaku.xml(source.inputStream().bufferedReader())
        }
        return try { read("xml") } catch (e: CancellationException) { throw e }
        catch (e: Exception) { read("json") }
    }
}

// All scrolling comments share a pixel speed. A lane is reusable as soon as its trailing
// edge enters the screen. Fixed comments reserve the whole lane for their lifetime.
class Timeline {
    class Glyph(val comment: Comment, val lane: Int, val w: Float, val fixed: Boolean, val until: Long)
    val active = ArrayList<Glyph>()
    private var rows = LongArray(0)
    private var last = -1L
    private var cursor = 0
    var items: List<Comment> = emptyList()
        set(value) { field = value; reset() }
    val nextTime get() = items.getOrNull(cursor)?.ms
    fun reset() {
        last = -1
        cursor = 0
        rows.fill(0)
        active.clear()
    }
    fun advance(now: Long, lanes: Int, width: Int, crossing: Long, measure: (String) -> Float) {
        if (lanes != rows.size) { rows = LongArray(lanes); reset() }
        val seek = last < 0 || now < last || now - last > 1000
        if (seek) {
            reset()
            val lower = (now - crossing * 2).coerceAtLeast(0)
            var right = items.size
            while (cursor < right) {
                val mid = (cursor + right) ushr 1
                if (items[mid].ms < lower) cursor = mid + 1 else right = mid
            }
        }
        last = now
        var i = active.lastIndex
        while (i >= 0) {
            if (active[i].until <= now) active.removeAt(i)
            i--
        }
        while (cursor < items.size && items[cursor].ms <= now) {
            val c = items[cursor++]
            val fixed = c.mode == 4 || c.mode == 5
            var lane = -1
            for (l in rows.indices) {
                val j = if (c.mode == 4) rows.lastIndex - l else l
                if (rows[j] > c.ms) continue
                if (fixed && active.any { it.lane == j && it.until > c.ms }) continue
                lane = j
                break
            }
            if (lane < 0) continue
            val w = measure(c.text)
            if (w > width) continue
            val end = c.ms + if (fixed) 4000L else (crossing * (1f + w / width)).toLong()
            rows[lane] = if (fixed) end else c.ms + (crossing * (w / width + 0.022f)).toLong()
            if (end > now) active.add(Glyph(c, lane, w, fixed, end))
        }
    }
}
