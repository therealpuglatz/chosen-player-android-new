package com.chosenplayer.tv.backup

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A page on the home network that moves one backup file between the TV and a phone, or shows it a report of faults.
 * Only encrypted backups are offered, and the random code in the address keeps other devices out.
 */
class BackupTransferServer(
    private val lang: String,
    /** The file to offer, or null to receive one. */
    private val fileToSend: File?,
    /** The text to show instead, for sending it on from the phone. */
    private val report: String? = null,
    /** Called on a network thread. Returns false when the text is not a backup. */
    private val onReceived: (String) -> Boolean
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val code = SecureRandom().let { random ->
        val letters = "23456789abcdefghjkmnpqrstuvwxyz" // without characters that look alike
        String(CharArray(6) { letters[random.nextInt(letters.length)] })
    }

    /** Returns the address for the phone, or an empty text when no port is free. */
    fun start(ip: String): String {
        val socket = (8765..8785).firstNotNullOfOrNull { port -> runCatching { ServerSocket(port) }.getOrNull() }
            ?: return ""
        serverSocket = socket
        running.set(true)
        Thread({
            while (running.get()) {
                try {
                    val client = socket.accept()
                    Thread { runCatching { client.use { handle(it) } } }.start()
                } catch (_: Exception) {
                    if (socket.isClosed) break
                }
            }
        }, "ChosenBackupTransfer").apply {
            isDaemon = true
            start()
        }
        return "http://$ip:${socket.localPort}/$code"
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    private fun handle(socket: Socket) {
        socket.soTimeout = 15_000
        val input = BufferedInputStream(socket.getInputStream())
        val out = socket.getOutputStream()
        val header = readHeader(input) ?: return
        val request = header.lineSequence().first().split(' ')
        if (request.size < 2) return
        val method = request[0].uppercase()
        val path = request[1].substringBefore('?').trimEnd('/')
        val length = header.lineSequence()
            .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
            ?.substringAfter(':')?.trim()?.toLongOrNull() ?: 0L

        when {
            method == "GET" && path == "/$code" ->
                respond(out, "200 OK", "text/html; charset=UTF-8", page().toByteArray(Charsets.UTF_8))

            method == "GET" && path == "/$code/file" && fileToSend != null ->
                respond(
                    out, "200 OK", "application/octet-stream", fileToSend.readBytes(),
                    "Content-Disposition: attachment; filename=\"${fileToSend.name}\"\r\n"
                )

            method == "GET" && path == "/$code/file" && report != null ->
                respond(
                    out, "200 OK", "text/plain; charset=UTF-8", report.toByteArray(Charsets.UTF_8),
                    "Content-Disposition: attachment; filename=\"chosen-player-report.txt\"\r\n"
                )

            method == "POST" && path == "/$code/file" && fileToSend == null && report == null -> {
                val accepted = length in 1L..BackupManager.MAX_FILE_BYTES.toLong() &&
                    onReceived(String(readBody(input, length.toInt()), Charsets.UTF_8))
                if (length > BackupManager.MAX_FILE_BYTES) discard(input, length)
                respondText(out, if (accepted) "200 OK" else "422 Unprocessable Entity", if (accepted) "ok" else "format")
            }

            else -> {
                discard(input, length)
                respondText(out, "404 Not Found", "")
            }
        }
    }

    // Closing the connection while the phone is still sending would hide the answer from it
    private fun discard(input: InputStream, length: Long) {
        val buf = ByteArray(65536)
        var left = minOf(length, 8L * BackupManager.MAX_FILE_BYTES)
        while (left > 0) {
            val n = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (n < 0) return
            left -= n
        }
    }

    private fun readHeader(input: InputStream): String? {
        val raw = ByteArrayOutputStream()
        var last = 0
        while (raw.size() < 16 * 1024) {
            val b = input.read()
            if (b < 0) return null
            raw.write(b)
            last = (last shl 8) or b
            if (last == 0x0D0A0D0A) return raw.toString("ISO-8859-1")
        }
        return null
    }

    private fun readBody(input: InputStream, length: Int): ByteArray {
        val body = ByteArray(length)
        var done = 0
        while (done < length) {
            val n = input.read(body, done, length - done)
            if (n < 0) throw EOFException()
            done += n
        }
        return body
    }

    private fun respondText(out: OutputStream, status: String, text: String) =
        respond(out, status, "text/plain; charset=UTF-8", text.toByteArray(Charsets.UTF_8))

    private fun respond(out: OutputStream, status: String, type: String, body: ByteArray, extra: String = "") {
        val header = "HTTP/1.1 $status\r\n" +
            "Content-Type: $type\r\n" +
            "Content-Length: ${body.size}\r\n" +
            extra +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        out.write(header.toByteArray(Charsets.ISO_8859_1))
        out.write(body)
        out.flush()
    }

    private fun page(): String {
        val he = lang.equals("he", ignoreCase = true)
        fun t(hebrew: String, english: String) = if (he) hebrew else english
        val content = if (report != null) {
            """<h1>${t("דוח תקלות", "Fault report")}</h1>
<p>${t("הורד את הקובץ ושלח אותו למי שמטפל בתקלה. שם המשתמש, הסיסמה וכתובת השרת שלך לא נמצאים בו. שמות הערוצים שפתחת כן נמצאים בו.", "Download the file and send it to whoever handles the fault. Your user name, password and server address are not in it. The names of the channels you opened are.")}</p>
<a class="btn" href="/$code/file">${t("הורד את הדוח", "Download the report")}</a>
<button class="btn second" id="copy">${t("העתק את הדוח", "Copy the report")}</button>
<p id="result"></p>
<textarea id="text" dir="ltr" readonly>${report.replace("&", "&amp;").replace("<", "&lt;")}</textarea>
<script>
document.getElementById('copy').onclick = function () {
  var text = document.getElementById('text');
  text.focus(); text.select(); text.setSelectionRange(0, text.value.length);
  document.getElementById('result').textContent = document.execCommand('copy') ? '${t("הדוח הועתק. אפשר להדביק אותו בהודעה.", "Copied. You can paste it into a message.")}'
    : '${t("ההעתקה לא הצליחה. הורד את הקובץ.", "Copying failed. Download the file.")}';
};
</script>"""
        } else if (fileToSend != null) {
            """<h1>${t("שמירת הגיבוי בטלפון", "Save the backup on your phone")}</h1>
<p>${t("הקובץ מוצפן ונפתח רק עם הסיסמה שבחרת בטלוויזיה.", "The file is encrypted and opens only with the password you chose on the TV.")}</p>
<a class="btn" href="/$code/file">${t("הורד את קובץ הגיבוי", "Download the backup file")}</a>
<p class="small">${t("אם הדפדפן מציג אזהרה על ההורדה, בחר לשמור את הקובץ.", "If the browser warns about the download, choose to keep the file.")}</p>"""
        } else {
            """<h1>${t("שחזור גיבוי לטלוויזיה", "Restore a backup to your TV")}</h1>
<p>${t("בחר את קובץ הגיבוי ששמרת. את הסיסמה מקלידים אחר כך בטלוויזיה.", "Choose the backup file you saved. You type the password on the TV afterwards.")}</p>
<input type="file" id="file">
<button class="btn" id="send">${t("שלח לטלוויזיה", "Send to the TV")}</button>
<p id="result"></p>
<script>
document.getElementById('send').onclick = function () {
  var file = document.getElementById('file').files[0], result = document.getElementById('result');
  if (!file) { result.textContent = '${t("בחר קובץ קודם", "Choose a file first")}'; return; }
  result.textContent = '${t("שולח...", "Sending...")}';
  fetch('/$code/file', { method: 'POST', body: file }).then(function (r) {
    result.textContent = r.ok ? '${t("הקובץ הגיע. המשך בטלוויזיה.", "The file arrived. Continue on the TV.")}'
      : '${t("זה לא קובץ גיבוי של Chosen Player לאנדרואיד.", "This is not a backup of Chosen Player for Android.")}';
  }).catch(function () { result.textContent = '${t("השליחה נכשלה. נסה שוב.", "Sending failed. Try again.")}'; });
};
</script>"""
        }
        return """<!doctype html>
<html dir="${if (he) "rtl" else "ltr"}"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Chosen Player</title>
<style>
body{margin:0;background:#0a0a0e;color:#f4f4f8;font-family:system-ui,-apple-system,Segoe UI,Roboto,sans-serif;padding:18px}
.card{max-width:460px;margin:0 auto;background:#14141b;border:1px solid #2e2e3d;border-radius:16px;padding:20px}
h1{margin:0 0 8px;font-size:21px;color:#f6ce6e}
p{color:#cbd5e1;font-size:15px}
.small{color:#a5a9bc;font-size:13px}
input{width:100%;box-sizing:border-box;margin:8px 0;color:#fff;font-size:15px}
.btn{display:block;width:100%;box-sizing:border-box;text-align:center;margin-top:14px;padding:13px;border:0;border-radius:12px;background:#e1485c;color:#fff;font-size:16px;font-weight:700;text-decoration:none}
.second{background:#2e2e3d}
textarea{width:100%;height:320px;box-sizing:border-box;margin-top:12px;background:#0a0a0e;color:#cbd5e1;border:1px solid #2e2e3d;border-radius:10px;font:12px monospace}
</style></head><body><div class="card">
$content
</div></body></html>"""
    }
}
