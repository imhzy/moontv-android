package tv.moon.redmi

import android.graphics.Bitmap
import android.graphics.Color
import android.widget.ImageView
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.*
import java.io.Closeable
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.UUID
import org.json.JSONObject

/** One form, one submission, only while the QR sheet is visible. Never serves account data. */
private class PhoneInput : Closeable {
    private val path = "/${UUID.randomUUID()}"
    private val session = "moon_input=${UUID.randomUUID()}"
    @Volatile private var server: ServerSocket? = null
    @Volatile private var closed = false
    override fun close() {
        closed = true
        runCatching { server?.close() }
    }
    suspend fun receive(ready: suspend (Bitmap) -> Unit): String = withContext(Dispatchers.IO) {
        val addr = NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }.flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>().firstOrNull { it.isSiteLocalAddress }
            ?: error("LAN unavailable")
        ServerSocket(0, 3, addr).use { socket ->
            server = socket
            socket.soTimeout = 2000
            if (closed) throw CancellationException()
            val matrix = QRCodeWriter().encode("http://${addr.hostAddress}:${socket.localPort}$path",
                BarcodeFormat.QR_CODE, 420, 420)
            val pixels = IntArray(420 * 420) { if (matrix[it % 420, it / 420]) Color.BLACK else Color.WHITE }
            ready(Bitmap.createBitmap(pixels, 420, 420, Bitmap.Config.RGB_565))
            while (isActive && !closed) {
                val result = runCatching { socket.accept().use { serve(it) } }.getOrNull()
                if (!result.isNullOrBlank()) return@withContext result
            }
            throw CancellationException()
        }
    }
    private fun serve(client: Socket): String? {
        client.soTimeout = 1800
        val input = client.getInputStream().buffered()
        var budget = 8192
        fun line(): String = buildString {
            while (true) {
                check(budget-- > 0)
                val c = input.read()
                check(c >= 0)
                if (c == 10) break
                if (c != 13) append(c.toChar())
            }
        }
        val parts = line().split(" ")
        val route = parts.getOrNull(1) ?: return null
        var length = 0
        var paired = false
        while (true) {
            val header = line()
            if (header.isEmpty()) break
            if (header.startsWith("Content-Length:", true)) length = header.substringAfter(':').trim().toInt()
            if (header.startsWith("Cookie:", true))
                paired = header.substringAfter(':').split(';').any { it.trim() == session }
        }
        fun reply(text: String, type: String = "application/json", status: String = "200 OK") {
            val data = text.toByteArray()
            val cookie = if (route == path && parts.first() == "GET")
                "Set-Cookie: $session; Path=/; Max-Age=120; HttpOnly; SameSite=Strict\r\n" else ""
            val headers = "HTTP/1.1 $status\r\nContent-Type: $type; charset=utf-8\r\nCache-Control: no-store\r\n" +
                cookie + "Referrer-Policy: no-referrer\r\nX-Frame-Options: DENY\r\nConnection: close\r\n" +
                "Content-Length: ${data.size}\r\n\r\n"
            client.getOutputStream().apply { write(headers.toByteArray()); write(data); flush() }
        }
        if (route != path && (!paired || route !in setOf("/", "/message", "/handshake"))) {
            reply("{}", status = "403 Forbidden")
            return null
        }
        if (route == "/handshake" && parts.first() == "POST") {
            reply("""{"status":"ok"}""")
            return null
        }
        val value = if (parts.first() == "POST" && length in 1..8192) {
            val body = ByteArray(length)
            var n = 0
            while (n < length) {
                val count = input.read(body, n, length - n)
                if (count < 1) return null
                n += count
            }
            if (route == "/message") runCatching { JSONObject(String(body)).str("message").take(1024) }.getOrNull()
            else URLDecoder.decode(String(body).substringAfter("q=", ""), "UTF-8").trim().take(1024)
        } else null
        if (route == "/message") {
            if (value.isNullOrBlank()) reply("{}", status = "400 Bad Request")
            else reply("""{"status":"ok"}""")
            return value
        }
        val html = """<!doctype html><html lang="zh"><meta charset="UTF-8"><meta name="viewport" content="width=device-width">
            <title>MoonTV</title><style>body{background:#09111c;color:white;font:18px system-ui;margin:12vh 8%}
            input,button{display:block;width:100%;box-sizing:border-box;border-radius:16px;border:none;font:inherit;padding:18px;margin:20px 0}
            button{background:#72f2d6;color:#092023}small{color:#aec4d4}</style><h1>MoonTV</h1>""" +
            if (!value.isNullOrBlank()) "<p>已发送，请回到电视确认。</p>"
            else """<form method="post"><input autocomplete="off" required maxlength="1024" name="q" placeholder="输入文字或地址"><button>发送到电视</button></form>
                <small>仅在可信局域网使用。订阅链接含口令，账号密码请在电视上输入。</small>"""
        reply(html, "text/html")
        return value
    }
}

fun TvActivity.phone(back: (() -> Unit)? = null, onText: (String) -> Unit) {
    if (app.library != null && !settings.getBoolean("phone", true)) {
        note("请先在设置中开启手机输入")
        return
    }
    val input = PhoneInput()
    var job: Job? = null
    val panel = sheet(back) { input.close(); job?.cancel() }
    panel.text("手机输入", 40, 66, 462, 52, 32, bold = true)
    val status = panel.text("正在连接局域网…", 40, 130, 473, 64, 19, QUIET, lines = 2)
    val qr = panel.art(118, 210, 310, 310).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
    panel.action("关闭", 118, 562, 310) { dismiss(back = true) }.requestFocus()
    job = ui.launch {
        try {
            val value = withTimeoutOrNull(120000) {
                input.receive { code -> withContext(Dispatchers.Main) {
                    qr.setImageBitmap(code)
                    status.text = "仅在可信局域网使用，2 分钟内有效。\n账号密码请在电视上输入。"
                } }
            }
            dismiss()
            if (value != null) onText(value) else note("二维码已过期")
        } catch (_: CancellationException) { /* closed */ }
        catch (_: Exception) { status.text = "未找到可用的局域网，请检查网络连接。" }
        finally { input.close() }
    }
}
