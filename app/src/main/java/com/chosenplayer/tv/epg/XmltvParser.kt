package com.chosenplayer.tv.epg

import android.util.Xml
import com.chosenplayer.tv.model.EpgProgram
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.InputStream
import java.util.Calendar
import java.util.TimeZone
import java.util.zip.GZIPInputStream

data class XmltvChannelEntry(
    val channelId: String,
    val displayNames: MutableList<String> = ArrayList(),
    val programs: MutableList<EpgProgram> = ArrayList(),
    val sourceName: String,
    val countryCode: String,
    val priority: Int
)

object XmltvParser {
    fun parseStream(
        rawStream: InputStream,
        sourceName: String,
        countryCode: String,
        priority: Int
    ): Map<String, XmltvChannelEntry> {
        val buffered = BufferedInputStream(rawStream, 32 * 1024)
        buffered.mark(4)
        val b0 = buffered.read()
        val b1 = buffered.read()
        buffered.reset()
        val stream: InputStream = if (b0 == 0x1F && b1 == 0x8B) GZIPInputStream(buffered, 32 * 1024) else buffered

        val now = System.currentTimeMillis()
        val minKeep = now - 24L * 3600_000L
        val maxKeep = now + 48L * 3600_000L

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

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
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
                            if (chId.isNotEmpty() && s > 0L && e > s && e >= minKeep && s <= maxKeep) {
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
                        "desc" -> if (progChannelId != null && progDesc.isEmpty()) progDesc = safeNextText(parser).trim()
                        "category" -> if (progChannelId != null && progCat.isEmpty()) progCat = safeNextText(parser).trim()
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (parser.name) {
                        "channel" -> currentChannel = null
                        "programme" -> {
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
                            }
                            progChannelId = null
                        }
                    }
                }
            }
            event = parser.next()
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
        if (s.length < 14) return 0L
        return try {
            val year = s.substring(0, 4).toInt()
            val month = s.substring(4, 6).toInt() - 1
            val day = s.substring(6, 8).toInt()
            val hour = s.substring(8, 10).toInt()
            val min = s.substring(10, 12).toInt()
            val sec = s.substring(12, 14).toInt()

            var offsetMin = 0
            val rest = s.substring(14).trim()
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
