package com.chosenplayer.tv.pairing

import android.graphics.Bitmap
import android.graphics.Color
import com.chosenplayer.tv.model.SourceType
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.atomic.AtomicBoolean

data class PairedServerPayload(
    val name: String,
    val type: SourceType,
    val url: String,
    val username: String,
    val password: String,
    val mac: String,
    val customEpgUrl: String,
    val customUserAgent: String
)

object QrCodeGenerator {
    fun generateBitmap(content: String, sizePx: Int = 420): Bitmap? {
        if (content.isBlank()) return null
        return runCatching {
            val hints = mapOf(
                EncodeHintType.MARGIN to 1,
                EncodeHintType.CHARACTER_SET to "UTF-8"
            )
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            val pixels = IntArray(sizePx * sizePx)
            for (y in 0 until sizePx) {
                val offset = y * sizePx
                for (x in 0 until sizePx) {
                    pixels[offset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
                }
            }
            Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).apply {
                setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx)
            }
        }.getOrNull()
    }
}

class PhonePairingServer(
    private val lang: String,
    private val onServerReceived: (PairedServerPayload) -> Unit
) {
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val running = AtomicBoolean(false)

    var pairingUrl: String = ""
        private set

    fun start(): String {
        stop()
        val ip = detectLanIpAddress()
        var bound: ServerSocket? = null
        for (port in 8765..8775) {
            try {
                bound = ServerSocket(port)
                break
            } catch (_: Exception) {
            }
        }
        val ss = bound ?: throw IllegalStateException("Could not open local pairing port")
        serverSocket = ss
        pairingUrl = "http://$ip:${ss.localPort}"
        running.set(true)

        acceptThread = Thread({
            while (running.get()) {
                try {
                    val client = ss.accept()
                    Thread { handleClient(client) }.start()
                } catch (_: Exception) {
                    if (!running.get()) break
                }
            }
        }, "ChosenQrPairingServer").apply {
            isDaemon = true
            start()
        }
        return pairingUrl
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptThread = null
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            runCatching {
                s.soTimeout = 8000
                val input = BufferedInputStream(s.getInputStream())
                val raw = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                var headerEnd = -1
                var contentLength = 0

                while (raw.size() < 65536) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    raw.write(buf, 0, n)
                    val bytes = raw.toByteArray()
                    if (headerEnd < 0) {
                        headerEnd = findHeaderEnd(bytes)
                        if (headerEnd >= 0) {
                            val headerStr = String(bytes, 0, headerEnd, Charsets.ISO_8859_1)
                            val clLine = headerStr.lines().firstOrNull { it.startsWith("Content-Length:", true) }
                            contentLength = clLine?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
                        }
                    }
                    if (headerEnd >= 0) {
                        val bodyLoaded = bytes.size - (headerEnd + 4)
                        if (bodyLoaded >= contentLength) break
                    }
                }

                val allBytes = raw.toByteArray()
                if (headerEnd < 0) return@runCatching
                val headerText = String(allBytes, 0, headerEnd, Charsets.ISO_8859_1)
                val firstLine = headerText.lines().firstOrNull().orEmpty()
                val parts = firstLine.split(' ')
                if (parts.size < 2) return@runCatching
                val method = parts[0].uppercase()
                val path = parts[1].substringBefore('?')

                if (method == "POST" && path == "/add") {
                    val bodyStart = headerEnd + 4
                    val bodyStr = if (bodyStart < allBytes.size) {
                        String(allBytes, bodyStart, allBytes.size - bodyStart, Charsets.UTF_8)
                    } else ""
                    val form = parseFormUrlEncoded(bodyStr)
                    val name = form["name"].orEmpty().trim()
                    val url = form["url"].orEmpty().trim()
                    val typeRaw = form["type"].orEmpty().trim().uppercase()
                    val sourceType = when (typeRaw) {
                        "STALKER" -> SourceType.STALKER
                        "M3U" -> SourceType.M3U
                        else -> SourceType.XTREAM
                    }
                    val mac = form["mac"].orEmpty().trim()
                    val user = form["username"].orEmpty().trim()
                    val pass = form["password"].orEmpty().trim()
                    val epg = form["epg"].orEmpty().trim()
                    val ua = form["ua"].orEmpty().trim()

                    if (url.isBlank()) {
                        writeHtml(s, 400, buildFormHtml(errorMsg = if (lang == "he") "יש להזין כתובת שרת (URL)" else "Please enter a Server URL"))
                        return@runCatching
                    }

                    onServerReceived(
                        PairedServerPayload(
                            name = name.ifBlank { "My IPTV" },
                            type = sourceType,
                            url = url,
                            username = user,
                            password = pass,
                            mac = mac,
                            customEpgUrl = epg,
                            customUserAgent = ua
                        )
                    )
                    writeHtml(s, 200, buildSuccessHtml(name.ifBlank { "My IPTV" }))
                } else {
                    writeHtml(s, 200, buildFormHtml(errorMsg = null))
                }
            }
        }
    }

    private fun findHeaderEnd(bytes: ByteArray): Int {
        for (i in 0 until bytes.size - 3) {
            if (bytes[i] == 13.toByte() && bytes[i + 1] == 10.toByte() &&
                bytes[i + 2] == 13.toByte() && bytes[i + 3] == 10.toByte()
            ) return i
        }
        return -1
    }

    private fun parseFormUrlEncoded(body: String): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for (pair in body.split('&')) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val k = runCatching { URLDecoder.decode(pair.substring(0, eq), "UTF-8") }.getOrDefault("")
            val v = runCatching { URLDecoder.decode(pair.substring(eq + 1), "UTF-8") }.getOrDefault("")
            if (k.isNotEmpty()) map[k] = v
        }
        return map
    }

    private fun writeHtml(socket: Socket, statusCode: Int, html: String) {
        val body = html.toByteArray(Charsets.UTF_8)
        val statusText = if (statusCode == 200) "200 OK" else "400 Bad Request"
        val hdr = "HTTP/1.1 $statusText\r\n" +
            "Content-Type: text/html; charset=UTF-8\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        val out = socket.getOutputStream()
        out.write(hdr.toByteArray(Charsets.ISO_8859_1))
        out.write(body)
        out.flush()
    }

    private fun buildFormHtml(errorMsg: String?): String {
        val isHe = lang.equals("he", true)
        val dir = if (isHe) "rtl" else "ltr"
        val title = if (isHe) "ChosenPlayer — הוספת שרת לטלוויזיה" else "ChosenPlayer — Add Server to TV"
        val sub = if (isHe) "הדבק את פרטי השרת מהטלפון והוא יישמר ויתחבר אוטומטית בטלוויזיה" else "Paste your IPTV details below to send directly to your Android TV"
        val errHtml = if (!errorMsg.isNullOrBlank()) "<div class='err'>$errorMsg</div>" else ""
        return """<!doctype html>
<html dir="$dir"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>$title</title>
<style>
body{margin:0;background:#0a0a0e;color:#f4f4f8;font-family:system-ui,-apple-system,Segoe UI,Roboto,sans-serif;padding:18px}
.card{max-width:460px;margin:0 auto;background:#14141b;border:1px solid #2e2e3d;border-radius:16px;padding:20px;box-shadow:0 12px 32px rgba(0,0,0,.5)}
h1{margin:0 0 6px;font-size:21px;color:#f6ce6e}
p{margin:0 0 16px;color:#a5a9bc;font-size:13px}
label{display:block;font-size:13px;font-weight:600;margin:12px 0 5px;color:#e4e7f2}
input,select{width:100%;box-sizing:border-box;padding:11px 12px;border-radius:10px;border:1px solid #353548;background:#0d0d13;color:#fff;font-size:15px}
input:focus,select:focus{outline:none;border-color:#e1485c}
button{width:100%;margin-top:18px;padding:13px;border:0;border-radius:12px;background:#e1485c;color:#fff;font-size:16px;font-weight:700;cursor:pointer}
.err{background:#521622;border:1px solid #e1485c;padding:10px;border-radius:10px;margin-bottom:12px;font-size:13px}
.hidden{display:none}
</style>
<script>
function syncFields(){
  var t=document.getElementById('type').value;
  document.getElementById('macBox').className=(t==='STALKER')?'':'hidden';
  document.getElementById('xtBox').className=(t==='XTREAM')?'':'hidden';
}
</script>
</head><body onload="syncFields()">
<div class="card">
<h1>👑 $title</h1>
<p>$sub</p>
$errHtml
<form method="POST" action="/add">
<label>${if (isHe) "סוג שרת" else "Server Type"}</label>
<select id="type" name="type" onchange="syncFields()">
  <option value="STALKER">Stalker / Ministra Portal (MAC)</option>
  <option value="XTREAM">Xtream Codes (User + Pass)</option>
  <option value="M3U">M3U Playlist URL</option>
</select>
<label>${if (isHe) "שם השרת" else "Server Name"}</label>
<input name="name" placeholder="My IPTV" required>
<label>${if (isHe) "כתובת שרת / פורטל (URL)" else "Portal / Server URL"}</label>
<input name="url" dir="ltr" placeholder="http://server.com:80/c/" required>
<div id="macBox">
  <label>${if (isHe) "כתובת MAC" else "MAC Address"}</label>
  <input name="mac" dir="ltr" placeholder="00:1A:79:XX:XX:XX">
</div>
<div id="xtBox" class="hidden">
  <label>${if (isHe) "שם משתמש" else "Username"}</label>
  <input name="username" dir="ltr">
  <label>${if (isHe) "סיסמה" else "Password"}</label>
  <input name="password" type="password" dir="ltr">
</div>
<label>${if (isHe) "כתובת EPG מותאמת (אופציונלי)" else "Custom EPG URL (Optional)"}</label>
<input name="epg" dir="ltr" placeholder="https://.../epg.xml.gz">
<label>${if (isHe) "User-Agent מותאם (אופציונלי)" else "Custom User-Agent (Optional)"}</label>
<input name="ua" dir="ltr" placeholder="VLC/3.0.20">
<button type="submit">${if (isHe) "שלח לטלוויזיה והתחבר 📺" else "Send to TV & Connect 📺"}</button>
</form>
</div></body></html>"""
    }

    private fun buildSuccessHtml(serverName: String): String {
        val isHe = lang.equals("he", true)
        val dir = if (isHe) "rtl" else "ltr"
        val heading = if (isHe) "השרת נשלח בהצלחה!" else "Server Sent to TV!"
        val msg = if (isHe) "השרת \"$serverName\" נוסף ל-ChosenPlayer בטלוויזיה ומתחבר עכשיו." else "\"$serverName\" was added to ChosenPlayer on your TV and is connecting now."
        val again = if (isHe) "הוסף שרת נוסף" else "Add Another Server"
        return """<!doctype html>
<html dir="$dir"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>$heading</title>
<style>
body{margin:0;background:#0a0a0e;color:#f4f4f8;font-family:system-ui,sans-serif;padding:24px;text-align:center}
.card{max-width:420px;margin:40px auto;background:#14141b;border:1px solid #22c55e;border-radius:16px;padding:26px}
h1{color:#4ade80;margin:0 0 10px;font-size:22px}
p{color:#cbd5e1;font-size:15px}
a{display:inline-block;margin-top:18px;padding:11px 22px;background:#e1485c;color:#fff;text-decoration:none;border-radius:10px;font-weight:700}
</style></head><body>
<div class="card"><h1>✓ $heading</h1><p>$msg</p><a href="/">$again</a></div>
</body></html>"""
    }

    companion object {
        fun detectLanIpAddress(): String {
            val candidates = ArrayList<String>()
            runCatching {
                val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
                while (ifaces.hasMoreElements()) {
                    val nif = ifaces.nextElement()
                    if (!nif.isUp || nif.isLoopback) continue
                    val addrs = nif.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            val host = addr.hostAddress ?: continue
                            if (host.startsWith("192.168.") || host.startsWith("10.") || host.startsWith("172.")) {
                                candidates.add(0, host)
                            } else {
                                candidates.add(host)
                            }
                        }
                    }
                }
            }
            return candidates.firstOrNull() ?: "127.0.0.1"
        }
    }
}
