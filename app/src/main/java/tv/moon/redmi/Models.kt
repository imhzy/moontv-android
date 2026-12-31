package tv.moon.redmi

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

fun String.address(): String {
    val raw = trim().trimEnd('/')
    val host = raw.substringBefore('/')
    val scheme = when {
        raw.contains("://") -> ""
        host.contains(':') || host.matches(Regex("[0-9.]+")) || host == "localhost" -> "http://"
        else -> "https://"
    }
    val url = (scheme + raw).toHttpUrlOrNull()
    require(raw.isNotEmpty() && url != null && url.username.isEmpty() && url.password.isEmpty() &&
        url.query == null && url.fragment == null) { "请输入有效的 HTTP 或 HTTPS 服务地址" }
    return url.toString().trimEnd('/')
}

fun JSONArray?.objects() = sequence {
    val array = this@objects ?: return@sequence
    for (i in 0 until array.length()) array.optJSONObject(i)?.let { yield(it) }
}

fun JSONArray?.strings(): List<String> = this?.let { array ->
    List(array.length()) { i -> if (array.isNull(i)) "" else array.optString(i) }
}.orEmpty()

fun JSONObject.str(key: String) = if (isNull(key)) "" else optString(key).trim()
fun clock(seconds: Long): String {
    val t = seconds.coerceAtLeast(0)
    return if (t >= 3600) String.format(Locale.US, "%d:%02d:%02d", t / 3600, t / 60 % 60, t % 60)
    else String.format(Locale.US, "%02d:%02d", t / 60, t % 60)
}

data class Film(
    val title: String, val poster: String = "", val year: String = "", val rate: String = "",
    val source: String = "", val id: String = "", val sourceName: String = "",
    val type: String = "", val desc: String = "",
    val urls: List<String> = emptyList(), val names: List<String> = emptyList(),
    val total: Int = urls.size, val episode: Int = 0, val seconds: Long = 0,
    val duration: Long = 0, val saved: Long = 0, val query: String = title,
    val savedLabel: String = ""
) {
    val guide by lazy(LazyThreadSafetyMode.NONE) { EpisodeGuide(this) }
    val lastLabel get() = savedLabel.ifBlank { "第 $episode 集" }
    val key get() = "$source+$id"
    val group get() = "$title\u0000$year"
    val identified get() = source.isNotBlank() && id.isNotBlank()
    val progress get() = if (duration > 0) (seconds.toFloat() / duration).coerceIn(0f, 1f) else 0f
    fun label(i: Int) = names.getOrNull(i).orEmpty().ifBlank { if (total == 1) "正片" else "第 ${i + 1} 集" }
    fun metadata() = listOf(year, type, sourceName, if (total > 1) "${if (urls.isEmpty()) total else guide.count} 集" else "")
        .filter(String::isNotBlank).joinToString("   ·   ")
    fun record(index: Int? = null, time: Long = 0, length: Long = 0): JSONObject = JSONObject().apply {
        put("title", title)
        put("cover", poster)
        put("year", year)
        put("source_name", sourceName.ifBlank { source })
        put("total_episodes", total)
        put("save_time", System.currentTimeMillis())
        put("search_title", query)
        if (index != null) {
            put("index", index + 1)
            names.getOrNull(index)?.takeIf { it.isNotBlank() }?.let {
                put("episode_title", it)
                put("episode_title_index", index + 1)
            }
            put("play_time", time.coerceAtLeast(0))
            put("total_time", length.coerceAtLeast(0))
        }
    }
    companion object {
        fun parse(o: JSONObject, key: String = ""): Film {
            val urls = o.optJSONArray("episodes").strings()
            return Film(
                title = o.str("title"), poster = o.str("poster").ifBlank { o.str("cover") },
                year = o.str("year").takeUnless { it == "unknown" }.orEmpty(),
                rate = o.str("rate"), source = key.substringBefore('+').ifBlank { o.str("source") },
                id = key.substringAfter('+', "").ifBlank { o.str("id") }, sourceName = o.str("source_name"),
                type = o.str("type_name").ifBlank { o.str("class") }, desc = o.str("desc"),
                urls = urls, names = o.optJSONArray("episodes_titles").strings(),
                total = o.optInt("total_episodes", urls.size),
                episode = o.optInt("index", o.optInt("watched_episodes")), seconds = o.optLong("play_time"),
                duration = o.optLong("total_time"), saved = o.optLong("save_time"),
                query = o.str("search_title").ifBlank { o.str("title") },
                savedLabel = if (o.optInt("episode_title_index", -1) == o.optInt("index", 0))
                    o.str("episode_title") else ""
            )
        }
    }
}

// Keep the backend's indices immutable. Display order and automatic advancement are
// independent of the raw array, which can start with extras or contain repeat entries.
class EpisodeGuide(private val film: Film) {
    private val indices = film.urls.indices
    private val numbered = sortedMapOf<Int, Int>()
    private val duplicates = mutableSetOf<Int>()
    private val extras = mutableListOf<Int>()
    private val main: List<Int>
    val order: List<Int>
    val start get() = order.firstOrNull() ?: 0
    val count get() = main.size
    val description get() = if (main.size == order.size) "${order.size} 集"
        else "${main.size} 集    ·    ${order.size - main.size} 个附加条目"
    init {
        for (i in indices) {
            val n = number(film.names.getOrNull(i))
            when {
                n == null -> extras.add(i)
                n in numbered -> duplicates.add(i)
                else -> numbered[n] = i
            }
        }
        // Do not reorder a list of unnumbered shows, chapters or split episodes.
        if (numbered.isEmpty() || numbered.size == 1 && duplicates.isNotEmpty()) {
            numbered.clear()
            duplicates.clear()
            extras.clear()
            main = indices.toList()
        } else main = numbered.values.toList()
        order = main + extras + duplicates
    }
    fun label(i: Int) = film.label(i) + if (i in duplicates) " · 备用" else ""
    fun extra(i: Int) = i in extras
    fun adjacent(i: Int, delta: Int): Int? {
        if (extra(i)) return extras.getOrNull(extras.indexOf(i) + delta)
        val canonical = if (i in duplicates) numbered[number(film.label(i))] ?: i else i
        val pos = main.indexOf(canonical)
        return if (pos == -1) null else main.getOrNull(pos + delta)
    }
    private fun match(label: String, fallback: Int): Int? {
        if (label.isNotBlank()) {
            val exact = film.names.indexOf(label)
            if (exact in indices) return exact
            val n = number(label)
            if (n != null) return if (numbered.isEmpty()) main.getOrNull(n - 1) else numbered[n]
            if (isSpecial(label)) return null
        }
        return main.getOrNull(fallback)
    }
    fun corresponding(from: Film, index: Int): Int? {
        if (from.key == film.key && index in indices) return index
        return match(from.names.getOrNull(index).orEmpty(), index)
    }
    fun resume(history: Film?): Int? {
        if (history == null || history.episode < 1) return null
        val raw = history.episode - 1
        // OrionTV or the web client can change only index/time and preserve unknown fields.
        if (history.key == film.key && raw in indices) return raw
        return match(history.savedLabel, raw)
    }
    companion object {
        private val ordinal = Regex("""^(?:第|EP?|S\d+E)?\s*0*(\d{1,4})\s*[集话期]?$""", RegexOption.IGNORE_CASE)
        fun number(label: String?) = label?.let { ordinal.matchEntire(it.trim()) }
            ?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
        private val special = Regex("^(彩蛋|花絮|预告|幕后|特辑|先导|番外|片花|加更|特别篇|SP[0-9])", RegexOption.IGNORE_CASE)
        fun isSpecial(label: String) = special.containsMatchIn(label.trim())
    }
}

data class Skip(val enabled: Boolean = false, val intro: Int = 0, val outro: Int = 0) {
    fun json(): JSONObject = JSONObject().put("enable", enabled).put("intro_time", intro).put("outro_time", -outro)
    companion object {
        fun parse(o: JSONObject?) = if (o == null) Skip() else Skip(
            o.optBoolean("enable"), o.optInt("intro_time").coerceAtLeast(0),
            (-o.optInt("outro_time")).coerceAtLeast(0)
        )
    }
}

data class Channel(val name: String, val group: String, val url: String, val logo: String)
fun channels(text: String, address: String): List<Channel> = buildList {
    val group = Regex("""group-title="([^"]*)"""", RegexOption.IGNORE_CASE)
    val logo = Regex("""tvg-logo="([^"]*)"""", RegexOption.IGNORE_CASE)
    var info: String? = null
    for (s in text.lineSequence()) {
        val line = s.trim()
        if (line.startsWith("#EXTINF:", true)) info = line
        else if (info != null && line.isNotEmpty() && !line.startsWith("#")) {
            val url = address.toHttpUrlOrNull()?.resolve(line)?.toString()
            if (url != null) add(Channel(info.substringAfterLast(',').trim().ifBlank { "频道 ${size + 1}" },
                group.find(info)?.groupValues?.get(1).orEmpty().ifBlank { "其他" },
                url, logo.find(info)?.groupValues?.get(1).orEmpty()))
            info = null
            if (size >= 5000) break
        }
    }
}

data class Queue(
    val sources: List<Film>, val current: Film, val index: Int, val startMs: Long = 0,
    val channels: List<Channel> = emptyList()
)
