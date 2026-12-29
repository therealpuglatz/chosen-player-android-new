package com.chosenplayer.tv.sources

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** How a list says that a channel is asked for its past: [type] is the word of the list ("shift", "append"...), [source] its pattern of a link. */
internal data class M3uArchiveRule(val type: String, val source: String = "")

/** A channel of an Xtream server inside a list. */
internal data class XtreamAddress(val server: String, val user: String, val password: String, val id: String)

/** Links to programs of the past for M3U lists. There is no standard, only a few ways that the providers and the players agreed on. */
internal object M3uArchive {
    private val NO_ARCHIVE = setOf("0", "false", "no", "none", "disabled")
    private val FLUSSONIC = setOf("flussonic", "flussonic-hls", "flussonic-ts", "fs")
    private val XTREAM_LIVE = Regex("^(https?://[^/]+)/(?:live/)?([^/?]+)/([^/?]+)/(\\d+)(?:\\.\\w+)?(?:\\?.*)?$", RegexOption.IGNORE_CASE)
    private val LAST_PART = Regex("^(https?://[^?]*/)([^/?]*)(\\?.*)?$", RegexOption.IGNORE_CASE)
    private val WORD = Regex("\\$?\\{([^{}]+)\\}")
    private val DATE_LETTERS = mapOf('Y' to "yyyy", 'm' to "MM", 'd' to "dd", 'H' to "HH", 'M' to "mm", 'S' to "ss")

    /** Null when the list does not promise an archive for this channel. [days] is null when the list does not say. */
    fun rule(type: String, source: String, days: Int?, stream: String): M3uArchiveRule? {
        val kind = type.trim().lowercase(Locale.ROOT)
        if (kind in NO_ARCHIVE) return null
        if (kind.isEmpty() && source.isBlank() && (days ?: 0) <= 0) return null
        // Lists of Xtream servers tell how many days are kept, and nothing about the way to ask for them
        val told = kind.ifEmpty { if (source.isBlank() && xtream(stream) != null) "xc" else "" }
        return M3uArchiveRule(told, source.trim())
    }

    fun xtream(stream: String): XtreamAddress? =
        XTREAM_LIVE.find(stream.trim())?.destructured?.let { (server, user, password, id) -> XtreamAddress(server, user, password, id) }

    fun link(stream: String, rule: M3uArchiveRule, startMs: Long, endMs: Long, nowMs: Long, zone: TimeZone = TimeZone.getDefault()): String {
        val filled = fill(rule.source, startMs, endMs, nowMs, zone)
        return when {
            rule.type == "append" && filled.isNotEmpty() -> stream + filled
            filled.startsWith("http://", true) || filled.startsWith("https://", true) -> filled
            filled.isNotEmpty() -> stream + filled
            rule.type in FLUSSONIC -> flussonic(stream, rule.type, startMs, endMs)
            else -> stream + (if ('?' in stream) "&" else "?") + "utc=${startMs / 1000}&lutc=${nowMs / 1000}"
        }
    }

    private fun flussonic(stream: String, type: String, startMs: Long, endMs: Long): String {
        val (folder, file, query) = LAST_PART.find(stream)?.destructured ?: return stream
        val start = startMs / 1000
        val name = if (type == "flussonic-ts" || file.equals("mpegts", true) || file.endsWith(".ts", true)) "timeshift_abs-$start.ts"
        else "archive-$start-${lengthOf(startMs, endMs)}.m3u8"
        return "$folder$name$query"
    }

    private fun lengthOf(startMs: Long, endMs: Long): Long = ((endMs - startMs) / 1000).coerceAtLeast(60L)

    /** Puts the times in a pattern: {utc}, ${start}, {duration:60}, {Y}-{m}-{d}, {utc:YmdHMS}. A word that is not known stays as it is. */
    private fun fill(pattern: String, startMs: Long, endMs: Long, nowMs: Long, zone: TimeZone): String {
        if (pattern.isEmpty()) return ""
        fun date(format: String, ms: Long) = SimpleDateFormat(format, Locale.US).apply { timeZone = zone }.format(Date(ms))
        return WORD.replace(pattern) { found ->
            val name = found.groupValues[1].substringBefore(':')
            val detail = found.groupValues[1].substringAfter(':', "")
            fun moment(ms: Long) = if (detail.isEmpty()) "${ms / 1000}"
            else detail.map { DATE_LETTERS[it]?.let { part -> date(part, ms) } ?: "$it" }.joinToString("")
            fun parts(seconds: Long) = "${seconds / (detail.toLongOrNull()?.takeIf { it > 0 } ?: 1L)}"
            when (name) {
                "utc", "start" -> moment(startMs)
                "utcend", "end" -> moment(endMs)
                "lutc", "now", "timestamp" -> moment(nowMs)
                "duration" -> parts(lengthOf(startMs, endMs))
                "offset" -> parts((nowMs - startMs) / 1000)
                else -> name.singleOrNull()?.let { DATE_LETTERS[it] }?.takeIf { detail.isEmpty() }?.let { date(it, startMs) } ?: found.value
            }
        }
    }
}
