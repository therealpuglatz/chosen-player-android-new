package com.chosenplayer.tv.telegram

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

class TelegramSetup(
    val apiId: Int,
    val apiHash: String,
    /** Everything the library writes. It must be outside the backup of Android: the account belongs to this device only. */
    val folder: File,
    val language: String,
    val device: String,
    val appVersion: String,
    val testServers: Boolean = false,
    /** For the key that locks the files of the library. */
    val protect: (String) -> String = { it },
    val unprotect: (String) -> String = { it }
)

/**
 * The connection to the account at Telegram. One for the whole app, because the library allows its files to be open only once.
 * Nothing runs until [start].
 */
class TelegramClient(private val setup: TelegramSetup, makeLibrary: () -> TelegramLibrary) {
    private val library by lazy(makeLibrary)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private var loop: Thread? = null
    @Volatile private var client = 0
    private var signInWanted = false
    private var startAgain = false
    private var signedOut = false
    private val waiting = ConcurrentHashMap<String, CompletableDeferred<JsonObject>>()
    private val counter = AtomicLong()

    private val _login = MutableStateFlow<TelegramLogin>(TelegramLogin.Off)
    val login: StateFlow<TelegramLogin> = _login
    private val _chats = MutableStateFlow<List<TelegramChat>>(emptyList())
    val chats: StateFlow<List<TelegramChat>> = _chats
    private val _chatsLoading = MutableStateFlow(false)
    val chatsLoading: StateFlow<Boolean> = _chatsLoading
    private val _online = MutableStateFlow(false)
    val online: StateFlow<Boolean> = _online

    /** The account left Telegram on this device, here or from the phone. */
    var onSignedOut: (() -> Unit)? = null

    private val keyFile = File(setup.folder, "key")
    private val signedInFile = File(setup.folder, "signed-in")

    /** The account was connected here, and [start] brings it back without the phone. */
    val wasConnected: Boolean get() = signedInFile.exists()

    // ==================== CONNECTING ====================

    /** [signIn] shows a QR code when no account is connected. */
    fun start(signIn: Boolean) {
        synchronized(lock) {
            if (signIn) signInWanted = true
            val state = _login.value
            if (client != 0) {
                // Still closing after the last time
                if (state is TelegramLogin.Leaving || state is TelegramLogin.Failed) startAgain = true
                if (state is TelegramLogin.Failed) tell("close")
                return
            }
            if (!signIn && !wasConnected) return
            open()
        }
    }

    private fun open() {
        startAgain = false
        signedOut = false
        _login.value = TelegramLogin.Starting
        setup.folder.mkdirs()
        client = try {
            library.newClient()
        } catch (_: Throwable) {
            _login.value = TelegramLogin.Failed("Telegram cannot start on this device")
            return
        }
        if (loop == null) loop = thread(name = "telegram", isDaemon = true) { listen() }
        // The library starts to talk only after a first request
        tell("getOption") { put("name", "version") }
    }

    /** The viewer went away from the QR code. */
    fun cancelSignIn() {
        synchronized(lock) {
            signInWanted = false
            startAgain = false
            if (client == 0) {
                if (_login.value is TelegramLogin.Failed) _login.value = TelegramLogin.Off
                return
            }
            if (_login.value is TelegramLogin.Ready || _login.value is TelegramLogin.Leaving || wasConnected) return
            _login.value = TelegramLogin.Leaving
            signedOut = true
        }
        tell("destroy")
    }

    fun signOut() {
        if (client == 0) return
        _login.value = TelegramLogin.Leaving
        scope.launch {
            // Without the internet the account cannot be told, but it leaves this device anyway
            runCatching { ask("logOut", limitMs = 10_000L) }
            withTimeoutOrNull(10_000L) { login.first { it !is TelegramLogin.Leaving } }
            if (_login.value is TelegramLogin.Leaving) {
                signedOut = true
                tell("destroy")
            }
        }
    }

    /** The password goes only to Telegram and is not kept. */
    fun sendPassword(password: String) {
        val asked = _login.value as? TelegramLogin.Password ?: return
        _login.value = asked.copy(wrong = false, checking = true)
        scope.launch {
            try {
                ask("checkAuthenticationPassword") { put("password", password) }
            } catch (e: Exception) {
                if (_login.value !is TelegramLogin.Password) return@launch
                val wrong = (e as? TelegramError)?.text.orEmpty().contains("PASSWORD_HASH_INVALID")
                _login.value = if (wrong) asked.copy(wrong = true, checking = false) else TelegramLogin.Failed(reasonOf(e))
            }
        }
    }

    /** While nobody looks at the app there is no reason to keep a connection. */
    fun setVisible(visible: Boolean) {
        if (client == 0) return
        tell("setNetworkType") { putJsonObject("type") { put("@type", if (visible) "networkTypeOther" else "networkTypeNone") } }
    }

    /** Waits for the account that was connected before. */
    suspend fun ready() {
        start(signIn = false)
        val state = withTimeoutOrNull(START_LIMIT_MS) { login.first { it is TelegramLogin.Ready || it is TelegramLogin.Off || it is TelegramLogin.Failed } }
            ?: throw IOException(TelegramError.NO_ANSWER)
        if (state is TelegramLogin.Failed) throw TelegramError(0, state.text)
        if (state !is TelegramLogin.Ready) throw TelegramError(0, TelegramError.NOT_CONNECTED)
    }

    // ==================== ASKING ====================

    private fun tell(type: String, fill: JsonObjectBuilder.() -> Unit = {}) {
        val to = client
        if (to != 0) library.send(to, buildJsonObject { put("@type", type); fill() }.toString())
    }

    /** Throws [TelegramError] when Telegram refuses, and [IOException] when it does not answer. */
    suspend fun ask(type: String, limitMs: Long = ANSWER_LIMIT_MS, fill: JsonObjectBuilder.() -> Unit = {}): JsonObject {
        val to = client
        if (to == 0) throw TelegramError(0, TelegramError.NOT_CONNECTED)
        val id = counter.incrementAndGet().toString()
        val answer = CompletableDeferred<JsonObject>()
        waiting[id] = answer
        try {
            library.send(to, buildJsonObject { put("@type", type); put("@extra", id); fill() }.toString())
            val result = withTimeoutOrNull(limitMs) { answer.await() } ?: throw IOException(TelegramError.NO_ANSWER)
            if (result.type == "error") throw errorOf(result)
            return result
        } finally {
            waiting.remove(id)
        }
    }

    private fun errorOf(answer: JsonObject): TelegramError {
        val code = answer.int("code")
        val text = answer.text("message")
        return TelegramError(code, if (code == 429 || text.startsWith("FLOOD")) TelegramError.WAIT else text)
    }

    private fun reasonOf(e: Throwable): String = e.message?.takeIf { it.isNotBlank() } ?: TelegramError.NO_ANSWER

    // ==================== LISTENING ====================

    private fun listen() {
        var publishedAt = 0L
        while (true) {
            val text = library.receive(0.4)
            if (text != null) {
                runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()?.let { message ->
                    if (message.int("@client_id") == client) runCatching { onMessage(message) }
                }
            }
            // A busy account gets many messages a second, and the list on the screen does not have to follow each
            val now = System.nanoTime() / 1_000_000L
            if (chatsChanged && (text == null || now - publishedAt > 400L)) {
                publishedAt = now
                publishChats()
            }
            synchronized(lock) {
                if (client == 0) {
                    loop = null
                    return
                }
            }
        }
    }

    private fun onMessage(message: JsonObject) {
        // Also an answer may tell the state of a file
        if (message.type == "file") onFile(message)
        val extra = message.text("@extra")
        if (extra.isNotEmpty()) {
            waiting[extra]?.complete(message)
            return
        }
        when (message.type) {
            "updateAuthorizationState" -> message.obj("authorization_state")?.let { onLoginState(it) }
            "updateFile" -> message.obj("file")?.let { onFile(it) }
            "updateConnectionState" -> _online.value = message.obj("state")?.type in setOf("connectionStateReady", "connectionStateUpdating")
            "updateOption" -> if (message.text("name") == "my_id") {
                myId = message.obj("value")?.long("value") ?: 0L
                chatsChanged = true
            }
            else -> onChatUpdate(message)
        }
    }

    private fun onLoginState(state: JsonObject) {
        when (state.type) {
            "authorizationStateWaitTdlibParameters" -> scope.launch { sendSetup() }
            "authorizationStateWaitPhoneNumber" -> if (signInWanted) {
                scope.launch {
                    try {
                        ask("requestQrCodeAuthentication") { put("other_user_ids", JsonArray(emptyList())) }
                    } catch (e: Exception) {
                        if (_login.value is TelegramLogin.Starting) _login.value = TelegramLogin.Failed(reasonOf(e))
                    }
                }
            } else {
                // The connection was ended from the phone while the app was closed
                signedOut = true
                _login.value = TelegramLogin.Leaving
                tell("destroy")
            }
            // Comes again with another link when the code gets old
            "authorizationStateWaitOtherDeviceConfirmation" -> if (_login.value !is TelegramLogin.Leaving) _login.value = TelegramLogin.Qr(state.text("link"))
            "authorizationStateWaitPassword" -> if (_login.value !is TelegramLogin.Leaving) _login.value = TelegramLogin.Password(state.text("password_hint"))
            "authorizationStateReady" -> {
                signInWanted = false
                runCatching { signedInFile.writeText("1") }
                _login.value = TelegramLogin.Ready
                scope.launch { loadAccount() }
            }
            "authorizationStateLoggingOut" -> {
                signedOut = true
                _login.value = TelegramLogin.Leaving
            }
            "authorizationStateClosing" -> {}
            "authorizationStateClosed" -> onClosed()
            else -> _login.value = TelegramLogin.Failed("Telegram asks for another step. Sign in on the phone first and try again")
        }
    }

    private suspend fun sendSetup() {
        try {
            ask("setTdlibParameters") {
                put("use_test_dc", setup.testServers)
                put("database_directory", File(setup.folder, "data").path)
                put("files_directory", filesFolder.path)
                put("database_encryption_key", keyOfFiles())
                put("use_file_database", true)
                put("use_chat_info_database", true)
                put("use_message_database", true)
                put("use_secret_chats", false)
                put("api_id", setup.apiId)
                put("api_hash", setup.apiHash)
                put("system_language_code", setup.language)
                put("device_model", setup.device)
                put("system_version", "")
                put("application_version", setup.appVersion)
            }
        } catch (e: Exception) {
            if (e is TelegramError && e.code == 401 && !signedOut) {
                // The key of the files is lost (the storage of keys was cleared), so they are of no use any more
                signedOut = true
                startAgain = signInWanted
                _login.value = TelegramLogin.Leaving
                tell("destroy")
            } else if (_login.value !is TelegramLogin.Leaving) {
                _login.value = TelegramLogin.Failed(reasonOf(e))
            }
        }
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun keyOfFiles(): String {
        runCatching { setup.unprotect(keyFile.readText()) }.getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
        val key = Base64.encode(ByteArray(32).also { SecureRandom().nextBytes(it) })
        keyFile.writeText(setup.protect(key))
        return key
    }

    private fun onClosed() {
        val left: Boolean
        synchronized(lock) {
            left = signedOut && wasConnected
            client = 0
            if (signedOut) setup.folder.deleteRecursively()
            waiting.values.forEach { it.completeExceptionally(TelegramError(0, TelegramError.NOT_CONNECTED)) }
            waiting.clear()
            streams.close()
            files.clear()
            synchronized(chatData) { chatData.clear() }
            myId = 0L
            loading?.cancel()
            _chats.value = emptyList()
            _chatsLoading.value = false
            _online.value = false
            if (_login.value !is TelegramLogin.Failed) _login.value = TelegramLogin.Off
            if (startAgain) open()
        }
        if (left) onSignedOut?.invoke()
    }

    // ==================== CHANNELS AND GROUPS ====================

    private class ChatData(val id: Long) {
        var title = ""
        var type: JsonObject? = null
        var photo = 0
        val places = HashMap<String, Long>()
    }

    private val chatData = HashMap<Long, ChatData>()
    @Volatile private var myId = 0L
    @Volatile private var chatsChanged = false
    @Volatile private var sortAll = true
    private var loading: Job? = null

    private suspend fun loadAccount() {
        // What stayed on the disk if the app was closed in the middle of a movie
        runCatching {
            ask("optimizeStorage") {
                listOf("size", "ttl", "count", "immunity_delay").forEach { put(it, 0) }
                put("file_types", JsonArray(listOf("fileTypeVideo", "fileTypeDocument").map { buildJsonObject { put("@type", it) } }))
                put("return_deleted_file_statistics", true)
            }
        }
        loadChats()
    }

    /** Asks for the whole list, also of the archive. */
    fun loadChats() {
        synchronized(lock) {
            if (client == 0 || loading?.isActive == true) return
            sortAll = true
            chatsChanged = true
            _chatsLoading.value = true
            loading = scope.launch {
                runCatching { ask("createPrivateChat") { put("user_id", myId); put("force", false) } }
                for (list in listOf("chatListMain", "chatListArchive")) {
                    // An error with code 404 says that there are no more
                    runCatching {
                        repeat(60) { ask("loadChats") { putJsonObject("chat_list") { put("@type", list) }; put("limit", 100) } }
                    }
                }
                _chatsLoading.value = false
                chatsChanged = true
            }
        }
    }

    private fun onChatUpdate(message: JsonObject) {
        synchronized(chatData) {
            if (message.type == "updateNewChat") {
                val chat = message.obj("chat") ?: return
                val data = chatData.getOrPut(chat.long("id")) { ChatData(chat.long("id")) }
                data.title = chat.text("title")
                data.type = chat.obj("type")
                data.photo = photoOf(chat)
                chat.list("positions").forEach { place(data, it) }
            } else {
                val data = chatData[message.long("chat_id")] ?: return
                when (message.type) {
                    "updateChatTitle" -> data.title = message.text("title")
                    "updateChatPhoto" -> data.photo = photoOf(message)
                    "updateChatPosition" -> message.obj("position")?.let { place(data, it) }
                    "updateChatLastMessage", "updateChatDraftMessage" -> message.list("positions").forEach { place(data, it) }
                    "updateChatRemovedFromList" -> data.places.remove(message.obj("chat_list")?.type)
                    else -> return
                }
            }
            chatsChanged = true
        }
    }

    private fun photoOf(from: JsonObject): Int = from.obj("photo")?.obj("small")?.int("id") ?: 0

    private fun place(data: ChatData, position: JsonObject) {
        val list = position.obj("list")?.type ?: return
        val order = position.long("order")
        if (order == 0L) data.places.remove(list) else data.places[list] = order
    }

    /** Null for talks with people: only channels, groups and the messages that the viewer saved are shown on the TV. */
    private fun kindOf(data: ChatData): TelegramChatKind? {
        val type = data.type ?: return null
        val listed = data.places.containsKey("chatListMain") || data.places.containsKey("chatListArchive")
        return when (type.type) {
            "chatTypeSupergroup" -> (if (type.flag("is_channel")) TelegramChatKind.CHANNEL else TelegramChatKind.GROUP).takeIf { listed }
            "chatTypeBasicGroup" -> TelegramChatKind.GROUP.takeIf { listed }
            "chatTypePrivate" -> TelegramChatKind.SAVED.takeIf { myId != 0L && type.long("user_id") == myId }
            else -> null
        }
    }

    private fun publishChats() {
        chatsChanged = false
        val sorted = synchronized(chatData) {
            chatData.values.mapNotNull { data -> kindOf(data)?.let { data to TelegramChat(data.id, data.title, it, data.photo) } }
                .sortedWith(
                    compareByDescending<Pair<ChatData, TelegramChat>> { it.second.kind == TelegramChatKind.SAVED }
                        .thenByDescending { it.first.places["chatListMain"] ?: 0L }
                        .thenByDescending { it.first.places["chatListArchive"] ?: 0L }
                ).map { it.second }
        }
        // New messages change the order all the time. The list must not move under the hand of the viewer.
        val before = _chats.value.withIndex().associate { it.value.id to it.index }
        _chats.value = if (sortAll) sorted else sorted.sortedBy { before[it.id] ?: Int.MAX_VALUE }
        if (!_chatsLoading.value) sortAll = false
    }

    internal fun chatTitle(chatId: Long): String = synchronized(chatData) { chatData[chatId]?.title.orEmpty() }

    internal fun isShown(chatId: Long): Boolean = synchronized(chatData) { chatData[chatId]?.let { kindOf(it) } != null }

    // ==================== MESSAGES ====================

    suspend fun findVideo(link: TelegramLink): TelegramVideo {
        ready()
        suspend fun read(): JsonObject {
            runCatching { ask("getChat") { put("chat_id", link.chatId) } }
            return ask("getMessage") { put("chat_id", link.chatId); put("message_id", link.messageId) }
        }
        val message = try {
            read()
        } catch (e: TelegramError) {
            // Right after the start the library may not know the chat yet
            if (!chatsLoading.value) throw goneOr(e)
            withTimeoutOrNull(ANSWER_LIMIT_MS) { chatsLoading.first { !it } }
            try { read() } catch (again: TelegramError) { throw goneOr(again) }
        }
        return readVideo(message, chatTitle(link.chatId)) ?: throw TelegramError(404, TelegramError.GONE)
    }

    private fun goneOr(e: TelegramError) = if (e.code == 404 || e.code == 400) TelegramError(e.code, TelegramError.GONE) else e

    suspend fun advertisement(chatId: Long): TelegramAd? {
        val ad = ask("getChatSponsoredMessages") { put("chat_id", chatId) }.list("messages").firstOrNull() ?: return null
        val content = ad.obj("content")
        return TelegramAd(
            messageId = ad.long("message_id"),
            title = ad.text("title"),
            text = (content?.obj("text") ?: content?.obj("caption"))?.text("text").orEmpty(),
            button = ad.text("button_text"),
            url = ad.obj("sponsor")?.text("url").orEmpty(),
            recommended = ad.flag("is_recommended")
        )
    }

    fun openChat(chatId: Long) = tell("openChat") { put("chat_id", chatId) }

    fun closeChat(chatId: Long) = tell("closeChat") { put("chat_id", chatId) }

    /** Counts a view, as in every app of Telegram. The chat is not marked as read on the phone. */
    fun viewed(chatId: Long, messageId: Long, isAd: Boolean = false) = tell("viewMessages") {
        put("chat_id", chatId)
        put("message_ids", JsonArray(listOf(JsonPrimitive(messageId))))
        putJsonObject("source") { put("@type", if (isAd) "messageSourceChatHistory" else "messageSourceSearch") }
        put("force_read", false)
    }

    fun adOpened(chatId: Long, messageId: Long) = tell("clickChatSponsoredMessage") {
        put("chat_id", chatId)
        put("message_id", messageId)
        put("is_media_click", false)
        put("from_fullscreen", false)
    }

    // ==================== FILES ====================

    /** What of a file is already on the disk. */
    class FileState(
        val size: Long,
        val path: String,
        val complete: Boolean,
        val active: Boolean,
        val from: Long,
        val length: Long,
        val onDisk: Long
    ) {
        /** How many bytes can be read from here. */
        fun readyAt(position: Long): Long = when {
            path.isEmpty() -> 0L
            complete -> size - position
            position in from until from + length -> from + length - position
            else -> 0L
        }
    }

    internal val filesFolder = File(setup.folder, "files")
    private val files = ConcurrentHashMap<Int, FileState>()
    internal val fileChanged = Object()
    val streams = TelegramStreams(this)

    internal fun file(id: Int): FileState? = files[id]

    private fun onFile(file: JsonObject) {
        val local = file.obj("local") ?: return
        files[file.int("id")] = FileState(
            size = file.long("size").takeIf { it > 0L } ?: file.long("expected_size"),
            path = local.text("path"),
            complete = local.flag("is_downloading_completed"),
            active = local.flag("is_downloading_active"),
            from = local.long("download_offset"),
            length = local.long("downloaded_prefix_size"),
            onDisk = local.long("downloaded_size")
        )
        synchronized(fileChanged) { fileChanged.notifyAll() }
    }

    internal suspend fun download(id: Int, from: Long, length: Long) = ask("downloadFile") {
        put("file_id", id)
        put("priority", 32)
        put("offset", from)
        put("limit", length)
        put("synchronous", false)
    }

    internal suspend fun deleteFile(id: Int) {
        runCatching { ask("cancelDownloadFile") { put("file_id", id); put("only_if_pending", false) } }
        ask("deleteFile") { put("file_id", id) }
        files.remove(id)
    }

    internal fun later(action: suspend () -> Unit) = scope.launch { runCatching { action() } }

    /** The picture if it was already brought. */
    fun picturePath(id: Int): String? = files[id]?.takeIf { it.complete }?.path

    /** A small picture. Null when it cannot be had. */
    suspend fun picture(id: Int): String? {
        if (id == 0) return null
        files[id]?.takeIf { it.complete && File(it.path).exists() }?.let { return it.path }
        val answer = runCatching {
            ask("downloadFile", limitMs = 60_000L) {
                put("file_id", id)
                put("priority", 1)
                put("offset", 0)
                put("limit", 0)
                put("synchronous", true)
            }
        }.getOrNull() ?: return null
        return answer.obj("local")?.takeIf { it.flag("is_downloading_completed") }?.text("path")
    }

    private companion object {
        const val ANSWER_LIMIT_MS = 30_000L
        const val START_LIMIT_MS = 30_000L
    }
}
