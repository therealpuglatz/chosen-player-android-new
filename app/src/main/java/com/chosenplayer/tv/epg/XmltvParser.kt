package com.chosenplayer.tv.epg

import android.util.Xml
import com.chosenplayer.tv.model.EpgProgram
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.BufferedInputStream
import java.io.InputStream
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.zip.GZIPInputStream

data class XmltvChannelEntry(
    val channelId: String,
    val displayNames: MutableList<String> = ArrayList(),
    val programs: MutableList<EpgProgram> = ArrayList(),
    val sourceName: String,
    val countryCode: String,
    val priority: Int
) {
    @Volatile
    internal var indexed: GuideIndex.IndexedEntry? = null
}

object XmltvParser {
    // A server with thousands of channels can send a guide that does not fit in the memory of a TV
    private const val MAX_PROGRAMS = 150_000
    private const val MAX_DESCRIPTION = 600
    private const val DESCRIPTIONS_BUDGET = 10_000_000
    private const val HOUR = 3_600_000L
    private const val CHECK_MEMORY_EVERY = 2_000

    // What was shown in the last days is only for the search in the archive. It has a limit of its own, so it never pushes out what is on now
    private const val MAX_PAST_PROGRAMS = 60_000
    private const val MAX_PAST_DESCRIPTION = 160

    /** [archiveIds] are the ids, in small letters, of the channels whose last week can be watched. */
    fun parseStream(
        rawStream: InputStream,
        sourceName: String,
        countryCode: String,
        priority: Int,
        archiveIds: Set<String> = emptySet()
    ): Map<String, XmltvChannelEntry> {
        val buffered = BufferedInputStream(rawStream, 32 * 1024)
        buffered.mark(4)
        val b0 = buffered.read()
        val b1 = buffered.read()
        buffered.reset()
        val stream: InputStream = if (b0 == 0x1F && b1 == 0x8B) GZIPInputStream(buffered, 32 * 1024) else buffered

        val now = System.currentTimeMillis()
        val minKeep = now - 24L * HOUR
        val maxKeep = now + 48L * HOUR
        val minPast = now - 48L * HOUR
        val minArchive = now - 7L * 24L * HOUR

        val channels = HashMap<String, XmltvChannelEntry>(512)
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(stream, "UTF-8")

        var currentChannel: XmltvChannelEntry? = null
        var progChannelId: String? = null
        var progStart = 0L
        var progStop = 0L
        var progTitle = ""
        var progDesc = ""
        var progCat = ""

        var programCount = 0
        var pastCount = 0
        var progPast = false
        var descriptionsLeft = DESCRIPTIONS_BUDGET

        var read = 0

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT && programCount < MAX_PROGRAMS) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "channel" -> {
                            val id = parser.getAttributeValue(null, "id")?.trim() ?: ""
                            if (id.isNotEmpty()) {
                                currentChannel = channels.getOrPut(id) {
                                    XmltvChannelEntry(
                                        channelId = id,
                                        sourceName = sourceName,
                                        countryCode = countryCode,
                                        priority = priority
                                    )
                                }
                            }
                        }
                        "display-name" -> {
                            val ch = currentChannel
                            if (ch != null) {
                                val text = safeNextText(parser).trim()
                                if (text.isNotEmpty() && !ch.displayNames.contains(text)) {
                                    ch.displayNames.add(text)
                                }
                            }
                        }
                        "programme" -> {
                            val chId = parser.getAttributeValue(null, "channel")?.trim() ?: ""
                            val s = parseXmltvTime(parser.getAttributeValue(null, "start"))
                            val e = parseXmltvTime(parser.getAttributeValue(null, "stop"))
                            progPast = e < minKeep
                            val wanted = !progPast || pastCount < MAX_PAST_PROGRAMS &&
                                (e >= minPast || e >= minArchive && chId.lowercase(Locale.ROOT) in archiveIds)
                            if (chId.isNotEmpty() && s > 0L && e > s && s <= maxKeep && wanted) {
                                progChannelId = chId
                                progStart = s
                                progStop = e
                                progTitle = ""
                                progDesc = ""
                                progCat = ""
                            } else {
                                progChannelId = null
                            }
                        }
                        "title" -> if (progChannelId != null && progTitle.isEmpty()) progTitle = safeNextText(parser).trim()
                        "desc" -> if (progChannelId != null && progDesc.isEmpty() && descriptionsLeft > 0) {
                            progDesc = safeNextText(parser).trim().take(if (progPast) MAX_PAST_DESCRIPTION else MAX_DESCRIPTION)
                            if (!progPast) descriptionsLeft -= progDesc.length
                        }
                        "category" -> if (progChannelId != null && progCat.isEmpty()) progCat = safeNextText(parser).trim()
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (parser.name) {
                        "channel" -> currentChannel = null
                        "programme" -> {
                            // What was read until here is a shorter guide, and that is better than an app that closes
                            if (++read % CHECK_MEMORY_EVERY == 0 && GuideMemory.isAbove(GuideMemory.FULL)) break
                            val chId = progChannelId
                            if (chId != null && progTitle.isNotEmpty()) {
                                val entry = channels.getOrPut(chId) {
                                    XmltvChannelEntry(
                                        channelId = chId,
                                        sourceName = sourceName,
                                        countryCode = countryCode,
                                        priority = priority
                                    )
                                }
                                entry.programs.add(
                                    EpgProgram(
                                        startUtcMs = progStart,
                                        endUtcMs = progStop,
                                        title = progTitle,
                                        description = progDesc,
                                        category = progCat,
                                        sourceLabel = sourceName
                                    )
                                )
                                if (progPast) pastCount++ else programCount++
                            }
                            progChannelId = null
                        }
                    }
                }
            }
            event = try {
                parser.next()
            } catch (e: XmlPullParserException) {
                // Many servers send a guide with one broken line: use what came before it
                if (programCount + pastCount == 0) throw e
                break
            }
        }

        for (entry in channels.values) {
            if (entry.programs.size > 1) entry.programs.sortBy { it.startUtcMs }
        }
        return channels
    }

    private fun safeNextText(parser: XmlPullParser): String {
        return try {
            parser.nextText() ?: ""
        } catch (_: Exception) {
            ""
        }
    }

    private fun parseXmltvTime(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        val s = raw.trim()
        val digits = s.takeWhile { it.isDigit() }.length
        if (digits < 12) return 0L
        return try {
            val year = s.substring(0, 4).toInt()
            val month = s.substring(4, 6).toInt() - 1
            val day = s.substring(6, 8).toInt()
            val hour = s.substring(8, 10).toInt()
            val min = s.substring(10, 12).toInt()
            val sec = if (digits >= 14) s.substring(12, 14).toInt() else 0

            var offsetMin = 0
            val rest = s.substring(minOf(digits, 14)).trim()
            if (rest.length >= 5 && (rest[0] == '+' || rest[0] == '-')) {
                val sign = if (rest[0] == '-') -1 else 1
                val oh = rest.substring(1, 3).toIntOrNull() ?: 0
                val om = rest.substring(3, 5).toIntOrNull() ?: 0
                offsetMin = sign * (oh * 60 + om)
            }

            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
            cal.set(Calendar.MILLISECOND, 0)
            cal.set(year, month, day, hour, min, sec)
            cal.timeInMillis - offsetMin * 60_000L
        } catch (_: Exception) {
            0L
        }
    }
}
