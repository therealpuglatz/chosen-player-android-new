package com.chosenplayer.tv

import com.chosenplayer.tv.telegram.*
import kotlinx.serialization.json.*
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** A small Telegram inside the test: it answers like the real library, and brings files in pieces to the disk. */
class FakeTelegram : TelegramLibrary {
    class Media(val id: Int, val size: Long, val bytes: (Long) -> Byte)

    val asked = CopyOnWriteArrayList<JsonObject>()
    @Volatile var signedIn = false
    @Volatile var password = ""
    @Volatile var silent = false             // no answers at all, like a TV without internet
    @Volatile var filesFrozen = false        // files do not move on
    @Volatile var refuseSetup = 0            // how many times the key of the files is not accepted
    @Volatile var gone = setOf<Long>()       // messages that were deleted
    val chats = ArrayList<JsonObject>()
    val messages = ArrayList<JsonObject>()
    val media = HashMap<Int, Media>()
    val pictures = HashMap<Int, ByteArray>()
    @Volatile var mostOnDisk = 0L
    @Volatile var deleted = 0

    private val out = LinkedBlockingQueue<String>()
    private var client = 0
    private var folder = File(".")
    private var qr = 0
    private var needsPassword = false

    private class Disk(val file: File) { val parts = ArrayList<LongRange>(); var from = 0L }
    private val disks = HashMap<Int, Disk>()

    fun count(type: String) = asked.count { it.text("@type") == type }
    fun last(type: String) = asked.last { it.text("@type") == type }

    override fun newClient(): Int = ++client
    override fun receive(seconds: Double): String? = out.poll((seconds * 1000).toLong(), TimeUnit.MILLISECONDS)

    fun update(json: String) = tell(Json.parseToJsonElement(json).jsonObject)
    private fun tell(json: JsonObject) { out.add(JsonObject(json + ("@client_id" to JsonPrimitive(client))).toString()) }
    private fun state(name: String, more: String = "") = update("""{"@type":"updateAuthorizationState","authorization_state":{"@type":"authorizationState$name"$more}}""")

    fun newCode() = state("WaitOtherDeviceConfirmation", ""","link":"tg://login?token=TEST-${++qr}"""")

    /** The viewer pointed the phone at the code. */
    fun scan() { if (password.isEmpty()) enter() else { needsPassword = true; state("WaitPassword", ""","password_hint":"the cat"""") } }

    private fun enter() {
        signedIn = true
        needsPassword = false
        update("""{"@type":"updateOption","name":"my_id","value":{"@type":"optionValueInteger","value":"77"}}""")
        update("""{"@type":"updateConnectionState","state":{"@type":"connectionStateReady"}}""")
        state("Ready")
    }

    /** Disconnected from the list of devices on the phone. */
    fun endFromPhone() { state("LoggingOut"); close(forget = true) }

    private fun close(forget: Boolean) {
        if (forget) signedIn = false
        disks.clear()
        state("Closed")
    }

    @Synchronized
    override fun send(client: Int, request: String) {
        val ask = Json.parseToJsonElement(request).jsonObject
        asked.add(ask)
        if (silent) return
        val extra = ask["@extra"]
        fun answer(json: String) = tell(JsonObject(Json.parseToJsonElement(json).jsonObject + (if (extra == null) emptyMap() else mapOf("@extra" to extra))))
        fun ok() = answer("""{"@type":"ok"}""")
        fun error(code: Int, text: String) = answer("""{"@type":"error","code":$code,"message":"$text"}""")
        when (ask.text("@type")) {
            "getOption" -> { answer("""{"@type":"optionValueString","value":"1.8.73"}"""); state("WaitTdlibParameters") }
            "setTdlibParameters" -> if (refuseSetup > 0) { refuseSetup--; error(401, "Wrong database encryption key") } else {
                folder = File(ask.text("files_directory")).apply { mkdirs() }
                ok()
                if (signedIn) enter() else state("WaitPhoneNumber")
            }
            "requestQrCodeAuthentication" -> { ok(); newCode() }
            "checkAuthenticationPassword" -> if (ask.text("password") == password) { ok(); enter() } else error(400, "PASSWORD_HASH_INVALID")
            "logOut" -> { ok(); state("LoggingOut"); close(forget = true) }
            "destroy" -> { ok(); close(forget = true) }
            "close" -> { ok(); close(forget = false) }
            "createPrivateChat" -> answer("""{"@type":"chat","id":77}""").also { chats.filter { it.long("id") == 77L }.forEach { announce(it) } }
            "loadChats" -> {
                val list = ask.obj("chat_list")!!.text("@type")
                val key = "$client$list"
                if (key in loaded) error(404, "Not Found") else { loaded.add(key); chats.filter { it.text("list") == list }.forEach { announce(it) }; ok() }
            }
            "getChat" -> ok()
            "getMessage" -> messages.firstOrNull { it.long("chat_id") == ask.long("chat_id") && it.long("id") == ask.long("message_id") && it.long("id") !in gone }
                ?.let { answer(it.toString()) } ?: error(404, "Not Found")
            "searchChatMessages" -> {
                val from = ask.long("from_message_id").takeIf { it > 0 } ?: Long.MAX_VALUE
                val all = matching(ask).filter { it.long("chat_id") == ask.long("chat_id") }.sortedByDescending { it.long("id") }
                val page = all.filter { it.long("id") < from }.take(pageSize)
                val next = page.lastOrNull()?.long("id")?.takeIf { it != all.last().long("id") } ?: 0
                answer("""{"@type":"foundChatMessages","total_count":${all.size},"messages":${JsonArray(page)},"next_from_message_id":$next}""")
            }
            "searchMessages" -> {
                val from = ask.text("offset").toIntOrNull() ?: 0
                val all = matching(ask).sortedByDescending { it.long("date") }
                val next = if (from + pageSize < all.size) "${from + pageSize}" else ""
                answer("""{"@type":"foundMessages","total_count":${all.size},"messages":${JsonArray(all.drop(from).take(pageSize))},"next_offset":"$next"}""")
            }
            "getChatSponsoredMessages" -> answer(ads)
            "downloadFile" -> download(ask, ::answer)
            "deleteFile" -> { disks.remove(ask.int("file_id"))?.file?.delete(); deleted++; ok() }
            else -> ok()
        }
    }

    var pageSize = 3
    var ads = """{"@type":"sponsoredMessages","messages":[],"messages_between":0}"""
    private val loaded = HashSet<String>()

    private fun announce(chat: JsonObject) {
        update("""{"@type":"updateNewChat","chat":$chat}""")
        if (chat.text("order").isNotEmpty()) move(chat.long("id"), chat.text("list"), chat.long("order"))
    }

    fun move(chat: Long, list: String, order: Long) =
        update("""{"@type":"updateChatPosition","chat_id":$chat,"position":{"@type":"chatPosition","list":{"@type":"$list"},"order":"$order"}}""")

    private fun matching(ask: JsonObject): List<JsonObject> {
        val content = if (ask.obj("filter")!!.text("@type") == "searchMessagesFilterVideo") "messageVideo" else "messageDocument"
        return messages.filter { it.obj("content")!!.text("@type") == content && it.toString().contains(ask.text("query"), ignoreCase = true) }
    }

    // ==================== WHAT THERE IS ====================

    fun chat(id: Long, title: String, type: String, order: Long, list: String = "chatListMain") {
        val kind = when (type) {
            "channel" -> """{"@type":"chatTypeSupergroup","supergroup_id":1,"is_channel":true}"""
            "supergroup" -> """{"@type":"chatTypeSupergroup","supergroup_id":2,"is_channel":false}"""
            "group" -> """{"@type":"chatTypeBasicGroup","basic_group_id":3}"""
            else -> """{"@type":"chatTypePrivate","user_id":${type.toLong()}}"""
        }
        chats.add(Json.parseToJsonElement("""{"@type":"chat","id":$id,"title":"$title","type":$kind,"list":"$list","order":"${if (order == 0L) "" else order}","positions":[]}""").jsonObject)
    }

    fun video(chat: Long, id: Long, name: String, caption: String = "", file: Int = 0, size: Long = 1_500_000_000L, seconds: Int = 6120, picture: Int = 0, document: Boolean = false, more: String = "") {
        val thumb = if (picture == 0) "" else ""","thumbnail":{"@type":"thumbnail","format":{"@type":"thumbnailFormatJpeg"},"width":320,"height":180,"file":{"@type":"file","id":$picture}}"""
        val data = """{"@type":"file","id":$file,"size":$size,"local":{"@type":"localFile","path":""}}"""
        val text = JsonPrimitive(caption)
        val content = if (document) """{"@type":"messageDocument","document":{"@type":"document","file_name":"$name","mime_type":"application/octet-stream"$thumb,"document":$data},"caption":{"@type":"formattedText","text":$text}}"""
        else """{"@type":"messageVideo","video":{"@type":"video","duration":$seconds,"width":1920,"height":1080,"file_name":"$name","mime_type":"video/mp4"$thumb,"video":$data},"caption":{"@type":"formattedText","text":$text}$more}"""
        messages.add(Json.parseToJsonElement("""{"@type":"message","id":$id,"chat_id":$chat,"date":${1_760_000_000 + id},"content":$content}""").jsonObject)
    }

    // ==================== FILES ====================

    private fun download(ask: JsonObject, answer: (String) -> Unit) {
        val id = ask.int("file_id")
        pictures[id]?.let { bytes ->
            val file = File(folder, "picture$id.jpg").apply { writeBytes(bytes) }
            return answer("""{"@type":"file","id":$id,"size":${bytes.size},"local":{"@type":"localFile","path":${JsonPrimitive(file.path)},"is_downloading_completed":true,"downloaded_size":${bytes.size}}}""")
        }
        val source = media[id] ?: return answer("""{"@type":"error","code":400,"message":"Invalid file identifier"}""")
        val disk = disks.getOrPut(id) { Disk(File(folder, "part$id")) }
        disk.from = ask.long("offset")
        answer(describe(source, disk, active = true))
        if (filesFrozen) return
        val end = if (ask.long("limit") == 0L) source.size else minOf(source.size, disk.from + ask.long("limit"))
        RandomAccessFile(disk.file, "rw").use { out ->
            var at = disk.from
            while (at < end) {
                val piece = minOf(PIECE, end - at).toInt()
                if (disk.parts.none { at in it && at + piece - 1 in it }) {
                    out.seek(at)
                    out.write(ByteArray(piece) { source.bytes(at + it) })
                    add(disk, at until at + piece)
                }
                at += piece
            }
        }
        mostOnDisk = maxOf(mostOnDisk, disk.parts.sumOf { it.last - it.first + 1 })
        update("""{"@type":"updateFile","file":${describe(source, disk, active = false)}}""")
    }

    private fun add(disk: Disk, part: LongRange) {
        val touching = disk.parts.filter { it.first <= part.last + 1 && part.first <= it.last + 1 }
        disk.parts.removeAll(touching.toSet())
        disk.parts.add(minOf(part.first, touching.minOfOrNull { it.first } ?: part.first)..maxOf(part.last, touching.maxOfOrNull { it.last } ?: part.last))
    }

    private fun describe(source: Media, disk: Disk, active: Boolean): String {
        val onDisk = disk.parts.sumOf { it.last - it.first + 1 }
        val prefix = disk.parts.firstOrNull { disk.from in it }?.let { it.last - disk.from + 1 } ?: 0L
        return """{"@type":"file","id":${source.id},"size":${source.size},"local":{"@type":"localFile","path":${JsonPrimitive(if (disk.file.exists()) disk.file.path else "")},""" +
            """"is_downloading_active":$active,"is_downloading_completed":${onDisk == source.size},"download_offset":${disk.from},"downloaded_prefix_size":$prefix,"downloaded_size":$onDisk}}"""
    }

    private companion object { const val PIECE = 131_072L }
}
