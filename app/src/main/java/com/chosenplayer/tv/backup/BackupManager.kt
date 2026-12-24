package com.chosenplayer.tv.backup

import android.content.Context
import android.net.Uri
import com.chosenplayer.tv.model.BackupBundle
import com.chosenplayer.tv.pairing.PhonePairingServer
import com.chosenplayer.tv.storage.AppStorage
import com.chosenplayer.tv.storage.SecretStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

enum class BackupStep {
    CREATE,      // choose a password
    SAVED,       // copy the new file to a phone or a USB drive
    PICK_SOURCE, // choose which backup to restore
    RECEIVE,     // waiting for a file from the phone
    UNLOCK,      // type the password of the chosen backup
    CONFIRM_OLD  // old backup without a password
}

/** Texts are keys of Loc, except [detail] which is shown as is. */
data class BackupUiState(
    val step: BackupStep? = null,
    val busy: Boolean = false,
    val files: List<File> = emptyList(),
    val fileName: String = "",
    val phoneUrl: String = "",
    val error: String = "",
    val message: String = "",
    val detail: String = ""
)

/** Runs the backup and restore dialogs. All state changes happen on the main thread. */
class BackupManager(
    private val context: Context,
    private val storage: AppStorage,
    private val scope: CoroutineScope,
    private val language: () -> String,
    private val currentData: () -> BackupBundle,
    /** Returns a Loc key that explains why a restore cannot start now, or null. */
    private val restoreBlocker: () -> String?,
    /** Saves and shows the restored data. Returns false when not everything could be saved. */
    private val applyRestored: (BackupBundle) -> Boolean
) {
    companion object {
        const val MAX_FILE_BYTES = 16 * 1024 * 1024
    }

    private val _state = MutableStateFlow(BackupUiState())
    val state: StateFlow<BackupUiState> = _state

    private var phoneServer: BackupTransferServer? = null
    private var savedFile: File? = null
    private var chosen: BackupContent? = null

    fun startCreate() {
        reset(BackupUiState(step = BackupStep.CREATE))
    }

    fun startRestore() {
        reset(BackupUiState(step = BackupStep.PICK_SOURCE, files = storage.listBackupFiles()))
    }

    fun close() {
        // Saving the restored data takes a moment and must not be cut in the middle
        if (_state.value.busy) return
        reset(BackupUiState(message = _state.value.message, detail = _state.value.detail))
    }

    fun release() {
        phoneServer?.stop()
        phoneServer = null
    }

    fun create(password: String) {
        if (password.length < BackupVault.MIN_PASSWORD_LENGTH) return
        runBusy("The backup could not be saved") {
            val data = currentData()
            val file = withContext(Dispatchers.Default) {
                val portable = BackupFormat.withPortableSecrets(data, SecretStore::unprotect)
                storage.saveBackupFile(BackupFormat.lock(portable, password))
            }
            savedFile = file
            _state.update {
                it.copy(
                    step = BackupStep.SAVED,
                    fileName = file.name,
                    phoneUrl = openPhonePage(file),
                    message = "Backup saved",
                    detail = file.name
                )
            }
        }
    }

    /** Writes the backup that was just created to a place the user picked. */
    fun saveCopyTo(target: Uri) {
        val file = savedFile ?: return
        runBusy("The backup could not be saved") {
            withContext(Dispatchers.IO) {
                val out = context.contentResolver.openOutputStream(target) ?: throw IOException("No output")
                out.use { o -> file.inputStream().use { it.copyTo(o) } }
            }
            _state.update { it.copy(message = "A copy was saved") }
        }
    }

    fun receiveFromPhone() {
        release()
        val url = openPhonePage(null)
        _state.update {
            if (url.isEmpty()) it.copy(error = "No local network connection")
            else it.copy(step = BackupStep.RECEIVE, phoneUrl = url, error = "")
        }
    }

    fun openFile(file: File) = openText(file.name) { readLimited(file.inputStream()) }

    fun openFrom(source: Uri) = openText("") {
        readLimited(context.contentResolver.openInputStream(source) ?: throw IOException("No input"))
    }

    fun noFilePicker() {
        _state.update { it.copy(error = "This device has no file picker. Use the phone instead.") }
    }

    fun unlock(password: String) {
        val box = (chosen as? BackupContent.Locked)?.box ?: return
        runBusy("The backup could not be restored") {
            val bundle = withContext(Dispatchers.Default) { BackupFormat.unlock(box, password) }
            if (bundle == null) _state.update { it.copy(error = "Wrong password, or the file is damaged") }
            else restore(bundle)
        }
    }

    fun confirmOld() {
        val bundle = (chosen as? BackupContent.Old)?.bundle ?: return
        runBusy("The backup could not be restored") { restore(bundle) }
    }

    private suspend fun restore(bundle: BackupBundle) {
        val blocker = restoreBlocker()
        if (blocker != null) {
            _state.update { it.copy(error = blocker) }
            return
        }
        val existing = storage.loadServers()
        val restored = withContext(Dispatchers.Default) {
            BackupFormat.serversForThisDevice(bundle, existing, SecretStore::protect, SecretStore::unprotect)
        }
        val complete = applyRestored(bundle.copy(servers = restored.servers, secrets = emptyList()))
        reset(
            BackupUiState(
                message = when {
                    !complete -> "Part of the backup could not be saved. Check the free space and restore again."
                    restored.missingSecrets > 0 -> "Backup restored, but some servers need their password or MAC again:"
                    else -> "Backup restored"
                },
                detail = if (complete && restored.missingSecrets > 0) restored.missingSecrets.toString() else ""
            )
        )
    }

    private fun openText(name: String, read: () -> String) {
        runBusy("The file could not be read") {
            val content = withContext(Dispatchers.IO) { BackupFormat.read(read()) }
            if (content == null) _state.update { it.copy(error = "This is not a backup of Chosen Player for Android") }
            else show(content, name)
        }
    }

    private fun show(content: BackupContent, name: String) {
        release()
        chosen = content
        _state.update {
            it.copy(
                step = if (content is BackupContent.Locked) BackupStep.UNLOCK else BackupStep.CONFIRM_OLD,
                fileName = name,
                error = ""
            )
        }
    }

    /** Opens the page for the phone and returns its address, or an empty text without a network. */
    private fun openPhonePage(fileToSend: File?): String {
        val server = BackupTransferServer(language(), fileToSend) { text ->
            val content = BackupFormat.read(text)
            if (content != null) {
                scope.launch(Dispatchers.Main) {
                    if (_state.value.step == BackupStep.RECEIVE) show(content, "")
                }
            }
            content != null
        }
        val ip = PhonePairingServer.detectLanIpAddress()
        val url = if (ip.startsWith("127.")) "" else runCatching { server.start(ip) }.getOrDefault("")
        if (url.isNotEmpty()) phoneServer = server
        return url
    }

    private fun runBusy(failure: String, block: suspend () -> Unit) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, error = "") }
        scope.launch(Dispatchers.Main) {
            try {
                block()
            } catch (e: Exception) {
                _state.update { it.copy(error = failure) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    private fun reset(next: BackupUiState) {
        release()
        chosen = null
        savedFile = null
        _state.value = next
    }

    private fun readLimited(input: java.io.InputStream): String = input.use { stream ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(65536)
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > MAX_FILE_BYTES) throw IOException("File too large")
        }
        out.toString("UTF-8")
    }
}
