package com.chosenplayer.tv.player

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Archive links of the form /timeshift/user/password/minutes/2026-12-28:18-30/... say when to begin, so the link itself can begin later. */
object ArchiveLink {
    private const val MINUTE_MS = 60_000L
    private val PARTS = Regex("(/timeshift/[^/]+/[^/]+/)(\\d{1,5})/(\\d{4}-\\d{2}-\\d{2})(:|%3A)(\\d{2}-\\d{2})(?=/)", RegexOption.IGNORE_CASE)

    fun canBeginLater(url: String): Boolean = PARTS.containsMatchIn(url)

    /** The links know only whole minutes. */
    fun beginLater(url: String, skipMs: Long): String {
        val skip = skipMs / MINUTE_MS
        val found = PARTS.find(url) ?: return url
        val (head, minutes, day, colon, hour) = found.destructured
        val format = SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val start = format.format(Date(format.parse("$day:$hour")!!.time + skip * MINUTE_MS)).replace(":", colon)
        return url.replaceRange(found.range, "$head${(minutes.toLong() - skip).coerceAtLeast(10L)}/$start")
    }
}
