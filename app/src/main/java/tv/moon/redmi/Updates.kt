package tv.moon.redmi

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

// An optional self-hosted feed. It neither uses the MoonTV session nor downloads OrionTV.
internal data class Release(val version: String, val code: Int, val apk: String, val sha: String) {
    companion object {
        fun parse(feed: String, data: JSONObject): Release {
            val base = feed.toHttpUrlOrNull() ?: error("Invalid feed")
            val target = base.resolve(data.str("downloadUrl"))
            val name = data.str("version")
            val number = data.optInt("versionCode")
            val digest = data.str("sha256").lowercase()
            require(target != null && target.scheme == base.scheme && target.host == base.host &&
                target.port == base.port && target.username.isEmpty() && target.password.isEmpty() &&
                target.encodedPath.endsWith(".apk") && digest.matches(Regex("[0-9a-f]{64}")) &&
                name.matches(Regex("[0-9.]{1,24}")) && number > 0) { "更新清单无效" }
            return Release(name, number, target.toString(), digest)
        }
    }
}

private val feedClient = publicHttp.newBuilder().followRedirects(false).followSslRedirects(false).build()
private val downloads = Mutex()

@Suppress("DEPRECATION")
private suspend fun Context.checkedApk(release: Release) = downloads.withLock {
    val folder = cacheDir.resolve("updates").apply { mkdirs() }
    val apk = File(folder, "update.apk")
    feedClient.read(Request.Builder().url(release.apk).build()) { response ->
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(32768)
        var length = 0L
        val input = response.body!!.byteStream()
        apk.outputStream().use { out ->
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                length += n
                require(length <= 40L shl 20) { "更新文件过大" }
                digest.update(buffer, 0, n)
                out.write(buffer, 0, n)
            }
        }
        require(digest.digest().toByteString().hex() == release.sha) { "更新文件校验失败" }
        val current = packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
        val candidate = packageManager.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNATURES)
        require(candidate != null && candidate.packageName == packageName && candidate.versionCode == release.code &&
            candidate.versionName == release.version && candidate.versionCode > current.versionCode &&
            !current.signatures.isNullOrEmpty() && current.signatures.contentEquals(candidate.signatures)) {
            "包名、版本或签名不匹配，已停止更新"
        }
        apk
    }
}

private fun MainActivity.installUpdate(release: Release) {
    var job: kotlinx.coroutines.Job? = null
    val panel = sheet { job?.cancel() }
    panel.text("更新至 ${release.version}", 39, 147, 466, 55, 30, bold = true)
    val status = panel.text("正在下载并验证签名…", 40, 221, 457, 106, 19, QUIET, lines = 3)
    val cancel = panel.action("取消", 40, 356, 217) { dismiss() }
    cancel.requestFocus()
    job = ui.launch {
        try {
            val file = withContext(Dispatchers.IO) { checkedApk(release) }
            status.text = "校验通过。继续后请在系统安装界面确认。"
            panel.action("继续安装", 275, 356, 219) {
                val uri = FileProvider.getUriForFile(this@installUpdate, "$packageName.updates", file)
                val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                runCatching { startActivity(intent) }.onFailure { note("系统无法打开安装程序，可改用 U 盘更新") }
            }.requestFocus()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { status.text = e.friendly() }
    }
}

internal fun MainActivity.checkUpdates(silent: Boolean = false) {
    val link = settings.getString("release-feed", "").orEmpty()
    if (link.isBlank()) {
        if (!silent) note("请先设置本项目的版本清单地址")
        return
    }
    if (silent && (!settings.getBoolean("auto-check", false) ||
        System.currentTimeMillis() - settings.getLong("last-check", 0L) < 43200000L)) return
    if (!silent) note("正在检查更新…")
    ui.launch {
        try {
            val release = feedClient.read(Request.Builder().url(link).build()) {
                val source = it.body!!.source()
                require(!source.request(16385)) { "更新清单过大" }
                Release.parse(link, JSONObject(source.readUtf8()))
            }
            if (settings.getString("release-feed", "") != link) return@launch
            settings.edit().putLong("last-check", System.currentTimeMillis()).apply()
            if (release.code <= BuildConfig.VERSION_CODE) {
                if (!silent) note("当前已是最新版本")
            } else if (silent) note("发现新版 ${release.version}，可在设置中更新")
            else choose("新版 ${release.version}", listOf("稍后", "下载并校验")) { i ->
                if (i == 1) installUpdate(release)
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { if (!silent) note(e.friendly()) }
    }
}

internal fun MainActivity.updateMenu(focus: Int = 0) {
    val current = settings.getString("release-feed", "").orEmpty()
    val auto = settings.getBoolean("auto-check", false)
    choose("客户端 ${BuildConfig.VERSION_NAME}", listOf("检查更新",
        "版本清单    " + if (current.isEmpty()) "未设置" else "已设置",
        "启动时检查    " + if (auto) "开启" else "关闭"), focusAt = focus) { choice ->
        when (choice) {
            0 -> checkUpdates()
            1 -> prompt("版本清单地址", "version.json 网址，留空停用", current, uri = true, back = { updateMenu(1) }) {
                try {
                    val address = if (it.isBlank()) "" else it.address()
                    require(address.isEmpty() || address.endsWith(".json")) { "请填写本项目的版本清单地址" }
                    settings.edit().putString("release-feed", address).remove("last-check").apply()
                    updateMenu(1)
                } catch (e: Exception) { note(e.friendly()) }
            }
            2 -> { settings.edit().putBoolean("auto-check", !auto).apply(); updateMenu(2) }
        }
    }
}
