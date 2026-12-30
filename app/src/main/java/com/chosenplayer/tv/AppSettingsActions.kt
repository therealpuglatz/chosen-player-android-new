package com.chosenplayer.tv

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.lifecycle.viewModelScope
import com.chosenplayer.tv.backup.BackupTransferServer
import com.chosenplayer.tv.backup.BackupVault
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.pairing.PhonePairingServer
import com.chosenplayer.tv.player.FaultLog
import com.chosenplayer.tv.storage.SecretStore
import com.chosenplayer.tv.ui.theme.applyAppThemePreset
import com.chosenplayer.tv.updates.ApkUpdateService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ==================== EPG & APK UPDATES ====================

fun AppViewModel.syncEpg(force: Boolean) {
    if (!force && epgSyncJob?.isActive == true) return
    epgSyncJob = viewModelScope.launch {
        val servers = _ui.value.servers.filter { it.connected }
        epgEngine.countries = withContext(Dispatchers.Default) {
            servers.flatMapTo(HashSet()) { srv -> srv.liveChannels.map { it.countryHint } }.apply { remove("") }
        }
        // The engine itself says when there is something new to show
        epgEngine.syncEnabledSources(force) { done, total ->
            _ui.value = _ui.value.copy(epgStatus = "${guideStatus()} · ${tr("Updating")} $done/$total")
        }
    }
}

internal fun AppViewModel.updateText(key: String?): String = Loc.t(key ?: "Unknown error", _ui.value.language)

fun AppViewModel.checkForUpdates(silent: Boolean = false) {
    _ui.value = _ui.value.copy(updateChecking = !silent, updateMessage = "")
    viewModelScope.launch {
        try {
            val info = ApkUpdateService.checkLatestApkRelease()
            _ui.value = _ui.value.copy(
                updateInfo = info,
                updateChecking = false,
                updateMessage = when {
                    info.hasUpdate -> "${updateText("Update Available")}: v${info.version}"
                    silent -> ""
                    else -> "${updateText("You have the latest version")} (v${ApkUpdateService.CURRENT_VERSION})"
                }
            )
        } catch (e: Throwable) {
            if (!silent) {
                _ui.value = _ui.value.copy(updateChecking = false, updateMessage = "${updateText("Update check failed")}: ${updateText(e.message)}")
            }
        }
    }
}

fun AppViewModel.downloadAndInstallApkUpdate() {
    val info = _ui.value.updateInfo ?: return
    if (info.apkDownloadUrl.isBlank()) return
    _ui.value = _ui.value.copy(updateDownloadPct = 0, updateMessage = updateText("Downloading update..."))
    viewModelScope.launch {
        try {
            val apkFile = ApkUpdateService.downloadApk(getApplication(), info) { pct ->
                _ui.value = _ui.value.copy(updateDownloadPct = pct)
            }
            _ui.value = _ui.value.copy(updateDownloadPct = null, updateMessage = updateText("Approve the installation on the screen. If the TV asks to allow installs from Chosen Player, allow it and press again."))
            ApkUpdateService.launchApkInstall(getApplication(), apkFile)
        } catch (e: Throwable) {
            _ui.value = _ui.value.copy(updateDownloadPct = null, updateMessage = "${updateText("Update failed")}: ${updateText(e.message)}")
        }
    }
}

// ==================== v2.0 PLAYER SETTINGS, PARENTAL PIN & BACKUP/RESTORE ====================

fun AppViewModel.updatePlayerSettings(transform: (AppSettings) -> AppSettings) {
    // The saved ones: the language, the theme and the last channel are saved without going through here
    val updated = transform(storage.loadSettings())
    storage.saveSettings(updated)
    player.applySettings(updated)
    _ui.value = _ui.value.copy(appSettings = updated)
}

// ==================== REPORT OF FAULTS ====================

/** The details of the subscriptions must never reach the report, also when a server prints them in its answer. */
internal fun AppViewModel.hideServersInReport() {
    viewModelScope.launch(Dispatchers.Default) {
        _ui.map { state -> state.servers.map { it.profile } }.distinctUntilChanged().collect { hideInReport(it) }
    }
}

internal fun hideInReport(servers: List<ServerProfile>) {
    val words = servers.flatMap { server ->
        val inAddress = listOf(server.url, server.customEpgUrl).flatMap { url ->
            url.substringAfter('?', "").split('&').filter { it.substringBefore('=').lowercase() in listOf("username", "password", "token", "mac") }.map { Uri.decode(it.substringAfter('=', "")) }
        }
        val mac = SecretStore.unprotect(server.protectedMac)
        inAddress + server.username + SecretStore.unprotect(server.protectedPassword) + mac + mac.replace(":", "")
    }
    FaultLog.hide(words, servers.map { FaultLog.hostOf(it.url) })
}

fun AppViewModel.openFaultReport() {
    closeFaultReport()
    viewModelScope.launch {
        val text = withContext(Dispatchers.Default) {
            hideInReport(_ui.value.servers.map { it.profile })
            faultReportText(getApplication(), _ui.value.appSettings, _ui.value.servers)
        }
        val server = BackupTransferServer(_ui.value.language, null, text) { false }
        val ip = PhonePairingServer.detectLanIpAddress()
        val url = if (ip.startsWith("127.")) "" else runCatching { server.start(ip) }.getOrDefault("")
        if (url.isNotEmpty()) reportServer = server
        _ui.value = _ui.value.copy(faultReport = FaultReport(url, FaultLog.last(if (url.isEmpty()) 14 else 5)))
    }
}

fun AppViewModel.closeFaultReport() {
    runCatching { reportServer?.stop() }
    reportServer = null
    if (_ui.value.faultReport != null) _ui.value = _ui.value.copy(faultReport = null)
}

internal fun faultReportText(context: Context, s: AppSettings, servers: List<RuntimeServerState>): String {
    val head = listOf(
        "Chosen Player ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), Android TV",
        "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT}), ${Build.SUPPORTED_ABIS.joinToString()}",
        "buffer=${s.bufferSize}, decoder=${s.decoderMode}, tunneling=${s.enableTunneling}, afr=${s.enableAfr}, own user agent=${s.globalUserAgent.isNotBlank()}",
        memoryText(context),
        "servers: " + servers.joinToString { "${it.profile.type}${if (it.connected) " connected" else ""}${if (it.profile.customUserAgent.isNotBlank()) " with its own user agent" else ""}" }
    ).joinToString("\n")
    return FaultLog.clean(head) + "\n\n" + FaultLog.text() + "\n"
}

// ==================== BACKUP & RESTORE ====================

internal fun AppViewModel.currentBackupData(): BackupBundle {
    val st = _ui.value
    return BackupBundle(
        version = BackupVault.VERSION,
        exportedAtMs = System.currentTimeMillis(),
        // The saved settings also hold the last server, channel, theme and language
        settings = storage.loadSettings(),
        servers = st.servers.map { it.profile },
        favorites = st.favorites,
        customGroups = st.customGroups,
        hiddenCategories = st.hiddenCategories,
        hiddenChannels = st.hiddenChannels,
        watchProgress = st.watchProgress,
        watchedEpisodes = st.watchedEpisodes,
        watchlist = st.watchlist,
        epgOverrides = storage.loadEpgOverrides()
    )
}

internal fun AppViewModel.restoreBlocker(): String? = when {
    recorder.active.value.isRecording -> "Stop the recording before restoring a backup"
    _ui.value.servers.any { it.busy } -> "Wait until the server finishes connecting, then try again"
    else -> null
}

internal fun AppViewModel.applyRestoredBackup(bundle: BackupBundle): Boolean {
    stopPlayback()
    providers.clear()
    addTelegramProvider()
    // Shown servers must match the saved ones, also when lastServerId points to a server that is gone
    val activeId = bundle.settings.lastServerId.takeIf { id -> bundle.servers.any { it.id == id } }
        ?: bundle.servers.firstOrNull()?.id
    val complete = storage.applyBackup(bundle)

    forgetArchivePlace()
    val themeId = bundle.settings.withDefaultTheme().themeId
    applyAppThemePreset(themeId)
    player.applySettings(bundle.settings)
    recorder.customDirPath = bundle.settings.recordingFolderPath
    epgEngine.replaceManualOverrides(bundle.epgOverrides)
    epgEngine.setCustomXmltvUrls(bundle.settings.customXmltvUrls)
    _ui.value = _ui.value.copy(
        appSettings = bundle.settings,
        themeId = themeId,
        language = bundle.settings.language,
        favorites = bundle.favorites,
        customGroups = bundle.customGroups,
        hiddenCategories = bundle.hiddenCategories,
        hiddenChannels = bundle.hiddenChannels,
        recentChannelKeys = bundle.settings.recentChannelKeys,
        watchProgress = bundle.watchProgress,
        watchedEpisodes = bundle.watchedEpisodes,
        watchlist = bundle.watchlist,
        servers = bundle.servers.map { RuntimeServerState(profile = it, statusText = "Offline") },
        activeServerId = activeId,
        selectedChannel = null,
        vodItems = emptyList(),
        seriesItems = emptyList()
    )
    if (activeId != null) connectServer(activeId, autoOpenLastChannel = false)
    return complete
}

// ==================== v2.1 EPG GRID, MANUAL ASSIGN EPG, OFFSET & CUSTOM XMLTV ====================

fun AppViewModel.shiftEpgGridHours(delta: Int) {
    val next = (_ui.value.epgGridOffsetHours + delta).coerceIn(-24, 48)
    _ui.value = _ui.value.copy(epgGridOffsetHours = next)
}

fun AppViewModel.resetEpgGridNow() {
    _ui.value = _ui.value.copy(epgGridOffsetHours = 0)
}

fun AppViewModel.openEpgProgramAction(channel: ChannelItem, program: EpgProgram) {
    _ui.value = _ui.value.copy(epgGridProgramAction = channel to program)
}

fun AppViewModel.closeEpgProgramAction() {
    _ui.value = _ui.value.copy(epgGridProgramAction = null)
}

fun AppViewModel.openAssignEpgDialog(channel: ChannelItem) {
    _ui.value = _ui.value.copy(contextMenuChannel = null, assignEpgChannel = channel)
}

fun AppViewModel.closeAssignEpgDialog() {
    _ui.value = _ui.value.copy(assignEpgChannel = null)
}

fun AppViewModel.assignManualEpg(channel: ChannelItem, xmltvId: String, offsetMinutes: Int) {
    epgEngine.setManualOverride(channel.uniqueKey, xmltvId, offsetMinutes)
    _ui.value = _ui.value.copy(
        assignEpgChannel = null,
        epgRevision = _ui.value.epgRevision + 1,
        statusBanner = "${tr("Guide updated")}: ${channel.name}"
    )
}

fun AppViewModel.adjustServerEpgOffset(serverId: String, deltaMinutes: Int) {
    val cur = storage.loadServers()
    val updated = cur.map { s ->
        if (s.id == serverId) s.copy(epgOffsetMinutes = (s.epgOffsetMinutes + deltaMinutes).coerceIn(-720, 720))
        else s
    }
    storage.saveServers(updated)
    updateServerState(serverId) { st ->
        st.copy(profile = updated.first { it.id == serverId })
    }
    _ui.value = _ui.value.copy(epgRevision = _ui.value.epgRevision + 1)
}

fun AppViewModel.addCustomXmltvUrl(url: String) {
    val clean = url.trim()
    if (!clean.startsWith("http", ignoreCase = true)) return
    updatePlayerSettings { s ->
        if (clean in s.customXmltvUrls) s else s.copy(customXmltvUrls = s.customXmltvUrls + clean)
    }
    epgEngine.setCustomXmltvUrls(_ui.value.appSettings.customXmltvUrls)
    syncEpg(force = false)
}

fun AppViewModel.removeCustomXmltvUrl(url: String) {
    updatePlayerSettings { s -> s.copy(customXmltvUrls = s.customXmltvUrls - url) }
    epgEngine.setCustomXmltvUrls(_ui.value.appSettings.customXmltvUrls)
    _ui.value = _ui.value.copy(epgRevision = _ui.value.epgRevision + 1)
}

// ==================== START WITH THE TV ====================

/** Since Android 10 an app may open by itself only when the user allows it to appear on top of other apps. */
fun AppViewModel.canStartOnBoot(): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || Settings.canDrawOverlays(getApplication())

fun AppViewModel.toggleAutoStartOnBoot() {
    val on = !_ui.value.appSettings.autoStartOnBoot
    updatePlayerSettings { it.copy(autoStartOnBoot = on) }
    if (on && !canStartOnBoot()) askToStartOnBoot()
}

fun AppViewModel.askToStartOnBoot() {
    val app = getApplication<Application>()
    val screen = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${app.packageName}"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val opened = runCatching { app.startActivity(screen) }.isSuccess
    val text = if (opened) "Allow Chosen Player to appear on top of other apps, then come back"
    else "This TV does not let apps open by themselves"
    _ui.value = _ui.value.copy(statusBanner = Loc.t(text, _ui.value.language))
}
