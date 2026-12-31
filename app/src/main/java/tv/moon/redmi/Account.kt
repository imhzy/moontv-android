package tv.moon.redmi

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import coil.ImageLoader
import coil.disk.DiskCache
import coil.memory.MemoryCache
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class MoonApp : Application() {
    val prefs by lazy { getSharedPreferences("moon", MODE_PRIVATE) }
    val vault by lazy { Vault(prefs) }
    val economy by lazy {
        val am = getSystemService(ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo().also(am::getMemoryInfo)
        am.isLowRamDevice || am.memoryClass <= 128 || info.totalMem < 2304L * 1024 * 1024
    }
    val jobs = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    var library: Library? = null
    var queue: Queue? = null
    val covers by lazy {
        ImageLoader.Builder(this)
            .memoryCache { MemoryCache.Builder(this).maxSizeBytes((if (economy) 10 else 28) * 1024 * 1024).build() }
            .diskCache { DiskCache.Builder().directory(cacheDir.resolve("posters")).maxSizeBytes(96L shl 20).build() }
            .okHttpClient(publicHttp.newBuilder().addInterceptor { chain ->
                val req = chain.request()
                val direct = chain.proceed(req)
                // Most posters are served directly. Only retry an inaccessible poster via MoonTV.
                val api = library?.api
                if (direct.isSuccessful || api == null || api.subscribed) direct else {
                    direct.close()
                    api.http.newCall(okhttp3.Request.Builder().url(api.imageLink(req.url.toString())).build()).execute()
                }
            }.build()).build()
    }
}

// The localstorage backend puts the password inside its cookie. Keep cookies only in memory.
class Vault(private val prefs: SharedPreferences) {
    private val alias = "moontv-account-v1"
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
    fun save(login: Login) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val data = JSONArray(listOf(login.base, login.user, login.password, login.subscription)).toString().toByteArray()
        val encrypted = cipher.iv + cipher.doFinal(data)
        prefs.edit().putString("account", Base64.encodeToString(encrypted, Base64.NO_WRAP)).apply()
    }
    fun restore(): Login? {
        val stored = prefs.getString("account", null) ?: return null
        val data = Base64.decode(stored, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, 12))
        val fields = JSONArray(String(cipher.doFinal(data, 12, data.size - 12), Charsets.UTF_8))
        return Login(fields.getString(0), fields.getString(1), fields.getString(2), fields.optString(3, ""))
    }
    fun clear() = prefs.edit().remove("account").apply()
}

enum class Shelf(val path: String, val field: String, val title: String) {
    RECENT("playrecords", "record", "最近播放"), SAVED("favorites", "favorite", "我的收藏"),
    FOLLOW("followings", "following", "追更"), SKIP("skipconfigs", "config", "片头片尾")
}

class Library(private val app: MoonApp, val api: MoonApi) {
    val remote = api.cloud
    private val owner = if (remote || api.subscribed) api.login.user else ""
    private val scopeId = UUID.nameUUIDFromBytes("${api.base}\u0000${api.storage}\u0000$owner".toByteArray())
    val prefs: SharedPreferences = app.getSharedPreferences("library-$scopeId", Context.MODE_PRIVATE)
    val selected get() = prefs.getString("sources", "").orEmpty()
    val danmakuBase get() = prefs.getString("danmaku", "").orEmpty().ifEmpty { api.discovered }.ifEmpty { api.base }
    private val locks = Shelf.entries.associateWith { Mutex() }
    private val historyLock = Mutex()
    private fun data(shelf: Shelf) = JSONObject(prefs.getString(shelf.path, "{}")!!)
    private fun dirty(shelf: Shelf) = prefs.getStringSet("pending-${shelf.path}", emptySet()).orEmpty().toMutableSet()

    @Synchronized fun films(shelf: Shelf): List<Film> {
        val map = data(shelf)
        return map.keys().asSequence().mapNotNull { k -> map.optJSONObject(k)?.let { Film.parse(it, k) } }
            .filter { it.identified && it.title.isNotEmpty() }.sortedByDescending { it.saved }.toList()
    }
    @Synchronized fun item(shelf: Shelf, key: String) = data(shelf).optJSONObject(key)
    @Synchronized fun put(shelf: Shelf, key: String, value: JSONObject?) {
        require('+' in key && key != "+")
        val map = data(shelf)
        if (value == null) map.remove(key) else map.put(key, value)
        val edit = prefs.edit().putString(shelf.path, map.toString())
        if (remote) edit.putStringSet("pending-${shelf.path}", dirty(shelf).apply { add(key) })
        edit.apply()
        if (remote) app.jobs.launch { runCatching { flush(shelf) } }
    }

    // A new seek can arrive during upload. Only acknowledge the version that was actually sent.
    private suspend fun flush(shelf: Shelf) = locks.getValue(shelf).withLock {
        for (k in dirty(shelf)) {
            val value = item(shelf, k)
            api.update("/api/${shelf.path}", value?.let { JSONObject().put("key", k).put(shelf.field, it) },
                if (value == null) k else null)
            synchronized(this) {
                if (item(shelf, k)?.toString() == value?.toString()) {
                    prefs.edit().putStringSet("pending-${shelf.path}", dirty(shelf).apply { remove(k) }).apply()
                }
            }
        }
    }

    suspend fun sync(shelf: Shelf) {
        if (!remote) return
        withContext(Dispatchers.IO) {
            flush(shelf)
            locks.getValue(shelf).withLock {
                val cloud = JSONObject(api.get("/api/${shelf.path}"))
                synchronized(this@Library) {
                    val local = data(shelf)
                    for (k in dirty(shelf)) cloud.put(k, local.optJSONObject(k))
                    prefs.edit().putString(shelf.path, cloud.toString()).apply()
                }
            }
        }
    }

    suspend fun syncFavorite(key: String) {
        if (!remote) return
        val shelf = Shelf.SAVED
        locks.getValue(shelf).withLock {
            if (key in dirty(shelf)) return@withLock
            val value = api.favorite(key)
            synchronized(this@Library) {
                if (key !in dirty(shelf)) {
                    val all = data(shelf)
                    if (value == null) all.remove(key) else all.put(key, value)
                    prefs.edit().putString(shelf.path, all.toString()).apply()
                }
            }
        }
    }

    suspend fun clear(shelf: Shelf) = locks.getValue(shelf).withLock {
        require(shelf == Shelf.RECENT || shelf == Shelf.SAVED)
        val before = data(shelf)
        if (remote) api.update("/api/${shelf.path}", null)
        synchronized(this@Library) {
            val now = data(shelf)
            val pending = dirty(shelf)
            for (key in before.keys()) {
                if (now.optJSONObject(key)?.toString() == before.optJSONObject(key)?.toString()) {
                    now.remove(key)
                    pending.remove(key)
                }
            }
            prefs.edit().putString(shelf.path, now.toString())
                .putStringSet("pending-${shelf.path}", pending).apply()
        }
    }

    fun history() = JSONArray(prefs.getString("history", "[]")!!).strings()
    suspend fun history(keyword: String? = null, clear: Boolean = false, remove: String? = null) = historyLock.withLock {
        val entries = when {
            clear -> emptyList()
            remove != null -> history().filterNot { it == remove }
            keyword != null -> (listOf(keyword) + history().filterNot { it == keyword }).take(20)
            else -> history()
        }
        if (!remote) prefs.edit().putString("history", JSONArray(entries).toString()).apply()
        if (remote) {
            if (clear) api.update("/api/searchhistory", null)
            else if (remove != null) api.update("/api/searchhistory", null, remove)
            else if (keyword != null) api.update("/api/searchhistory", JSONObject().put("keyword", keyword))
            val fromServer = JSONArray(api.get("/api/searchhistory")).strings()
            prefs.edit().putString("history", JSONArray(fromServer).toString()).apply()
        }
    }
}
