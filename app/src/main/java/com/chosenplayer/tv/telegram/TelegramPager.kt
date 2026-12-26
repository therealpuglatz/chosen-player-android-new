package com.chosenplayer.tv.telegram

import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * The videos of one chat, or of all of them when [chatId] is 0, from the newest. Telegram keeps videos and files apart,
 * and movies are found in both, so the two lists are read together.
 */
class TelegramPager(private val client: TelegramClient, private val chatId: Long, private val query: String) {
    private class Source(val filter: String) {
        val found = ArrayDeque<TelegramVideo>()
        var fromMessage = 0L
        var fromOffset = ""
        var ended = false
        /** Everything newer than this was already read. */
        var reached = Long.MAX_VALUE
    }

    private val sources = listOf(Source("searchMessagesFilterVideo"), Source("searchMessagesFilterDocument"))
    private val seen = HashSet<String>()

    val hasMore: Boolean get() = sources.any { !it.ended || it.found.isNotEmpty() }

    private fun place(video: TelegramVideo) = if (chatId == 0L) video.dateSec else video.messageId

    suspend fun next(count: Int = 24): List<TelegramVideo> {
        val result = ArrayList<TelegramVideo>()
        var reads = 0
        while (result.size < count) {
            val newest = sources.filter { it.found.isNotEmpty() }.maxByOrNull { place(it.found.first()) }
            // The other list may still have something newer
            val behind = sources.filter { !it.ended && it.found.isEmpty() && (newest == null || it.reached > place(newest.found.first())) }
            if (behind.isEmpty()) {
                val video = newest?.found?.removeFirst() ?: break
                if (seen.add(video.mediaKey)) result.add(video)
                continue
            }
            // A group with thousands of other files: what was found is shown, and the rest is read when the viewer goes on
            if (reads >= MOST_READS || (reads >= ENOUGH_READS && result.isNotEmpty())) break
            behind.forEach { read(it) }
            reads++
        }
        return result
    }

    private suspend fun read(source: Source) {
        val answer = if (chatId == 0L) {
            client.ask("searchMessages") {
                put("query", query)
                put("offset", source.fromOffset)
                put("limit", PAGE)
                putJsonObject("filter") { put("@type", source.filter) }
            }
        } else {
            client.ask("searchChatMessages") {
                put("chat_id", chatId)
                put("query", query)
                put("from_message_id", source.fromMessage)
                put("offset", 0)
                put("limit", PAGE)
                putJsonObject("filter") { put("@type", source.filter) }
            }
        }
        val messages = answer.list("messages")
        messages.forEach { message ->
            source.reached = minOf(source.reached, if (chatId == 0L) message.long("date") else message.long("id"))
            val chat = message.long("chat_id")
            // Videos from talks with people stay out, as in the list of the chats
            if (chatId != 0L || client.isShown(chat)) readVideo(message, client.chatTitle(chat))?.let { source.found.add(it) }
        }
        if (chatId == 0L) {
            val next = answer.text("next_offset")
            source.ended = next.isEmpty() || next == source.fromOffset
            source.fromOffset = next
        } else {
            val next = answer.long("next_from_message_id")
            source.ended = next == 0L || next == source.fromMessage
            source.fromMessage = next
        }
    }

    private companion object {
        const val PAGE = 100
        const val ENOUGH_READS = 6
        const val MOST_READS = 40
    }
}
