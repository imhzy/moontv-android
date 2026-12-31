package tv.moon.redmi

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.CancellationException
import okio.ByteString.Companion.encodeUtf8
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ServiceError(val status: Int, message: String) : IOException(message)

private val jsonType = "application/json; charset=utf-8".toMediaType()
val publicHttp = OkHttpClient.Builder().connectTimeout(7, TimeUnit.SECONDS)
    .readTimeout(18, TimeUnit.SECONDS).callTimeout(35, TimeUnit.SECONDS).build()

fun url(base: String, path: String, vararg args: Pair<String, String>): String =
    (base + path).toHttpUrl().newBuilder().apply {
        for ((key, value) in args) addQueryParameter(key, value)
    }.build().toString()

// Run parsing on OkHttp's dispatcher. Cancelling a TV screen also closes its response body.
suspend fun <T> OkHttpClient.read(req: Request, parse: (Response) -> T): T = suspendCancellableCoroutine { cont ->
    val call = newCall(req)
    cont.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) cont.resumeWithException(e)
        }
        override fun onResponse(call: Call, response: Response) {
            try {
                val result = response.use {
                    if (!it.isSuccessful) {
                        val error = when (it.code) {
                            401 -> "登录已失效，请核对账号和密码"
                            403 -> "当前账号无权访问"
                            404 -> "没有找到对应资源"
                            in 300..399 -> "服务发生重定向，请填写最终地址并检查后台密码配置"
                            else -> "服务器返回 ${it.code}"
                        }
                        throw ServiceError(it.code, error)
                    }
                    parse(it)
                }
                if (cont.isActive) cont.resume(result)
            } catch (e: Exception) {
                if (cont.isActive) cont.resumeWithException(e)
            }
        }
    })
}

class MoonApi(val login: Login) {
    val base = login.base
    private val box = if (login.isBox) TvBox() else null
    val subscribed get() = box != null
    val cloud get() = !subscribed && storage != "localstorage"
    val subscriptionSize get() = box?.sources?.size ?: 0
    private val origin = base.toHttpUrl()
    private val transport = publicHttp.newBuilder().followRedirects(false).followSslRedirects(false).build()
    @Volatile private var token = ""
    @Volatile var storage = "localstorage"
        private set
    @Volatile var site = "MoonTV"
        private set
    @Volatile var discovered = ""
        private set

    // A dedicated, origin-locked client. Never send the MoonTV cookie to a media CDN.
    val http = transport.newBuilder().addInterceptor { chain ->
        val request = chain.request()
        val target = request.url
        check(origin.host == target.host && origin.port == target.port && origin.scheme == target.scheme)
        val prior = token
        fun signed() = if (token.isBlank()) request else request.newBuilder().header("Cookie", token).build()
        val response = chain.proceed(signed())
        if (response.code != 401 || subscribed) response else {
            response.close()
            synchronized(this) { if (token == prior) authenticate() }
            chain.proceed(signed())
        }
    }.build()

    private fun authenticate() {
        val payload = JSONObject().put("username", login.user).put("password", login.password)
        val req = Request.Builder().url("$base/api/login").post(payload.toString().toRequestBody(jsonType)).build()
        transport.newCall(req).execute().use {
            if (!it.isSuccessful) throw ServiceError(it.code, if (it.code == 401 || it.code == 400)
                "账号或密码不正确" else "登录失败，请检查服务地址（${it.code}）")
            if (!JSONObject(it.body!!.string()).optBoolean("ok")) throw ServiceError(401, "登录失败")
            val auth = Cookie.parseAll(req.url, it.headers).firstOrNull { c -> c.name == "auth" }
            if (auth == null || auth.value.isEmpty()) throw ServiceError(401, "后台没有返回登录凭据，请检查 PASSWORD 设置")
            token = "auth=${auth.value}"
        }
    }

    suspend fun connect() {
        if (box != null) {
            box.connect(transport, login)
            storage = "tvbox"
            site = "MoonTV · TVBox"
            return
        }
        transport.read(Request.Builder().url("$base/api/server-config").build()) {
            val cfg = JSONObject(it.body!!.string())
            storage = cfg.str("StorageType").lowercase().ifEmpty { throw IOException("未识别到 MoonTV 服务") }
            site = cfg.str("SiteName").ifEmpty { "MoonTV" }
            discovered = cfg.str("DanmakuApiBaseUrl")
            if (storage != "localstorage" && login.user.isEmpty()) throw IllegalArgumentException("这个服务需要用户名")
            authenticate()
        }
    }

    suspend fun discoverDanmaku(): String {
        if (discovered.isEmpty()) {
            val page = if (subscribed) "$base/login" else "$base/"
            discovered = http.read(Request.Builder().url(page).build()) { res ->
                val source = res.body!!.source()
                // RUNTIME_CONFIG is injected in <head>. Never execute scripts from the server.
                source.request(131072)
                val head = source.readUtf8(minOf(131072L, source.buffer.size))
                val raw = head.substringAfter("window.RUNTIME_CONFIG", "").substringAfter('=', "").trimStart()
                if (raw.startsWith('{')) JSONObject(raw).str("DANMU_API_BASE_URL") else ""
            }
        }
        if (discovered.startsWith('/')) discovered = origin.resolve(discovered)?.toString().orEmpty()
        return discovered.trimEnd('/')
    }

    fun imageLink(poster: String) = url(base, "/api/image-proxy", "url" to poster)
    suspend fun get(path: String, vararg args: Pair<String, String>) =
        http.read(Request.Builder().url(url(base, path, *args)).build()) { it.body!!.string() }

    suspend fun update(path: String, body: JSONObject?, key: String? = null) {
        check(!subscribed)
        val param = if (path == "/api/searchhistory") "keyword" else "key"
        val endpoint = if (key == null) base + path else url(base, path, param to key.also { require(it.isNotBlank()) })
        val req = Request.Builder().url(endpoint).apply {
            if (body == null) delete() else post(body.toString().toRequestBody(jsonType))
        }.build()
        http.read(req) { Unit }
    }

    private suspend fun feed(endpoint: String) = http.read(Request.Builder().url(endpoint).build()) {
        JSONObject(it.body!!.string()).optJSONArray("list").objects().map { o -> Film.parse(o) }
            .filter { f -> f.title.isNotBlank() }.toList()
    }

    suspend fun browse(kind: String, tag: String, offset: Int): List<Film> {
        val varietyRegion = when (tag) {
            "国内综艺" -> "中国大陆"
            "韩国综艺" -> "韩国"
            "日本综艺" -> "日本"
            "欧美综艺" -> "欧美"
            else -> null
        }
        if (!subscribed && varietyRegion == null) {
            try {
                val films = feed(url(base, "/api/douban", "type" to kind, "tag" to tag,
                    "pageSize" to if (tag == "top250") "25" else "24", "pageStart" to offset.toString()))
                if (films.isNotEmpty() || offset > 0 || tag == "top250") return films
            } catch (e: ServiceError) {
                if (tag == "top250" || e.status !in 500..599) throw e
            }
        }
        // The deployed TVBox categories handler can return 500 when fetching its own origin.
        // Its public recommends endpoint accepts these same category selectors directly.
        require(tag != "top250") { "Top 250 需要登录 MoonTV 账号" }
        val args = mutableListOf("kind" to kind, "start" to offset.toString(), "limit" to "24")
        if (varietyRegion != null) {
            args.add("category" to "综艺")
            args.add("region" to varietyRegion)
        } else when (tag) {
            "热门" -> Unit
            "最新" -> args.add("sort" to "time")
            "华语", "欧美", "韩国", "日本" -> args.add("region" to tag)
            else -> args.add("category" to tag)
        }
        return feed(url(base, "/api/douban/recommends", *args.toTypedArray()))
    }

    fun pageStep(tag: String, received: Int) =
        if (subscribed || (tag.endsWith("综艺") && tag != "综艺")) 24 else received

    suspend fun sources() = box?.sources ?: JSONArray(get("/api/search/resources")).objects()
        .map { it.str("key") to it.str("name") }.filter { it.first.isNotBlank() }.toList()

    suspend fun search(query: String, selected: String = "", onBatch: (List<Film>) -> Unit = {}): List<Film> {
        if (box != null) return box.search(query, selected, onBatch)
        return try {
            stream(query, selected, onBatch)
        } catch (e: ServiceError) {
            if (e.status !in listOf(400, 404, 405, 422)) throw e
            val sources = selected.split(',').toSet()
            val list = JSONObject(get("/api/search", "q" to query)).optJSONArray("results").objects()
                .map { Film.parse(it).copy(query = query) }
                .filter { it.identified && (selected.isBlank() || it.source in sources) }.distinctBy { it.key }.toList()
            if (list.isNotEmpty()) onBatch(list)
            list
        }
    }

    private suspend fun stream(query: String, selected: String, onBatch: (List<Film>) -> Unit): List<Film> {
        val args = mutableListOf("q" to query, "stream" to "1", "timeout" to "10")
        if (selected.isNotBlank()) args.add("sources" to selected)
        val sources = selected.split(',').toSet()
        val req = Request.Builder().url(url(base, "/api/search", *args.toTypedArray())).build()
        return http.read(req) { res ->
            val out = linkedMapOf<String, Film>()
            val input = res.body!!.source()
            val tail = "{\"aggregatedResults\"".encodeUtf8()
            while (!input.exhausted()) {
                if (out.isNotEmpty() && input.rangeEquals(0, tail)) break
                val line = input.readUtf8Line() ?: break
                if (line.isBlank()) continue
                val data = JSONObject(line)
                val entries = data.optJSONArray("pageResults") ?: data.optJSONArray("results")
                    ?: data.optJSONArray("aggregatedResults") ?: continue
                val batch = entries.objects().map { Film.parse(it).copy(query = query) }
                    .filter { it.identified && it.title.isNotBlank() && !out.containsKey(it.key) &&
                        (selected.isBlank() || it.source in sources) }
                    .onEach { out[it.key] = it }.toList()
                if (batch.isNotEmpty()) onBatch(batch)
            }
            out.values.toList()
        }
    }

    suspend fun searchOne(title: String, source: String): List<Film> {
        if (box != null) return box.search(title, source) {}.filter { it.title == title }
        return try {
            val data = get("/api/search/one", "q" to title, "resourceId" to source, "timeout" to "8")
            JSONObject(data).optJSONArray("results").objects().map { Film.parse(it) }
                .filter { it.source == source && it.title == title && it.identified }.toList()
        } catch (e: ServiceError) {
            if (e.status == 404) emptyList() else throw e
        }
    }

    suspend fun detail(f: Film): Film {
        val direct = try {
            box?.detail(f) ?: http.read(Request.Builder().url(url(base, "/api/detail",
                "source" to f.source, "id" to f.id)).build()) {
                Film.parse(JSONObject(it.body!!.string()), f.key)
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (e is ServiceError && e.status in 401..403) throw e
            null
        }
        val result = direct?.takeIf { it.urls.isNotEmpty() }
            ?: searchOne(f.title, f.source).firstOrNull { it.key == f.key && it.urls.isNotEmpty() }
            ?: throw ServiceError(404, "原片源暂无可用剧集")
        return result.copy(title = result.title.ifBlank { f.title }, rate = f.rate, query = f.query,
            poster = result.poster.ifBlank { f.poster }, year = result.year.ifBlank { f.year })
    }

    suspend fun favorite(key: String): JSONObject? {
        require(cloud && key.isNotBlank())
        val raw = get("/api/favorites", "key" to key)
        return if (raw.trim() == "null") null else JSONObject(raw)
    }

    suspend fun logout() {
        if (!subscribed) update("/api/logout", JSONObject())
        token = ""
    }
}

suspend fun playlist(address: String): List<Channel> =
    publicHttp.read(Request.Builder().url(address).build()) {
        val source = it.body!!.source()
        require(!source.request(4L * 1024 * 1024 + 1)) { "频道列表超过 4 MB" }
        channels(source.readUtf8(), it.request.url.toString())
    }
