package tv.moon.redmi

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.ByteString.Companion.decodeBase64
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

// A TVBox URL grants access to a list of sources, never to a MoonTV user session.
class Login(val base: String, val user: String, val password: String, val subscription: String = "") {
    val isBox get() = subscription.isNotEmpty()
    companion object {
        private const val CONFIG = "/api/tvbox/config"
        fun parse(raw: String, username: String = "", password: String = ""): Login {
            val parsed = raw.trim().toHttpUrlOrNull()
            if (parsed == null || !parsed.encodedPath.trimEnd('/').endsWith(CONFIG))
                return Login(raw.address(), username.trim(), password)
            require(parsed.username.isEmpty() && parsed.password.isEmpty() && parsed.fragment == null) {
                "订阅链接格式不正确"
            }
            val server = parsed.newBuilder().query(null).build().toString().trimEnd('/').removeSuffix(CONFIG)
            val name = parsed.queryParameter("un")?.replace(' ', '+')?.decodeBase64()?.utf8().orEmpty()
                .takeIf { it.length <= 128 && it.none { ch -> ch.isISOControl() || ch == '\uFFFD' } }.orEmpty()
            // A manually entered account password explicitly chooses account mode.
            val user = username.trim().ifBlank { name }
            return if (password.isNotEmpty()) Login(server, user, password)
            else Login(server, name, "", parsed.toString())
        }
    }
}

private data class Site(val key: String, val name: String, val endpoint: HttpUrl)
private fun Response.smallJson(max: Long = 4L shl 20): JSONObject {
    val source = body!!.source()
    if (source.request(max + 1)) throw IOException("响应过大")
    return JSONObject(source.readUtf8().removePrefix("\uFEFF"))
}

internal object Cms {
    private val html = Regex("<[^>]{1,512}>")
    private val spaces = Regex("\\s+")
    private val year = Regex("\\d{4}")
    private val fallback = Regex("""https?://[^\s"'<>#]+?\.m3u8(?:\?[^\s"'<>#]*)?""", RegexOption.IGNORE_CASE)
    private val allowed = setOf("m3u8", "mp4", "mpd", "mkv", "webm", "ts")
    private fun clean(text: String) = text.replace(html, " ").replace("&nbsp;", " ").replace("&amp;", "&")
        .replace(spaces, " ").trim()

    fun film(o: JSONObject, key: String, name: String, query: String): Film {
        var urls = emptyList<String>()
        var labels = emptyList<String>()
        val content = o.str("vod_content")
        for (line in o.str("vod_play_url").splitToSequence("$$$")) {
            val entries = line.splitToSequence('#').mapNotNull { part ->
                val raw = part.trim()
                val bare = raw.startsWith("http://") || raw.startsWith("https://")
                val link = (if (bare) raw else raw.substringAfter('$', "")).trim().toHttpUrlOrNull() ?: return@mapNotNull null
                if (link.encodedPath.substringAfterLast('.').lowercase() !in allowed) return@mapNotNull null
                (if (bare) "" else raw.substringBefore('$').trim()) to link.toString()
            }.take(4000).toList()
            if (entries.size > urls.size) {
                urls = entries.map { it.second }
                labels = entries.map { it.first }
            }
        }
        if (urls.isEmpty()) urls = fallback.findAll(content).mapNotNull { it.value.toHttpUrlOrNull()?.toString() }
            .distinct().take(4000).toList()
        return Film(clean(o.str("vod_name")), o.str("vod_pic"), year.find(o.str("vod_year"))?.value.orEmpty(),
            source = key, id = o.str("vod_id"), sourceName = name, type = o.str("type_name").ifBlank { o.str("vod_class") },
            desc = clean(content.take(6000)).take(1500), urls = urls, names = labels, query = query)
    }
}

class TvBox {
    private var sites = emptyList<Site>()
    private val workers = Semaphore(5)
    private val recent = ConcurrentHashMap<String, Int>()
    private val http = publicHttp.newBuilder().connectTimeout(4, TimeUnit.SECONDS)
        .callTimeout(9, TimeUnit.SECONDS).build()
    val sources get() = sites.map { it.key to it.name }

    suspend fun connect(transport: OkHttpClient, login: Login) {
        val payload = try {
            transport.read(Request.Builder().url(login.subscription).build()) { it.smallJson(1L shl 20) }
        } catch (e: ServiceError) {
            throw when (e.status) {
                400, 401, 403 -> ServiceError(e.status, "订阅未开启或链接已失效，请重新复制 TVBox 链接")
                else -> e
            }
        }
        sites = payload.optJSONArray("sites").objects().mapNotNull { s ->
            val id = s.str("key")
            val endpoint = s.str("api").toHttpUrlOrNull() ?: return@mapNotNull null
            if (s.optInt("type") != 1 || s.optInt("searchable", 1) == 0 || id.isBlank() || id == "douban_custom" ||
                '+' in id || ',' in id || endpoint.username.isNotEmpty() || endpoint.password.isNotEmpty()) return@mapNotNull null
            Site(id, s.str("name").ifEmpty { id }, endpoint)
        }.distinctBy { it.key }.take(100).toList()
        require(sites.isNotEmpty()) { "订阅没有可搜索的 JSON 片源" }
    }

    private suspend fun request(site: Site, query: String, id: String? = null, page: Int = 1): Pair<Int, List<Film>> {
        // Build from the upstream URL only. No auth cookie, subscription parameters or referer.
        val uri = site.endpoint.newBuilder().setQueryParameter("ac", "videolist").apply {
            if (id == null) setQueryParameter("wd", query) else setQueryParameter("ids", id)
            if (page > 1) setQueryParameter("pg", page.toString())
        }.build()
        val req = Request.Builder().url(uri).header("Accept", "application/json")
            .header("User-Agent", "Mozilla/5.0 (Android TV) AppleWebKit/537.36 Chrome/122.0.0.0 Safari/537.36").build()
        return workers.withPermit {
            http.read(req) {
                val data = it.smallJson()
                val films = data.optJSONArray("list").objects().take(100)
                    .map { obj -> Cms.film(obj, site.key, site.name, query) }
                    .filter { f -> f.identified && f.title.isNotBlank() &&
                        if (id != null) f.id == id else f.title.contains(query, ignoreCase = true) }
                    .toList()
                data.optInt("pagecount", 1) to films
            }
        }
    }

    suspend fun detail(f: Film): Film {
        val site = sites.firstOrNull { it.key == f.source } ?: throw ServiceError(404, "订阅已移除此片源")
        val film = request(site, f.query, f.id).second.firstOrNull() ?: throw ServiceError(404, "片源未返回详情")
        return film.copy(rate = f.rate, poster = film.poster.ifBlank { f.poster })
    }

    suspend fun search(query: String, selected: String, onBatch: (List<Film>) -> Unit): List<Film> = coroutineScope {
        val enabled = selected.split(',').toSet()
        val targets = sites.filter { selected.isBlank() || it.key in enabled }
            .sortedByDescending { recent[it.key] ?: 0 }
        require(targets.isNotEmpty()) { "选中的片源已移除，请在设置中重新选择" }
        val batches = targets.map { site ->
            async {
                val seen = linkedMapOf<String, Film>()
                var reached = false
                try {
                    for (page in 1..3) {
                        val (pages, films) = request(site, query, page = page)
                        reached = true
                        recent[site.key] = if (films.isEmpty()) 1 else 2
                        val fresh = films.filter { it.key !in seen }.distinctBy { it.key }
                            .sortedByDescending { it.title.equals(query, ignoreCase = true) }
                        if (fresh.isEmpty()) break
                        fresh.forEach { seen[it.key] = it }
                        onBatch(fresh)
                        if (page >= pages) break
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { if (!reached) recent[site.key] = -1 }
                if (reached) seen.values.toList() else null
            }
        }.awaitAll().filterNotNull()
        if (batches.isEmpty()) throw ServiceError(503, "片源均未响应，请检查网络或改用 MoonTV 账号登录")
        batches.flatten()
    }
}
