package tv.moon.redmi

import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Request
import java.util.concurrent.TimeUnit

// Only inspect playlists when the viewer opens a source picker. A variant's advertised
// size is an upper bound. The player reports the actual decoded dimensions separately.
object StreamInfo {
    private val http = publicHttp.newBuilder().callTimeout(4, TimeUnit.SECONDS).build()
    private val slots = Semaphore(2)
    private val resolution = Regex("""RESOLUTION\s*=\s*\d+x(\d+)""", RegexOption.IGNORE_CASE)
    fun maxHeight(playlist: String): Int? = playlist.lineSequence()
        .filter { it.trimStart().startsWith("#EXT-X-STREAM-INF:", true) }
        .mapNotNull { resolution.find(it)?.groupValues?.get(1)?.toIntOrNull() }
        .maxOrNull()

    suspend fun probe(link: String): String? {
        if (!link.substringBefore('?').endsWith(".m3u8", ignoreCase = true)) return null
        return slots.withPermit {
            val start = System.nanoTime()
            val req = Request.Builder().url(link).header("User-Agent", "MoonTV/1.0 (Android TV)").build()
            http.read(req) { response ->
                val source = response.body!!.source()
                source.request(65536)
                val header = source.readUtf8(minOf(65536L, source.buffer.size))
                if (!header.trimStart().startsWith("#EXTM3U")) return@read null
                val ms = (System.nanoTime() - start) / 1_000_000
                val format = maxHeight(header)?.let { "${it}p" } ?: "HLS"
                "$format   ·   $ms ms"
            }
        }
    }
}
