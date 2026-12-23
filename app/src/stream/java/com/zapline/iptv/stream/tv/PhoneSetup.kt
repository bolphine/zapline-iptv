package com.zapline.iptv.stream.tv

import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom
import kotlin.concurrent.thread

/**
 * Typing a 32-character API key with a TV remote is miserable, so the TV runs a tiny web page on the home
 * network while the setup screen is open: scan the QR code with a phone, paste the key and addon links there,
 * and they arrive on the TV. Nothing leaves the house; the page has a random one-time path so others on the
 * network can't use it, and the server stops when the screen closes.
 */
class PhoneSetup(private val ctx: Context?, private val current: () -> Pair<String, String>, private val address: String? = null, private val onSave: (key: String, addons: String) -> Unit) {
    private var server: ServerSocket? = null
    private val token = ByteArray(6).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    @Volatile var url: String? = null; private set

    fun start(): String? {
        if (server != null) return url
        val ip = address ?: ctx?.let { lanAddress(it) } ?: return null
        val s = try { ServerSocket(0, 8) } catch (_: Exception) { return null }
        server = s
        url = "http://$ip:${s.localPort}/$token"
        thread(isDaemon = true, name = "phone-setup") {
            while (!s.isClosed) {
                val c = try { s.accept() } catch (_: Exception) { break }
                thread(isDaemon = true) { try { handle(c) } catch (_: Exception) {} finally { try { c.close() } catch (_: Exception) {} } }
            }
        }
        return url
    }

    fun stop() { try { server?.close() } catch (_: Exception) {}; server = null }

    private fun handle(c: Socket) {
        c.soTimeout = 15_000
        val r = BufferedReader(InputStreamReader(c.getInputStream(), Charsets.UTF_8))
        val line = r.readLine() ?: return
        val (method, path) = line.split(' ').let { (it.getOrNull(0) ?: "") to (it.getOrNull(1) ?: "") }
        var length = 0
        while (true) {
            val h = r.readLine() ?: break
            if (h.isEmpty()) break
            if (h.startsWith("Content-Length:", ignoreCase = true)) length = h.substringAfter(':').trim().toIntOrNull() ?: 0
        }
        val out = c.getOutputStream()
        fun send(code: String, body: String) {
            val b = body.toByteArray(Charsets.UTF_8)
            out.write("HTTP/1.1 $code\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray())
            out.write(b); out.flush()
        }
        if (path.trimEnd('/') != "/$token") { send("404 Not Found", page("This link has expired. Open setup on the TV again.")); return }
        if (method == "POST") {
            val buf = CharArray(length.coerceAtMost(64_000)); var read = 0
            while (read < buf.size) { val n = r.read(buf, read, buf.size - read); if (n < 0) break; read += n }
            val form = String(buf, 0, read).split('&').mapNotNull { kv ->
                val i = kv.indexOf('='); if (i < 0) null else URLDecoder.decode(kv.substring(0, i), "UTF-8") to URLDecoder.decode(kv.substring(i + 1), "UTF-8")
            }.toMap()
            onSave(form["key"].orEmpty().trim(), form["addons"].orEmpty())
            send("200 OK", page("<h2>Sent to your TV ✓</h2><p>You can close this page.</p>"))
            return
        }
        val (key, addons) = current()
        send("200 OK", page("""
            <h2>Zapline Stream on your TV</h2>
            <form method="post">
              <label>Addon links (one per line)</label>
              <textarea name="addons" rows="5" placeholder="https://…/manifest.json">${esc(addons)}</textarea>
              <p class="hint">Your MediaFusion (or Torrentio, Comet…) link, set up with your debrid service.</p>
              <label>TorBox API key (optional)</label>
              <input name="key" value="${esc(key)}" placeholder="Only if your addon sends plain torrents" autocomplete="off">
              <button>Send to TV</button>
            </form>"""))
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;")

    private fun page(body: String) = """<!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1"><title>Zapline Stream</title>
        <style>body{background:#15131F;color:#EDEAF5;font:16px system-ui,sans-serif;margin:0;padding:24px;max-width:560px}
        h2{color:#7FD1C7}label{display:block;margin:18px 0 6px;color:#A49DB8}input,textarea{width:100%;box-sizing:border-box;background:#262236;color:#EDEAF5;border:1px solid #3A3450;border-radius:12px;padding:12px;font:15px monospace}
        button{margin-top:20px;width:100%;padding:14px;border:0;border-radius:26px;background:#7FD1C7;color:#15131F;font-weight:600;font-size:16px}.hint{color:#6F6888;font-size:13px}</style></head>
        <body>$body</body></html>"""

    companion object {
        /** This TV's address on the home network (Wi-Fi or Ethernet). */
        fun lanAddress(ctx: Context): String? {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val lp = cm.getLinkProperties(cm.activeNetwork) ?: return null
            return lp.linkAddresses.map { it.address }.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress
        }

        fun qr(text: String, size: Int = 512): ImageBitmap {
            val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
            val px = IntArray(size * size) { i -> if (m[i % size, i / size]) 0xFF15131F.toInt() else 0xFFFFFFFF.toInt() }
            return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888).asImageBitmap()
        }
    }
}
