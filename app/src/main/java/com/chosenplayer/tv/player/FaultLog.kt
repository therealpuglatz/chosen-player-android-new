package com.chosenplayer.tv.player

import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * What happened while channels were opened, so that a viewer can send it when something does not play.
 * It is kept only on the device. The details of the subscription are hidden before a line is written.
 */
object FaultLog {
    private const val MAX_LINES = 500
    private const val MAX_LINE = 1_200
    private const val MAX_WORDS = 300
    private const val SERVER = "[server]"

    private val lines = ArrayDeque<String>()
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "FaultLog").apply { isDaemon = true } }
    @Volatile private var file: File? = null
    @Volatile private var words: Set<String> = emptySet()
    @Volatile private var hosts: List<String> = emptyList() // the longest first

    /** The run before this one ended with a fault that was written here. */
    @Volatile var closedByFault = false
        private set

    fun open(folder: File, version: String) {
        val saved = File(folder, "fault-log.txt")
        val old = runCatching { saved.readLines() }.getOrDefault(emptyList())
        closedByFault = old.drop(old.indexOfLast { STARTED in it } + 1).any { FAULT in it }
        synchronized(lines) {
            lines.clear()
            lines.addAll(old.takeLast(MAX_LINES - 1))
        }
        file = saved
        add("$STARTED, version $version")
    }

    /** User names, passwords, MAC addresses and the hosts of the servers. A word that was hidden once stays hidden. */
    @Synchronized
    fun hide(secrets: Collection<String>, serverHosts: Collection<String>) {
        // A shorter word would also hide ordinary numbers. Those are hidden by their place in the address.
        val long = secrets.map { it.trim() }.filter { it.length >= 4 }
        words = words + long + long.map { URLEncoder.encode(it, "UTF-8") }
        val named = serverHosts.map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }
        hosts = (hosts + named + named.mapNotNull { domainOf(it) }).distinct().sortedByDescending { it.length }
    }

    /** In a playlist the user name and the password are only a part of the addresses, and the server may print them in its answer. */
    @Synchronized
    fun hidePartsOf(url: String) {
        if (words.size > MAX_WORDS) return
        val parts = url.substringBefore('?').substringAfter("://", "").split('/').drop(1).dropLast(1)
        words = words + parts.filter { part ->
            part.length in 4..19 && part.lowercase(Locale.ROOT) !in KNOWN_FOLDERS && (part.length >= 6 || part.any { it.isDigit() })
        }
    }

    /** Providers play from other names of the same domain. */
    private fun domainOf(host: String): String? {
        val names = host.split('.')
        if (names.size < 3 || names.last().all { it.isDigit() }) return null
        val count = if (names[names.size - 2] in setOf("co", "com", "org", "net", "gov", "ac", "edu")) 3 else 2
        return names.takeLast(count).joinToString(".").takeIf { names.size > count }
    }

    /** Never throws: a report must not be the reason that something does not play. */
    fun add(text: String) {
        runCatching {
            val time = SimpleDateFormat("dd/MM HH:mm:ss.SSS", Locale.US).format(Date())
            val line = "$time  " + clean(text).take(MAX_LINE)
            synchronized(lines) {
                lines.addAll(line.split('\n'))
                while (lines.size > MAX_LINES) lines.removeFirst()
            }
        }
    }

    /** Called when the app is about to fall. The first reason is the important one, and it is the last in a long text. */
    fun addFault(error: Throwable, about: String) {
        add("$FAULT $about")
        val chain = generateSequence(error) { it.cause }.take(8).toList()
        if (chain.size > 1) lined(chain.last(), 14)
        lined(error, 40)
    }

    private fun lined(error: Throwable, count: Int) = error.stackTraceToString().lines().filter { it.isNotBlank() }.take(count).forEach { add("$FAULT $it") }

    fun save() {
        runCatching { writer.execute { saveNow() } }
    }

    fun saveNow() {
        val target = file ?: return
        val text = text()
        runCatching {
            synchronized(writer) {
                val part = File(target.path + ".part")
                part.writeText(text)
                if (!part.renameTo(target)) {
                    target.delete()
                    part.renameTo(target)
                }
            }
        }
    }

    /** Cleaned once more: a server may have been added after a line was written. */
    fun text(): String = synchronized(lines) { lines.toList() }.joinToString("\n") { clean(it) }

    fun last(count: Int): List<String> = synchronized(lines) { lines.takeLast(count) }.map { clean(it) }

    /** What is known about the last closing, for a photo of the screen. */
    fun aboutClosing(count: Int, isFault: Boolean): List<String> {
        val all = synchronized(lines) { lines.toList() }
        // Of the last run that has such lines
        fun linesWith(mark: String): List<String> {
            val end = all.indexOfLast { mark in it }
            if (end < 0) return emptyList()
            return all.subList(all.subList(0, end).indexOfLast { STARTED in it } + 1, end + 1).filter { mark in it }
        }
        val told = linesWith("closed by the system:")
        val fault = if (isFault) linesWith(FAULT) else emptyList()
        return (fault.take((count - minOf(told.size, 4)).coerceAtLeast(0)) + told).take(count).map { clean(it) }
    }

    private const val STARTED = "---- the app started"
    private const val FAULT = "closed by a fault:"

    // ==================== HIDING ====================

    private val ADDRESS = Regex("[a-zA-Z][a-zA-Z0-9+.-]*://[^\\s\"'<>]+")
    private val LONG_CODE = Regex("[A-Za-z0-9_%+~-]{20,}")
    private val URI_IN_TAG = Regex("URI=\"([^\"]*)\"")
    private val KNOWN_FOLDERS = setOf("live", "movie", "series", "timeshift", "play", "hls", "streaming", "stalker_portal", "portal", "server", "video", "stream", "ch")
    private val KNOWN_VALUES = setOf("extension", "output", "type")

    fun clean(text: String): String {
        var out = ADDRESS.replace(text.replace("\\/", "/")) { cleanUrl(it.value) }
        for (host in hosts) out = out.replace(host, SERVER, ignoreCase = true)
        for (word in words) out = out.replace(word, "***", ignoreCase = true)
        return LONG_CODE.replace(out) { hideCode(it.value) }
    }

    private fun hideCode(text: String) = if (text.count { it.isDigit() } >= 3) "***" else text

    /** Keeps the kind of the address. What may be a user name, a password or a key becomes a star. */
    fun cleanUrl(url: String): String {
        val scheme = url.substringBefore("://", "")
        val rest = if (scheme.isEmpty()) url else url.substringAfter("://")
        val place = rest.substringBefore('#')
        val host = if (scheme.isEmpty()) "" else place.substringBefore('?').substringBefore('/').substringAfterLast('@')
        val path = if (scheme.isEmpty()) place.substringBefore('?') else place.substringBefore('?').substringAfter('/', "")
        val query = place.substringAfter('?', "")

        val parts = path.split('/')
        val first = parts.indexOfFirst { it.isNotEmpty() }
        val shown = parts.mapIndexed { i, part ->
            when {
                part.isEmpty() -> ""
                i == parts.lastIndex -> lastPart(part)
                i == first && part.lowercase(Locale.ROOT) in KNOWN_FOLDERS -> part
                else -> "*"
            }
        }.joinToString("/")
        val values = query.split('&').filter { it.isNotEmpty() }.joinToString("&") {
            val name = it.substringBefore('=')
            if (name.lowercase(Locale.ROOT) in KNOWN_VALUES) it else if ('=' in it) "$name=*" else "*"
        }
        val start = when {
            scheme.isEmpty() -> ""
            host.substringBefore(':').lowercase(Locale.ROOT) in hosts ->
                "$scheme://$SERVER" + (host.substringAfter(':', "").takeIf { it.isNotEmpty() }?.let { ":$it" } ?: "")
            else -> "$scheme://$host"
        } + if (scheme.isNotEmpty() && '/' in place) "/" else ""
        return start + shown + if (values.isEmpty()) "" else "?$values"
    }

    private fun lastPart(part: String): String {
        val name = part.substringBeforeLast('.')
        val ending = part.substringAfterLast('.', "")
        return when {
            ending.isEmpty() -> if (part.all { it.isDigit() }) part else "*"
            ending.length > 5 -> "*"
            name.length >= 16 && name.any { it.isDigit() } -> "*.$ending"
            else -> part
        }
    }

    /** The beginning of an answer that is text. In a list of parts every line without # is an address. */
    fun cleanAnswer(text: String): String =
        if (!text.trimStart('\uFEFF', ' ', '\r', '\n').startsWith("#EXT")) clean(text).replace(IP) { "[ip]" }
        else text.lines().joinToString("\n") { line ->
            when {
                line.isBlank() -> ""
                line.startsWith("#") -> clean(URI_IN_TAG.replace(line) { "URI=\"${cleanUrl(it.groupValues[1])}\"" })
                else -> cleanUrl(line.trim())
            }
        }

    private val IP = Regex("\\b\\d{1,3}(\\.\\d{1,3}){3}\\b")

    fun hostOf(url: String): String = runCatching {
        URI(url.trim().let { if ("://" in it) it else "http://$it" }.substringBefore('?')).host
    }.getOrNull().orEmpty()

    // ==================== WHAT CAME ====================

    /** In words: a list, a page, a transport stream and where it begins. */
    fun describeBytes(bytes: ByteArray, isCut: Boolean = false): String {
        if (bytes.isEmpty()) return "nothing"
        if (bytes.size > 1 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte()) return "packed (gzip)"
        val start = bytes.take(300)
        if (start.none { it in 0..8 || it in 14..31 }) {
            // Half an address or half a name at the end would not be recognized
            val text = String(bytes, Charsets.UTF_8).let { if (isCut) it.substring(0, it.lastIndexOfAny(charArrayOf('\n', ' ', '"', '<', '>')).coerceAtLeast(0)) else it }
            return "text:\n" + cleanAnswer(text).take(900).trim()
        }
        for (size in listOf(188, 192, 204)) for (from in 0 until minOf(size, bytes.size)) {
            val packets = generateSequence(from) { it + size }.takeWhile { it < bytes.size }.toList()
            if (packets.size >= 3 && packets.all { bytes[it] == 0x47.toByte() }) return "transport stream from byte $from, packets of $size"
        }
        // A short answer may be a key
        if (bytes.size < 188) return "${bytes.size} bytes that are not text"
        return "not known, begins with " + bytes.take(16).joinToString(" ") { "%02x".format(it) }
    }
}

/** Counts what a transport stream really carries. A sound that is announced and never comes keeps the player waiting. */
class TransportProbe {
    private val packet = ByteArray(188)
    private var filled = 0
    private var total = 0L
    private var tablePid = -1
    private val kinds = LinkedHashMap<Int, Int>()
    private val counts = HashMap<Int, Int>()

    // Of a H264 video: without pictures that a decoder may begin from, nothing is shown
    private var pictures = 0
    private var idr = 0
    private var full = 0
    private var marked = 0
    private var delimiters = 0

    @Synchronized
    fun feed(data: ByteArray, offset: Int, length: Int) {
        if (total > ENOUGH) return
        total += length
        var at = offset
        val end = offset + length
        while (at < end) {
            if (filled == 0 && data[at] != 0x47.toByte()) { at++; continue }
            val n = minOf(188 - filled, end - at)
            System.arraycopy(data, at, packet, filled, n)
            filled += n
            at += n
            if (filled == 188) {
                filled = 0
                runCatching { onPacket() }
            }
        }
    }

    private fun u(i: Int) = packet[i].toInt() and 0xFF

    private fun onPacket() {
        val pid = ((u(1) and 0x1F) shl 8) or u(2)
        if (u(3) and 0x10 == 0) return
        counts[pid] = (counts[pid] ?: 0) + 1
        if (kinds[pid] == 0x1B) countPictures()
        if (u(1) and 0x40 == 0 || (pid != 0 && pid != tablePid)) return
        var at = 4 + if (u(3) and 0x20 != 0) 1 + u(4) else 0
        at += 1 + u(at)
        val end = minOf(188, at + 3 + (((u(at + 1) and 0x0F) shl 8) or u(at + 2)) - 4)
        if (pid == 0 && u(at) == 0 && tablePid < 0) {
            var p = at + 8
            while (p + 4 <= end) {
                if (u(p) or u(p + 1) != 0) { tablePid = ((u(p + 2) and 0x1F) shl 8) or u(p + 3); return }
                p += 4
            }
        } else if (pid == tablePid && u(at) == 2 && kinds.isEmpty()) {
            var p = at + 12 + (((u(at + 10) and 0x0F) shl 8) or u(at + 11))
            while (p + 5 <= end) {
                kinds[((u(p + 1) and 0x1F) shl 8) or u(p + 2)] = u(p)
                p += 5 + (((u(p + 3) and 0x0F) shl 8) or u(p + 4))
            }
        }
    }

    private fun countPictures() {
        val hasFlags = u(3) and 0x20 != 0
        if (hasFlags && u(4) > 0 && u(5) and 0x40 != 0) marked++
        // A few beginnings are cut between two packets, and that is good enough here
        for (i in (4 + if (hasFlags) 1 + u(4) else 0)..183) {
            if (u(i) != 0 || u(i + 1) != 0 || u(i + 2) != 1) continue
            val next = u(i + 4)
            when (u(i + 3) and 0x1F) {
                9 -> delimiters++
                5 -> if (next and 0x80 != 0) { pictures++; idr++ }
                1 -> if (next and 0x80 != 0) { pictures++; if (next == 0x88 || next and 0xF0 == 0xB0) full++ }
            }
        }
    }

    @Synchronized
    fun summary(): String = if (kinds.isEmpty()) "" else kinds.entries.joinToString(", ") { (pid, kind) ->
        "${NAMES[kind] ?: "kind 0x%02x".format(kind)}: ${counts[pid] ?: 0} packets" +
            if (kind == 0x1B) " with $pictures pictures, $idr IDR, $full other full, $marked marked as a start, $delimiters AUD" else ""
    }

    private companion object {
        const val ENOUGH = 8_000_000L
        val NAMES = mapOf(
            0x02 to "video MPEG2", 0x1B to "video H264", 0x24 to "video H265", 0x03 to "sound MP2", 0x04 to "sound MP2",
            0x0F to "sound AAC", 0x11 to "sound AAC-LATM", 0x81 to "sound AC3", 0x87 to "sound EAC3", 0x06 to "private (0x06)"
        )
    }
}
