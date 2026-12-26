package com.chosenplayer.tv.telegram

import com.chosenplayer.tv.model.VodItem
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.Locale

/** Telegram said no. [text] is a key of Loc when the app knows the reason, and otherwise what Telegram wrote. */
class TelegramError(val code: Int, val text: String) : Exception(text) {
    companion object {
        const val NOT_CONNECTED = "Telegram is not connected"
        const val NO_ANSWER = "Telegram does not answer"
        const val GONE = "The video is no longer in Telegram"
        const val NO_SPACE = "Not enough free space on the device for a video from Telegram"
        const val WAIT = "Telegram asks to wait. Try again in a few minutes"
    }
}

sealed interface TelegramLogin {
    data object Off : TelegramLogin
    data object Starting : TelegramLogin
    data class Qr(val link: String) : TelegramLogin
    /** The account is protected by another password. [wrong] after a password that was not right. */
    data class Password(val hint: String, val wrong: Boolean = false, val checking: Boolean = false) : TelegramLogin
    data object Ready : TelegramLogin
    data object Leaving : TelegramLogin
    data class Failed(val text: String) : TelegramLogin
}

enum class TelegramChatKind { CHANNEL, GROUP, SAVED }

data class TelegramChat(
    val id: Long,
    val title: String,
    val kind: TelegramChatKind,
    val photoFile: Int = 0
)

data class TelegramVideo(
    val chatId: Long,
    val messageId: Long,
    val chatTitle: String,
    val title: String,
    /** The name for searching subtitles, without the marks of the release. */
    val searchName: String,
    val note: String,
    val fileName: String,
    val file: Int,
    val sizeBytes: Long,
    val durationSec: Int,
    val height: Int,
    val dateSec: Long,
    val pictureFile: Int
) {
    val url: String get() = TelegramLink(chatId, messageId).url
    val mediaKey: String get() = "$SERVER_ID|vod|$itemId"
    private val itemId: String get() = "${chatId}_$messageId"

    fun asMovie(picturePath: String = "") = VodItem(
        serverId = SERVER_ID,
        id = itemId,
        name = title,
        originalName = searchName,
        categoryName = chatTitle,
        posterUrl = if (picturePath.isEmpty()) "" else "file://$picturePath",
        streamUrl = url,
        containerExtension = fileName.substringAfterLast('.', "mp4").lowercase(Locale.ROOT).takeIf { it.length in 2..4 } ?: "mp4"
    )

    companion object {
        /** In the watch list and in the places where movies were stopped, Telegram is like one more server. */
        const val SERVER_ID = "telegram"
    }
}

/** An official advertisement of Telegram. Every app that shows channels has to show it. */
data class TelegramAd(val messageId: Long, val title: String, val text: String, val button: String, val url: String, val recommended: Boolean)

data class TelegramLink(val chatId: Long, val messageId: Long) {
    val url: String get() = "$SCHEME://chat/$chatId/$messageId"

    companion object {
        const val SCHEME = "telegram"

        fun parse(url: String): TelegramLink? {
            val parts = url.removePrefix("$SCHEME://chat/").takeIf { it != url }?.split('/') ?: return null
            return TelegramLink(parts.getOrNull(0)?.toLongOrNull() ?: return null, parts.getOrNull(1)?.toLongOrNull() ?: return null)
        }
    }
}

// ==================== READING THE ANSWERS ====================

internal val JsonObject.type: String get() = text("@type")
internal fun JsonObject.text(name: String): String = (this[name] as? JsonPrimitive)?.contentOrNull.orEmpty()
internal fun JsonObject.long(name: String): Long = text(name).toLongOrNull() ?: 0L
internal fun JsonObject.int(name: String): Int = long(name).toInt()
internal fun JsonObject.flag(name: String): Boolean = text(name) == "true"
internal fun JsonObject.obj(name: String): JsonObject? = this[name] as? JsonObject
internal fun JsonObject.list(name: String): List<JsonObject> = (this[name] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

private val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "avi", "mov", "m4v", "webm", "ts", "m2ts", "mts", "mpg", "mpeg", "wmv", "flv", "3gp", "ogv", "vob")

/** Null when the message has no video that can be played here. */
internal fun readVideo(message: JsonObject, chatTitle: String): TelegramVideo? {
    val content = message.obj("content") ?: return null
    // Pictures and videos that disappear after one look stay on the phone
    if (message.obj("self_destruct_type") != null || content.flag("is_secret")) return null
    val media = when (content.type) {
        "messageVideo" -> content.obj("video")
        "messageDocument" -> content.obj("document")?.takeIf { it.text("mime_type").startsWith("video/") || extensionOf(it.text("file_name")) in VIDEO_EXTENSIONS }
        else -> null
    } ?: return null
    val file = media.obj("video") ?: media.obj("document") ?: return null
    val fileName = media.text("file_name")
    val names = TelegramNames.of(fileName, content.obj("caption")?.text("text").orEmpty())
    return TelegramVideo(
        chatId = message.long("chat_id"),
        messageId = message.long("id"),
        chatTitle = chatTitle,
        title = names.title,
        searchName = names.searchName,
        note = names.note,
        fileName = fileName,
        file = file.int("id"),
        sizeBytes = file.long("size").takeIf { it > 0L } ?: file.long("expected_size"),
        durationSec = media.int("duration"),
        height = media.int("height"),
        dateSec = message.long("date"),
        pictureFile = media.obj("thumbnail")?.takeIf { it.obj("format")?.type == "thumbnailFormatJpeg" }?.obj("file")?.int("id") ?: 0
    )
}

private fun extensionOf(fileName: String) = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)

/** Turns "Some.Movie.2021.1080p.mkv" and the text beside the video into names for people. */
internal object TelegramNames {
    class Names(val title: String, val searchName: String, val note: String)

    private val MEANINGLESS = Regex("(?i)^(?:video|vid|img|mov|movie|document|doc|file|telegram|tg|animation|pxl|dji|screen ?recording|whatsapp video)?[\\s\\d()_.:-]*(?:at [\\s\\d.:-]*)?$")
    private val CHECKSUM = Regex("(?i)^[0-9a-f-]{16,}$")
    private val CHANNEL_NAME = Regex("(?:^|[\\s_\\[(])@[A-Za-z0-9]{3,}[\\])]?")
    private val EPISODE = Regex("(?i)\\bS\\d{1,2}[\\s.]*E\\d{1,3}\\b")
    private val RELEASE = Regex("(?i)\\b(?:480p|576p|720p|1080p|1080i|2160p|4k|uhd|bluray|blu-ray|bdrip|brrip|web|webrip|web-dl|hdrip|dvdrip|hdtv|x264|x265|h264|h265|hevc|xvid|remux|hebsub|hebsubs|hebdub|heb|hebrew)\\b")
    private val YEAR = Regex("[(\\[]?\\b(?:19|20)\\d{2}\\b[)\\]]?")

    fun of(fileName: String, caption: String): Names {
        val base = if (extensionOf(fileName) in VIDEO_EXTENSIONS) fileName.substringBeforeLast('.') else fileName
        val fromFile = CHANNEL_NAME.replace(base, " ").replace(Regex("[._]+"), " ").replace(Regex("\\s+"), " ").trim(' ', '-')
            .takeUnless { MEANINGLESS.matches(it) || CHECKSUM.matches(it) }.orEmpty()
        val fromText = caption.lineSequence().map { it.trim() }.firstOrNull { line ->
            line.count { it.isLetter() } >= 2 && !line.startsWith("@") && !Regex("(?i)^(?:https?://|t\\.me/)").containsMatchIn(line)
        }.orEmpty().take(140)
        val title = fromFile.ifEmpty { fromText }
        return Names(title, searchNameOf(title), if (fromText == title) "" else fromText)
    }

    private fun searchNameOf(title: String): String {
        // A film may be called by a year ("1917"), so a cut at the very beginning is no cut
        val end = listOf(EPISODE, RELEASE, YEAR).mapNotNull { pattern -> pattern.findAll(title).firstOrNull { it.range.first > 1 }?.range?.first }.minOrNull()
        return (if (end == null) title else title.substring(0, end)).trim(' ', '-', '(', '[').ifEmpty { title }
    }
}
