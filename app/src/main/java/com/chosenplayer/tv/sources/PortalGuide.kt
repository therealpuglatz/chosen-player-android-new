package com.chosenplayer.tv.sources

import android.util.JsonReader
import android.util.JsonToken
import com.chosenplayer.tv.epg.GuideMemory
import com.chosenplayer.tv.model.EpgProgram
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader

/**
 * Reads the guide of all the channels of a portal while it arrives. With ten thousand channels the answer is bigger than
 * the whole memory of a TV, so it is never kept in one piece, and the reading stops when there is no room for more.
 *
 * Portals wrap the programs in different ways: by the number of the channel, in "data" or "epg", or in one long list.
 */
internal class PortalGuide(private val toProgram: (JSONObject) -> EpgProgram?) {
    private val found = HashMap<String, ArrayList<EpgProgram>>()
    private val categories = HashMap<String, String>()
    private var count = 0

    /** There was more, but no room for it. */
    var isCut = false
        private set

    private class NoRoom : RuntimeException()

    fun read(input: InputStream): Map<String, List<EpgProgram>> {
        val reader = JsonReader(InputStreamReader(input, Charsets.UTF_8))
        reader.isLenient = true
        try {
            readValue(reader, "", 0)
        } catch (_: NoRoom) {
            isCut = true
        } catch (_: IOException) {
            // What arrived before the connection was lost is good
        } catch (_: IllegalStateException) {
        }
        found.remove(UNKNOWN)
        found.values.forEach { list -> list.sortBy { it.startUtcMs } }
        return found
    }

    private fun readValue(reader: JsonReader, channelId: String, depth: Int) {
        when (reader.peek()) {
            JsonToken.BEGIN_ARRAY -> {
                if (depth > MAX_DEPTH) return reader.skipValue()
                reader.beginArray()
                while (reader.hasNext()) readValue(reader, channelId, depth + 1)
                reader.endArray()
            }
            JsonToken.BEGIN_OBJECT -> if (depth > MAX_DEPTH) reader.skipValue() else readObject(reader, channelId, depth)
            else -> reader.skipValue()
        }
    }

    private fun readObject(reader: JsonReader, inherited: String, depth: Int) {
        val row = JSONObject()
        val unknownBefore = found[UNKNOWN]?.size ?: 0
        var channelId = ""
        reader.beginObject()
        while (reader.hasNext()) {
            val name = reader.nextName()
            when (reader.peek()) {
                JsonToken.BEGIN_ARRAY, JsonToken.BEGIN_OBJECT -> {
                    val known = channelId.ifEmpty { inherited }
                    readValue(reader, known.ifEmpty { if (name in WRAPPERS) row.optString("id") else name }, depth + 1)
                }
                JsonToken.STRING, JsonToken.NUMBER -> {
                    if (name !in FIELDS) {
                        reader.skipValue()
                        continue
                    }
                    val text = reader.nextString().trim()
                    if (text.isEmpty()) continue
                    when (name) {
                        "ch_id" -> channelId = text
                        "channel_id" -> if (channelId.isEmpty()) channelId = text
                        "descr", "description" -> row.put(name, text.take(MAX_DESCRIPTION))
                        "category" -> row.put(name, categories.getOrPut(text) { text })
                        else -> row.put(name, text)
                    }
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()

        val program = toProgram(row)
        if (program != null) {
            add(channelId.ifEmpty { inherited }, program)
            return
        }
        // The number of the channel was written after its programs
        val id = channelId.ifEmpty { row.optString("id") }
        val unknown = found[UNKNOWN] ?: return
        if (id.isEmpty() || unknown.size <= unknownBefore) return
        val late = unknown.subList(unknownBefore, unknown.size)
        found.getOrPut(id) { ArrayList() }.addAll(late)
        late.clear()
    }

    private fun add(channelId: String, program: EpgProgram) {
        found.getOrPut(channelId) { ArrayList() }.add(program)
        count++
        if (count >= MAX_PROGRAMS || count % CHECK_MEMORY_EVERY == 0 && GuideMemory.isAbove(GuideMemory.ENOUGH)) throw NoRoom()
    }

    companion object {
        const val MAX_PROGRAMS = 120_000
        private const val CHECK_MEMORY_EVERY = 1_000
        private const val MAX_DESCRIPTION = 600
        private const val MAX_DEPTH = 7
        private const val UNKNOWN = ""
        private val WRAPPERS = setOf("js", "data", "epg", "programs", "programmes")
        private val FIELDS = setOf(
            "id", "ch_id", "channel_id", "name", "title", "descr", "description", "category", "cmd",
            "start_timestamp", "stop_timestamp", "time", "time_to", "duration"
        )
    }
}
