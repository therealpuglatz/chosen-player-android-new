package com.chosenplayer.tv

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.Player
import com.chosenplayer.tv.backup.BackupManager
import com.chosenplayer.tv.backup.BackupTransferServer
import com.chosenplayer.tv.epg.EpgEngine
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.media.ImdbService
import com.chosenplayer.tv.media.SubtitleService
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.pairing.PhonePairingServer
import com.chosenplayer.tv.player.ChosenExoPlayer
import com.chosenplayer.tv.player.FaultLog
import com.chosenplayer.tv.player.ReconnectPolicy
import com.chosenplayer.tv.recording.RecordingCenter
import com.chosenplayer.tv.sources.*
import com.chosenplayer.tv.storage.AppStorage
import com.chosenplayer.tv.telegram.TelegramPager
import com.chosenplayer.tv.ui.theme.applyAppThemePreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val storage = AppStorage(app)
    val epgEngine = EpgEngine(storage)
    val imdbService = ImdbService(storage)
    internal var subtitleService = SubtitleService(app.filesDir)
    internal var subtitleSearchJob: Job? = null
    internal var subtitleLoadJob: Job? = null
    val player = ChosenExoPlayer(app)
    internal val recordings = ChosenApp.recordings(app)
    val recorder = recordings.recorder
    val telegram = ChosenApp.telegram(app)
    internal var telegramPager: TelegramPager? = null
    internal var telegramJob: Job? = null
    internal var telegramAdJob: Job? = null

    internal val loadedSeriesCache = HashMap<String, LinkedHashMap<String, SeriesItem>>()
    internal val loadedVodCache = HashMap<String, LinkedHashMap<String, VodItem>>()
    internal val providers = HashMap<String, SourceProvider>()
    internal val serverRecipes = HashMap<String, ServerRecipe>()
    internal val recipeSaveLock = Any()
    internal val _ui = MutableStateFlow(AppUiState())
    val ui: StateFlow<AppUiState> = _ui

    internal var imdbJob: Job? = null
    internal var focusEpgJob: Job? = null
    internal var seriesLoadJob: Job? = null
    internal var nextEpisodeJob: Job? = null
    var onRequestPip: (() -> Unit)? = null
    internal var heldButton: String? = null // a programmed button that is still down
    internal val playerCommands = MutableSharedFlow<PlayerCommand>(extraBufferCapacity = 2)
    internal var videoNoticeJob: Job? = null
    internal var playbackJob: Job? = null
    internal val reconnect = ReconnectPolicy()
    internal var freshLinkTried = false
    internal var reconnectsBesideRecording = 0
    internal var lastLiveKey: String? = null
    internal val accountAskedAtMs = HashMap<String, Long>()
    internal var appVisible = true
    internal var reopenOnReturn = false
    internal var resumeOnReturn = false
    internal var vodSuggestJob: Job? = null
    internal var seriesSuggestJob: Job? = null
    internal var vodLoadJob: Job? = null
    internal var seriesCatalogJob: Job? = null
    internal var vodMoreJob: Job? = null
    internal var seriesMoreJob: Job? = null
    internal var pairingServer: PhonePairingServer? = null
    internal var reportServer: BackupTransferServer? = null
    internal val vodPageCache = LinkedHashMap<String, Triple<List<VodItem>, Boolean, Int>>()
    internal val seriesPageCache = LinkedHashMap<String, Triple<List<SeriesItem>, Boolean, Int>>()
    internal var liveEpgSearchJob: Job? = null
    internal var archiveEpgSearchJob: Job? = null
    internal var pastJob: Job? = null
    internal var pastServerId = ""
    internal var pastForSearch = false
    internal val pastSilentAtMs = ConcurrentHashMap<String, Long>()
    internal val pastPrograms = ConcurrentHashMap<String, PastPrograms>()
    internal var epgSyncJob: Job? = null
    internal var liveCategoryLoadJob: Job? = null
    internal var openAfterSplash: (() -> Unit)? = null
    internal var archivePlace = ArchivePlace()
    internal var archiveFlow: ArchiveFlow? = null
    internal var activeLiveList: List<ChannelItem> = emptyList()
    internal var afterPin: (() -> Unit)? = null
    internal var afterConfirm: (() -> Unit)? = null

    internal val openApp = object : RecordingCenter.OpenApp {
        override val player get() = this@AppViewModel.player
        override fun provider(serverId: String) = providers[serverId]
        override fun isConnecting(serverId: String) = _ui.value.servers.any { it.profile.id == serverId && it.busy }
    }

    val backup = BackupManager(
        context = app,
        storage = storage,
        scope = viewModelScope,
        language = { _ui.value.language },
        currentData = { currentBackupData() },
        restoreBlocker = { restoreBlocker() },
        applyRestored = { applyRestoredBackup(it) }
    )

    init {
        var settings = storage.loadSettings()
        if (!settings.languageChosenByUser && settings.language != "en") {
            settings = settings.copy(language = "en")
            storage.saveSettings(settings)
        }
        val savedServers = storage.loadServers()
        val favs = storage.loadFavorites()

        val startupServerId = settings.lastServerId
            .takeIf { it.isNotBlank() && savedServers.any { s -> s.id == it } }

        // After the app closed by itself it does less by itself
        val startMode = LastClosing.takeStartMode()
        val connects = startupServerId != null && startMode != StartMode.WITHOUT_SERVER

        archivePlace = storage.loadArchivePlace()
        applyAppThemePreset(settings.themeId)
        player.applySettings(settings)
        recorder.customDirPath = settings.recordingFolderPath
        epgEngine.setCustomXmltvUrls(settings.customXmltvUrls)

        epgEngine.onEpgUpdated = {
            viewModelScope.launch {
                _ui.value = _ui.value.copy(epgStatus = guideStatus(), epgRevision = _ui.value.epgRevision + 1)
                retriggerLiveEpgSearchIfActive()
            }
        }
        recorder.onStatusMessage = { text, detail ->
            viewModelScope.launch { showBanner(text, detail) }
        }
        hideServersInReport()
        recordings.openApp = openApp
        viewModelScope.launch {
            recordings.schedule.collect { _ui.value = _ui.value.copy(scheduledRecordings = it) }
        }
        player.onLinkRejected = { httpCode -> openFreshLink(httpCode) }
        player.onConnectionLost = { hadPlayed, refused -> isArchiveOver(hadPlayed) || scheduleReconnect(hadPlayed, refused) }
        player.onEnded = {
            val ended = _ui.value.nowPlaying
            viewModelScope.launch(Dispatchers.Main) {
                if (_ui.value.nowPlaying === ended && player.exoPlayer.playbackState == Player.STATE_ENDED) onArchiveEnded()
            }
        }
        player.onStartIgnored = { wantedMs -> viewModelScope.launch(Dispatchers.Main) { beginArchiveLater(wantedMs) } }
        player.onJumpFailed = { wantedMs, opened -> viewModelScope.launch(Dispatchers.Main) { onArchiveJumpFailed(wantedMs, opened) } }
        player.onReady = { reconnect.onPlaying(SystemClock.elapsedRealtime()) }
        val loadedGroups = storage.loadCustomGroups()
        val loadedHiddenCats = storage.loadHiddenCategories()
        val loadedHiddenChs = storage.loadHiddenChannels()
        val loadedProgress = storage.loadWatchProgress()
        val loadedWatched = storage.loadWatchedEpisodes()
        val loadedWatchlist = storage.loadWatchlist()
        val loadedRem = storage.loadReminders()
        synchronized(recipeSaveLock) {
            serverRecipes.clear()
            serverRecipes.putAll(storage.loadServerRecipes())
        }

        _ui.value = _ui.value.copy(
            scheduledRecordings = recordings.schedule.value,
            reminders = loadedRem,
            appSettings = settings,
            themeId = settings.themeId,
            language = settings.language,
            favorites = favs,
            customGroups = loadedGroups,
            hiddenCategories = loadedHiddenCats,
            hiddenChannels = loadedHiddenChs,
            recentChannelKeys = settings.recentChannelKeys,
            watchProgress = loadedProgress,
            watchedEpisodes = loadedWatched,
            watchlist = loadedWatchlist,
            servers = savedServers.map { RuntimeServerState(profile = it, statusText = "Offline") },
            activeServerId = startupServerId ?: savedServers.firstOrNull()?.id,
            section = if (connects) MainSection.LIVE_TV else MainSection.SERVERS,
            autoConnectingOnStartup = connects
        )

        watchTelegram()

        if (startupServerId != null && connects) {
            // Right after the TV turns on the network is often not ready yet
            connectServer(startupServerId, autoOpenLastChannel = startMode == StartMode.USUAL, retries = 3)
        }

        viewModelScope.launch {
            var tick = 0
            while (true) {
                delay(1000)
                player.pollProgress()
                watchArchive()
                tick++
                if (tick % 5 == 0) {
                    saveActiveVodProgressIfNeeded()
                    recordings.check()
                }
                if (tick % 10 == 0) checkReminders()
                if (appVisible) {
                    val minute = System.currentTimeMillis() / 60_000L
                    if (minute != _ui.value.clockMinute) _ui.value = _ui.value.copy(clockMinute = minute)
                    if (tick % 60 == 0 && _ui.value.appSettings.autoSyncEpg && epgEngine.isSyncDue() &&
                        (startMode != StartMode.WITHOUT_SERVER || _ui.value.servers.any { it.connected })
                    ) syncEpg(false)
                }
                val endMs = _ui.value.sleepTimerEndMs
                if (endMs > 0L) {
                    val remMs = endMs - System.currentTimeMillis()
                    if (remMs <= 0L) {
                        stopPlayback()
                        _ui.value = _ui.value.copy(
                            sleepTimerEndMs = 0L,
                            sleepTimerRemainingMin = 0,
                            isFullscreen = false,
                            statusBanner = tr("Sleep timer finished")
                        )
                    } else {
                        val remMin = ((remMs + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
                        if (remMin != _ui.value.sleepTimerRemainingMin) {
                            _ui.value = _ui.value.copy(sleepTimerRemainingMin = remMin)
                        }
                    }
                }
            }
        }

        viewModelScope.launch {
            if (!settings.autoSyncEpg || startMode == StartMode.WITHOUT_SERVER) return@launch
            // First the channels and the picture, and then the guides: they take the line and the processor for a while
            withTimeoutOrNull(30_000L) { _ui.first { st -> st.servers.any { it.connected } } }
            delay(8_000L)
            syncEpg(false)
        }
        viewModelScope.launch {
            delay(4000)
            checkForUpdates(silent = true)
        }
    }

    fun dismissSplash() {
        if (!_ui.value.showSplash) return
        _ui.value = _ui.value.copy(showSplash = false)
        val open = openAfterSplash
        openAfterSplash = null
        open?.invoke()
    }

    /** The Back button, when no dialog is open. */
    fun onBack() {
        val st = _ui.value
        when {
            st.showSplash -> dismissSplash()
            st.isFullscreen -> setFullscreen(false)
            st.section == MainSection.TELEGRAM && st.telegramPage != null -> closeTelegramPage()
            st.section != MainSection.HOME -> setSection(MainSection.HOME)
            else -> requestExitDialog()
        }
    }

    // ==================== CONFIRMATION BEFORE DELETING ====================

    internal fun askToDelete(question: String, name: String, delete: () -> Unit) {
        afterConfirm = delete
        _ui.value = _ui.value.copy(deleteQuestion = question, deleteName = name)
    }

    fun askToDeleteServer(server: ServerProfile) = askToDelete("Delete this server?", server.name) { deleteServer(server.id) }

    fun askToDeleteRecording(item: RecordingFileItem) = askToDelete("Delete this recording?", item.channelName) { deleteRecording(item) }

    fun askToDeleteCustomGroup(groupId: String) {
        val group = _ui.value.customGroups.firstOrNull { it.id == groupId } ?: return
        askToDelete("Delete this group?", group.name) { deleteCustomGroup(groupId) }
    }

    fun confirmDelete() {
        val delete = afterConfirm
        cancelDelete()
        delete?.invoke()
    }

    fun cancelDelete() {
        afterConfirm = null
        _ui.value = _ui.value.copy(deleteQuestion = "", deleteName = "")
    }

    fun requestExitDialog() {
        if (_ui.value.showSplash) return
        _ui.value = _ui.value.copy(showExitDialog = true)
    }

    fun dismissExitDialog() {
        _ui.value = _ui.value.copy(showExitDialog = false)
    }

    fun setTheme(themeId: String) {
        applyAppThemePreset(themeId)
        val cur = storage.loadSettings()
        storage.saveSettings(cur.copy(themeId = themeId, themeChosenByUser = true))
        _ui.value = _ui.value.copy(themeId = themeId)
    }

    fun setSection(sec: MainSection) {
        if (askPin(isSectionLocked(sec)) { applySectionSwitch(sec) }) return
        applySectionSwitch(sec)
    }

    internal fun applySectionSwitch(sec: MainSection) {
        if (sec != MainSection.LIVE_TV && !_ui.value.isFullscreen && _ui.value.previewingChannelKey != null) stopPlayback()
        if (sec != MainSection.RADIO && _ui.value.playingRadioStation != null) stopPlayback()
        if (sec != MainSection.TELEGRAM) onTelegramLeft()
        _ui.value = _ui.value.copy(section = sec)
        FaultLog.add("screen: $sec")
        FaultLog.save()
        when (sec) {
            MainSection.TELEGRAM -> onTelegramOpened()
            MainSection.ARCHIVE -> resolveConnectedServerId()?.let { readPast(it, searching = false) }
            MainSection.LIVE_SPORTS -> refreshSportsGuide()
            // Loading shows the catalog, but the watch list that was open stays open
            MainSection.VOD -> if (_ui.value.vodItems.isEmpty()) {
                val listOpen = _ui.value.vodWatchlistOnly
                loadVod(categoryId = _ui.value.vodCategoryId)
                _ui.value = _ui.value.copy(vodWatchlistOnly = listOpen)
            }
            MainSection.SERIES -> if (_ui.value.seriesItems.isEmpty()) {
                val listOpen = _ui.value.seriesWatchlistOnly
                loadSeries(categoryId = _ui.value.seriesCategoryId)
                _ui.value = _ui.value.copy(seriesWatchlistOnly = listOpen)
            }
            MainSection.RECORDINGS -> recorder.refreshFiles()
            MainSection.SERVERS -> _ui.value.servers.filter { it.connected }.forEach { refreshAccount(it.profile.id) }
            else -> {}
        }
    }

    fun setLanguage(lang: String) {
        val norm = if (lang.equals("he", true)) "he" else "en"
        val cur = storage.loadSettings()
        storage.saveSettings(cur.copy(language = norm, languageChosenByUser = true))
        _ui.value = _ui.value.copy(language = norm)
        _ui.value = _ui.value.copy(epgStatus = guideStatus())
    }

    fun setFullscreen(fs: Boolean) {
        val exiting = !fs && _ui.value.isFullscreen
        if (exiting) {
            player.pollProgress(force = true)
            saveActiveVodProgressIfNeeded()
        }
        // The channel that plays, not one that was only highlighted in the side list
        val playing = _ui.value.playingChannel
        if (exiting && (_ui.value.section != MainSection.LIVE_TV || !player.state.value.isLive)) stopPlayback()
        _ui.value = _ui.value.copy(
            selectedChannel = if (exiting && playing != null) playing else _ui.value.selectedChannel,
            isFullscreen = fs,
            fullscreenExitNonce = if (exiting) _ui.value.fullscreenExitNonce + 1 else _ui.value.fullscreenExitNonce
        )
    }

    internal fun tr(key: String): String = Loc.t(key, _ui.value.language)

    internal fun guideStatus(): String {
        val channels = epgEngine.totalIndexedChannels
        return "${tr("Guide")}: ${if (channels > 0) "$channels ${tr("Channels")}" else tr("not loaded yet")}"
    }

    /** The usual network problems in words that say what to check. */
    internal fun describe(e: Throwable): String = when (e) {
        is java.net.UnknownHostException -> tr("The server address was not found. Check the internet connection")
        is java.net.SocketTimeoutException, is java.net.ConnectException -> tr("The server does not answer")
        else -> e.message?.let { tr(it) } ?: e.javaClass.simpleName
    }

    /** [text] is a key of Loc, [detail] is shown as is. */
    internal fun showBanner(text: String, detail: String = "") {
        val shown = Loc.t(text, _ui.value.language)
        val line = if (detail.isBlank()) shown else "$shown · $detail"
        _ui.value = _ui.value.copy(statusBanner = line)
        if (_ui.value.isFullscreen) showOverVideo(line)
    }

    // ==================== v2.2 QR PHONE PAIRING, VESPERTV SHELL & HOME HUB ====================

    fun toggleLiveWideEpgMode() {
        saveLook { it.copy(liveAsList = !it.liveAsList) }
    }

    fun toggleSidebarPinned() {
        saveLook { it.copy(menuAlwaysOpen = !it.menuAlwaysOpen) }
    }

    /** Without touching the player, so the small picture goes on. */
    private fun saveLook(change: (AppSettings) -> AppSettings) {
        val updated = change(storage.loadSettings())
        storage.saveSettings(updated)
        _ui.value = _ui.value.copy(appSettings = updated)
    }

    fun shiftInlineEpgHours(delta: Int) {
        val next = (_ui.value.inlineEpgOffsetHours + delta).coerceIn(-12, 48)
        _ui.value = _ui.value.copy(inlineEpgOffsetHours = next)
    }

    fun resetInlineEpgHours() {
        _ui.value = _ui.value.copy(inlineEpgOffsetHours = 0)
    }

    fun resumeLastRecentChannel() {
        val recentKeys = _ui.value.recentChannelKeys
        val allChannels = _ui.value.servers.filter { it.connected }.flatMap { it.liveChannels }
        val target = recentKeys.firstNotNullOfOrNull { key ->
            allChannels.firstOrNull { it.uniqueKey == key }
        } ?: allChannels.firstOrNull()
        if (target != null) {
            setSection(MainSection.LIVE_TV)
            playChannel(target, goFullscreen = false)
        } else {
            setSection(MainSection.LIVE_TV)
        }
    }

    fun openQrPairingDialog() {
        closeQrPairingDialog()
        val lang = _ui.value.language
        try {
            val srv = PhonePairingServer(lang = lang) { payload ->
                viewModelScope.launch(Dispatchers.Main) {
                    _ui.value = _ui.value.copy(
                        qrPairingMessage = "✓ ${payload.name} — ${Loc.t("Server received from phone!", _ui.value.language)}",
                        statusBanner = "${payload.name}: ${Loc.t("Server received from phone!", _ui.value.language)}"
                    )
                    saveServer(
                        existingId = null,
                        name = payload.name,
                        type = payload.type,
                        url = payload.url,
                        username = payload.username,
                        passwordPlain = payload.password,
                        macPlain = payload.mac,
                        customEpgUrl = payload.customEpgUrl,
                        customUserAgent = payload.customUserAgent
                    )
                }
            }
            val url = srv.start()
            pairingServer = srv
            _ui.value = _ui.value.copy(
                showQrPairingDialog = true,
                qrPairingUrl = url,
                qrPairingMessage = Loc.t("Waiting for server from phone...", lang)
            )
        } catch (t: Throwable) {
            _ui.value = _ui.value.copy(
                showQrPairingDialog = false,
                statusBanner = "${tr("Error")}: ${describe(t)}"
            )
        }
    }

    fun closeQrPairingDialog() {
        runCatching { pairingServer?.stop() }
        pairingServer = null
        _ui.value = _ui.value.copy(showQrPairingDialog = false, qrPairingMessage = "")
    }

    override fun onCleared() {
        super.onCleared()
        backup.release()
        closeFaultReport()
        telegram?.onSignedOut = null
        runCatching {
            player.pollProgress(force = true)
            saveActiveVodProgressIfNeeded()
        }
        runCatching { pairingServer?.stop() }
        pairingServer = null
        // The recording goes on by itself: it loses the connection of the player and opens its own
        if (recordings.openApp === openApp) {
            recordings.openApp = null
            recorder.onStatusMessage = null
        }
        player.release()
    }
}
