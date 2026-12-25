package com.chosenplayer.tv

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.chosenplayer.tv.backup.BackupManager
import com.chosenplayer.tv.backup.BackupVault
import com.chosenplayer.tv.epg.EpgEngine
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.media.ImdbService
import com.chosenplayer.tv.media.SubtitleService
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.pairing.PhonePairingServer
import com.chosenplayer.tv.player.ChosenExoPlayer
import com.chosenplayer.tv.player.NowPlaying
import com.chosenplayer.tv.player.ReconnectPolicy
import com.chosenplayer.tv.player.StreamRecorder
import com.chosenplayer.tv.recording.RecordingCenter
import com.chosenplayer.tv.sources.*
import com.chosenplayer.tv.storage.AppStorage
import com.chosenplayer.tv.storage.SecretStore
import com.chosenplayer.tv.ui.theme.applyAppThemePreset
import com.chosenplayer.tv.updates.ApkUpdateService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.Locale

enum class MainSection {
    HOME,
    SEARCH,
    LIVE_TV,
    EPG_GRID,
    LIVE_SPORTS,
    ARCHIVE,
    VOD,
    SERIES,
    RADIO,
    FAVORITES,
    HISTORY,
    RECORDINGS,
    SERVERS,
    SETTINGS
}

data class SportsGuideRow(
    val serverId: String,
    val serverName: String,
    val channel: ChannelItem,
    val current: EpgProgram?,
    val next: EpgProgram?,
    val sourceLabel: String
)

data class AppUiState(
    val showSplash: Boolean = true,
    val showExitDialog: Boolean = false,
    val deleteQuestion: String = "", // a key of Loc, empty while nothing is asked
    val deleteName: String = "",
    val showThemesDialog: Boolean = false,
    val showManageGroupsDialog: Boolean = false,
    val showPinDialog: Boolean = false,
    val pinDialogMode: String = "", // "set_pin" or "unlock"
    val pinError: String = "",
    val parentalUnlocked: Boolean = false,
    val themeId: String = "coronation",
    val appSettings: AppSettings = AppSettings(),
    // v2.0 Custom Groups, Hidden, History, Watch Progress, Watchlist, Sleep Timer, Backup
    val customGroups: List<CustomGroup> = emptyList(),
    val hiddenCategories: Set<String> = emptySet(),
    val hiddenChannels: Set<String> = emptySet(),
    val recentChannelKeys: List<String> = emptyList(),
    val previousChannelKey: String? = null,
    val watchProgress: Map<String, WatchProgressEntry> = emptyMap(),
    val watchedEpisodes: Set<String> = emptySet(),
    val watchlist: List<WatchlistEntry> = emptyList(),
    val sleepTimerEndMs: Long = 0L,
    val sleepTimerRemainingMin: Int = 0,
    // v2.1 EPG Grid, Manual Assign EPG, Scheduled Recordings & Reminders
    val assignEpgChannel: ChannelItem? = null,
    val scheduledRecordings: List<ScheduledRecording> = emptyList(),
    val reminders: List<ProgramReminder> = emptyList(),
    val epgGridOffsetHours: Int = 0,
    val epgGridProgramAction: Pair<ChannelItem, EpgProgram>? = null,
    // v2.2 VesperTV Shell, QR Phone Pairing, 4.5h Wide EPG & Infinite Scroll
    val showQrPairingDialog: Boolean = false,
    val qrPairingUrl: String = "",
    val qrPairingMessage: String = "",
    val liveWideEpgMode: Boolean = true,
    val sidebarPinned: Boolean = false,
    val inlineEpgOffsetHours: Int = 0,
    val vodNextPage: Int = 1,
    val vodHasMore: Boolean = false,
    val vodLoadingMore: Boolean = false,
    val seriesNextPage: Int = 1,
    val seriesHasMore: Boolean = false,
    val seriesLoadingMore: Boolean = false,
    val section: MainSection = MainSection.HOME,
    val language: String = "en",
    val statusBanner: String = "",
    val epgStatus: String = "EPG: ...",
    val epgRevision: Int = 0,
    // Changes once a minute, so "now playing" and the progress bars move on also when nothing is pressed
    val clockMinute: Long = 0L,
    val servers: List<RuntimeServerState> = emptyList(),
    val activeServerId: String? = null,
    val selectedCategoryId: String = "*",
    val categorySwitchNonce: Int = 0,
    val liveSearchQuery: String = "",
    val liveSearchEpgHits: Map<String, EpgProgram> = emptyMap(),
    val liveSearchingEpg: Boolean = false,
    val liveCategoryLoading: Boolean = false,
    val selectedChannel: ChannelItem? = null,
    val previewingChannelKey: String? = null,
    val favorites: Set<String> = emptySet(),
    val isFullscreen: Boolean = false,
    val fullscreenExitNonce: Int = 0,
    val zapNonce: Int = 0,
    val autoConnectingOnStartup: Boolean = false,
    // Channel long-press context menu
    val contextMenuChannel: ChannelItem? = null,
    // Radio
    val selectedRadioCategoryId: String = "*",
    val radioSearchQuery: String = "",
    val playingRadioStation: ChannelItem? = null,
    // Live Sports
    val sportsRows: List<SportsGuideRow> = emptyList(),
    val sportsLoading: Boolean = false,
    val sportsOnlyWithEpg: Boolean = true,
    val sportsQuery: String = "",
    // Archive (Catchup-enabled channels)
    val archiveCategoryId: String = "*",
    val archiveSearchQuery: String = "",
    val archiveSearchEpgHits: Map<String, EpgProgram> = emptyMap(),
    val archiveSearchingEpg: Boolean = false,
    val archiveScanStatus: String = "",
    // The item that really plays (selectedChannel is only the highlighted one)
    val nowPlaying: NowPlaying? = null,
    // VOD & Series + Autocomplete Suggestions
    val vodItems: List<VodItem> = emptyList(),
    val vodSuggestions: List<VodItem> = emptyList(),
    val vodSearching: Boolean = false,
    val vodCategoryId: String = "*",
    val vodSearchQuery: String = "",
    val vodWatchlistOnly: Boolean = false,
    val vodLoading: Boolean = false,
    val selectedVod: VodItem? = null,
    val vodDetailsItem: VodItem? = null,
    val seriesItems: List<SeriesItem> = emptyList(),
    val seriesSuggestions: List<SeriesItem> = emptyList(),
    val seriesSearching: Boolean = false,
    val seriesCategoryId: String = "*",
    val seriesSearchQuery: String = "",
    val seriesWatchlistOnly: Boolean = false,
    val seriesLoading: Boolean = false,
    val selectedSeries: SeriesItem? = null,
    val seriesDetailsItem: SeriesItem? = null,
    val seasonsLoading: Boolean = false,
    val episodesLoading: Boolean = false,
    val seasons: List<SeasonItem> = emptyList(),
    val selectedSeason: SeasonItem? = null,
    val episodes: List<EpisodeItem> = emptyList(),
    val selectedImdbForKey: String = "",
    val selectedImdb: ImdbMeta? = null,
    val imdbLoading: Boolean = false,
    // Subtitles
    val showSubtitlesDialog: Boolean = false,
    val subtitleHeaderContext: String = "",
    val subtitleResults: List<SubtitleItem> = emptyList(),
    val subtitlesLoading: Boolean = false,
    val subtitleMessage: String = "",
    // Catchup
    val showCatchupDialog: Boolean = false,
    val catchupLoading: Boolean = false,
    val catchupChannel: ChannelItem? = null,
    val catchupPrograms: List<EpgProgram> = emptyList(),
    // Server Editor Dialog
    val editingServer: ServerProfile? = null,
    val showServerDialog: Boolean = false,
    // Updates
    val updateInfo: UpdateReleaseInfo? = null,
    val updateChecking: Boolean = false,
    val updateDownloadPct: Int? = null,
    val updateMessage: String = ""
) {
    val playingChannel: ChannelItem? get() = (nowPlaying as? NowPlaying.Live)?.channel
}

private const val MAX_PIN_WAIT_MS = 15 * 60_000L

fun ChannelItem.isLockedIn(settings: AppSettings): Boolean =
    uniqueKey in settings.lockedChannels ||
        settings.lockedCategories.isNotEmpty() && (categoryIds + categoryId).any { "$serverId|$it" in settings.lockedCategories }

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val storage = AppStorage(app)
    val epgEngine = EpgEngine(storage)
    val imdbService = ImdbService(storage)
    val subtitleService = SubtitleService(app.filesDir)
    val player = ChosenExoPlayer(app)
    private val recordings = ChosenApp.recordings(app)
    val recorder = recordings.recorder

    private val providers = HashMap<String, SourceProvider>()
    private val serverRecipes = HashMap<String, ServerRecipe>()
    private val recipeSaveLock = Any()
    private val _ui = MutableStateFlow(AppUiState())
    val ui: StateFlow<AppUiState> = _ui

    private var imdbJob: Job? = null
    private var focusEpgJob: Job? = null
    private var seriesLoadJob: Job? = null
    var onRequestPip: (() -> Unit)? = null
    private var playbackJob: Job? = null
    private val reconnect = ReconnectPolicy()
    private var freshLinkTried = false
    private var reconnectsBesideRecording = 0
    private var lastLiveKey: String? = null
    private var appVisible = true
    private var reopenOnReturn = false
    private var resumeOnReturn = false
    private var vodSuggestJob: Job? = null
    private var seriesSuggestJob: Job? = null
    private var vodLoadJob: Job? = null
    private var seriesCatalogJob: Job? = null
    private var vodMoreJob: Job? = null
    private var seriesMoreJob: Job? = null
    private var pairingServer: PhonePairingServer? = null
    private val vodPageCache = LinkedHashMap<String, Triple<List<VodItem>, Boolean, Int>>()
    private val seriesPageCache = LinkedHashMap<String, Triple<List<SeriesItem>, Boolean, Int>>()
    private var liveEpgSearchJob: Job? = null
    private var archiveEpgSearchJob: Job? = null
    private var archivePrewarmJob: Job? = null
    private val archiveCatchupCache = ConcurrentHashMap<String, List<EpgProgram>>()
    private var liveCategoryLoadJob: Job? = null
    private var pendingStartupChannel: Pair<ChannelItem, Boolean>? = null
    private var activeLiveList: List<ChannelItem> = emptyList()
    private var afterPin: (() -> Unit)? = null
    private var afterConfirm: (() -> Unit)? = null

    private val openApp = object : RecordingCenter.OpenApp {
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

        applyAppThemePreset(settings.themeId)
        player.applySettings(settings)
        recorder.customDirPath = settings.recordingFolderPath
        epgEngine.setCustomXmltvUrls(settings.customXmltvUrls)

        epgEngine.onEpgUpdated = {
            viewModelScope.launch {
                _ui.value = _ui.value.copy(epgStatus = "${tr("Guide")}: ${epgEngine.totalIndexedChannels} ${tr("Channels")}", epgRevision = _ui.value.epgRevision + 1)
            }
        }
        recorder.onStatusMessage = { text, detail ->
            viewModelScope.launch { showBanner(text, detail) }
        }
        recordings.openApp = openApp
        viewModelScope.launch {
            recordings.schedule.collect { _ui.value = _ui.value.copy(scheduledRecordings = it) }
        }
        player.onLinkRejected = { httpCode -> openFreshLink(httpCode) }
        player.onConnectionLost = { hadPlayed -> scheduleReconnect(hadPlayed) }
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
            section = if (startupServerId == null) MainSection.SERVERS else MainSection.LIVE_TV,
            autoConnectingOnStartup = startupServerId != null
        )

        if (startupServerId != null) {
            // Right after the TV turns on the network is often not ready yet
            connectServer(startupServerId, autoOpenLastChannel = true, retries = 3)
        }

        viewModelScope.launch {
            var tick = 0
            while (true) {
                delay(1000)
                player.pollProgress()
                tick++
                if (tick % 5 == 0) {
                    saveActiveVodProgressIfNeeded()
                    recordings.check()
                }
                if (tick % 10 == 0) checkReminders()
                if (appVisible) {
                    val minute = System.currentTimeMillis() / 60_000L
                    if (minute != _ui.value.clockMinute) _ui.value = _ui.value.copy(clockMinute = minute)
                    if (tick % 60 == 0 && _ui.value.appSettings.autoSyncEpg && epgEngine.isSyncDue()) syncEpg(false)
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
            delay(1500)
            if (settings.autoSyncEpg) syncEpg(false)
        }
        viewModelScope.launch {
            delay(4000)
            checkForUpdates(silent = true)
        }
    }

    fun dismissSplash() {
        if (!_ui.value.showSplash) return
        _ui.value = _ui.value.copy(showSplash = false)
        val pending = pendingStartupChannel
        pendingStartupChannel = null
        if (pending != null) {
            playChannel(pending.first, goFullscreen = pending.second)
        }
    }

    /** The Back button, when no dialog is open. */
    fun onBack() {
        val st = _ui.value
        when {
            st.showSplash -> dismissSplash()
            st.isFullscreen -> setFullscreen(false)
            st.section != MainSection.HOME -> setSection(MainSection.HOME)
            else -> requestExitDialog()
        }
    }

    // ==================== CONFIRMATION BEFORE DELETING ====================

    private fun askToDelete(question: String, name: String, delete: () -> Unit) {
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

    fun openThemesDialog() {
        _ui.value = _ui.value.copy(showThemesDialog = true)
    }

    fun closeThemesDialog() {
        _ui.value = _ui.value.copy(showThemesDialog = false)
    }

    fun setTheme(themeId: String) {
        applyAppThemePreset(themeId)
        val cur = storage.loadSettings()
        storage.saveSettings(cur.copy(themeId = themeId))
        _ui.value = _ui.value.copy(themeId = themeId)
    }

    fun setSection(sec: MainSection) {
        if (askPin(isSectionLocked(sec)) { applySectionSwitch(sec) }) return
        applySectionSwitch(sec)
    }

    private fun applySectionSwitch(sec: MainSection) {
        if (sec != MainSection.LIVE_TV && !_ui.value.isFullscreen && _ui.value.previewingChannelKey != null) stopPlayback()
        if (sec != MainSection.RADIO && _ui.value.playingRadioStation != null) stopPlayback()
        _ui.value = _ui.value.copy(section = sec)
        when (sec) {
            MainSection.ARCHIVE -> prewarmArchiveCatchupCache()
            MainSection.LIVE_SPORTS -> refreshSportsGuide()
            MainSection.VOD -> if (_ui.value.vodItems.isEmpty()) loadVod(categoryId = _ui.value.vodCategoryId)
            MainSection.SERIES -> if (_ui.value.seriesItems.isEmpty()) loadSeries(categoryId = _ui.value.seriesCategoryId)
            MainSection.RECORDINGS -> recorder.refreshFiles()
            else -> {}
        }
    }

    fun setLanguage(lang: String) {
        val norm = if (lang.equals("he", true)) "he" else "en"
        val cur = storage.loadSettings()
        storage.saveSettings(cur.copy(language = norm, languageChosenByUser = true))
        _ui.value = _ui.value.copy(language = norm)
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

    // ==================== SERVERS ====================

    fun openAddServer() {
        _ui.value = _ui.value.copy(editingServer = null, showServerDialog = true)
    }

    fun openEditServer(profile: ServerProfile) {
        _ui.value = _ui.value.copy(editingServer = profile, showServerDialog = true)
    }

    fun closeServerDialog() {
        _ui.value = _ui.value.copy(showServerDialog = false, editingServer = null)
    }

    fun saveServer(
        existingId: String?,
        name: String,
        type: SourceType,
        url: String,
        username: String,
        passwordPlain: String,
        macPlain: String,
        customEpgUrl: String,
        customUserAgent: String = ""
    ) {
        try {
            var cleanUrl = url.trim().replace("\n", "").replace("\r", "")
            if (cleanUrl.isNotEmpty() && !cleanUrl.startsWith("http://", true) && !cleanUrl.startsWith("https://", true)) {
                cleanUrl = "http://$cleanUrl"
            }

            val current = _ui.value.servers.map { it.profile }.toMutableList()
            val prev = existingId?.let { id -> current.firstOrNull { it.id == id } }
            val profile = ServerProfile(
                id = prev?.id ?: ServerProfile().id,
                name = name.trim().ifEmpty { "My IPTV" },
                type = type,
                url = cleanUrl,
                username = username.trim(),
                protectedMac = if (macPlain.isNotBlank()) SecretStore.protect(macPlain.trim()) else (prev?.protectedMac ?: ""),
                protectedPassword = if (passwordPlain.isNotBlank()) SecretStore.protect(passwordPlain.trim()) else (prev?.protectedPassword ?: ""),
                customEpgUrl = customEpgUrl.trim(),
                epgOffsetMinutes = prev?.epgOffsetMinutes ?: 0,
                customUserAgent = customUserAgent.trim()
            )
            val idx = current.indexOfFirst { it.id == profile.id }
            if (idx >= 0) current[idx] = profile else current.add(profile)
            storage.saveServers(current)

            val updatedStates = _ui.value.servers.toMutableList()
            val sIdx = updatedStates.indexOfFirst { it.profile.id == profile.id }
            if (sIdx >= 0) updatedStates[sIdx] = updatedStates[sIdx].copy(profile = profile)
            else updatedStates.add(RuntimeServerState(profile = profile, statusText = "Offline"))

            _ui.value = _ui.value.copy(
                servers = updatedStates,
                activeServerId = profile.id,
                showServerDialog = false,
                editingServer = null
            )
            connectServer(profile.id, autoOpenLastChannel = true)
        } catch (t: Throwable) {
            _ui.value = _ui.value.copy(
                showServerDialog = false,
                statusBanner = "${tr("The server could not be saved")}: ${describe(t)}"
            )
        }
    }

    fun deleteServer(serverId: String) {
        providers.remove(serverId)
        epgEngine.removeServerGuide(serverId)
        if (_ui.value.nowPlaying?.serverId == serverId) stopPlayback()
        val remaining = _ui.value.servers.filterNot { it.profile.id == serverId }
        storage.saveServers(remaining.map { it.profile })
        val cur = storage.loadSettings()
        if (cur.lastServerId == serverId) {
            storage.saveSettings(cur.copy(lastServerId = ""))
        }
        _ui.value = _ui.value.copy(
            servers = remaining,
            activeServerId = if (_ui.value.activeServerId == serverId) remaining.firstOrNull()?.profile?.id else _ui.value.activeServerId
        )
    }

    fun disconnectServer(serverId: String) {
        providers.remove(serverId)
        epgEngine.removeServerGuide(serverId)
        if (_ui.value.nowPlaying?.serverId == serverId) stopPlayback()
        updateServerState(serverId) {
            it.copy(
                connected = false,
                busy = false,
                statusText = "Offline",
                liveCategories = emptyList(),
                liveChannels = emptyList(),
                radioCategories = emptyList(),
                radioChannels = emptyList(),
                vodCategories = emptyList(),
                seriesCategories = emptyList()
            )
        }

        val curSettings = storage.loadSettings()
        val anotherOnline = _ui.value.servers.firstOrNull { it.connected && it.profile.id != serverId }?.profile?.id ?: ""
        if (curSettings.lastServerId == serverId || anotherOnline.isEmpty()) {
            storage.saveSettings(curSettings.copy(lastServerId = anotherOnline))
        }

        _ui.value = _ui.value.copy(
            selectedChannel = if (_ui.value.selectedChannel?.serverId == serverId) null else _ui.value.selectedChannel,
            vodItems = if (_ui.value.activeServerId == serverId) emptyList() else _ui.value.vodItems,
            seriesItems = if (_ui.value.activeServerId == serverId) emptyList() else _ui.value.seriesItems,
            statusBanner = tr("Offline")
        )
    }

    fun connectAllServers() {
        var first = true
        _ui.value.servers.forEach { st ->
            if (!st.connected && !st.busy) {
                connectServer(st.profile.id, autoOpenLastChannel = first)
                first = false
            }
        }
    }

    private fun inferConnectProgress(msg: String): Float {
        val m = msg.lowercase(Locale.ROOT)
        return when {
            m.contains("handshake") || m.contains("authenticating") || m.contains("downloading") -> 0.22f
            m.contains("profile") -> 0.38f
            m.contains("genre") || m.contains("categor") -> 0.55f
            m.contains("channel") || m.contains("parsing") -> 0.78f
            else -> 0.30f
        }
    }

    fun connectServer(serverId: String, autoOpenLastChannel: Boolean = true, retries: Int = 0) {
        val st = _ui.value.servers.firstOrNull { it.profile.id == serverId } ?: return
        if (st.busy) return
        val p = st.profile
        val secret = when (p.type) {
            SourceType.STALKER -> p.protectedMac
            SourceType.XTREAM -> p.protectedPassword
            SourceType.M3U -> ""
        }
        if (SecretStore.isUnreadable(secret)) {
            val text = Loc.t("The saved password or MAC cannot be read on this device. Edit the server and type it again.", _ui.value.language)
            updateServerState(serverId) { it.copy(statusText = text) }
            _ui.value = _ui.value.copy(autoConnectingOnStartup = false, statusBanner = "${p.name}: $text")
            return
        }
        updateServerState(serverId) { it.copy(busy = true, connectProgress = 0.10f, statusText = "Connecting...") }
        _ui.value = _ui.value.copy(statusBanner = "${p.name}: ${tr("Connecting...")}")

        viewModelScope.launch {
            try {
                val recipe = synchronized(recipeSaveLock) { serverRecipes[p.id] }
                val provider = createProvider(p, recipe) { rec ->
                    synchronized(recipeSaveLock) {
                        serverRecipes[p.id] = rec
                        storage.saveServerRecipes(serverRecipes.toMap())
                    }
                }
                provider.connect { msg ->
                    val pct = inferConnectProgress(msg)
                    updateServerState(serverId) { it.copy(connectProgress = maxOf(it.connectProgress, pct), statusText = tr(msg)) }
                    _ui.value = _ui.value.copy(statusBanner = "${p.name}: ${tr(msg)}")
                }

                updateServerState(serverId) { it.copy(connectProgress = 0.86f, statusText = "Finalizing channel list...") }
                val liveCats = provider.getCategories("live")
                val liveChs = provider.getLiveChannels("*")

                followRenamedChannels(serverId, provider.renamedChannelIds)
                providers[serverId] = provider
                updateServerState(serverId) {
                    it.copy(
                        connected = true,
                        busy = false,
                        connectProgress = 1.0f,
                        statusText = "${tr("Online")} (${liveChs.size})",
                        expiryText = provider.expiryText,
                        liveCategories = liveCats,
                        liveChannels = liveChs
                    )
                }

                val curSettings = storage.loadSettings()
                storage.saveSettings(curSettings.copy(lastServerId = serverId))

                val savedCatId = curSettings.lastCategoryByServer[serverId]
                    ?.takeIf { cid -> cid == "*" || liveCats.any { it.id == cid } }
                    ?: "*"
                val savedChId = curSettings.lastChannelByServer[serverId]
                val lastCh = savedChId?.let { id -> liveChs.firstOrNull { it.id == id } }

                _ui.value = _ui.value.copy(
                    activeServerId = serverId,
                    selectedCategoryId = savedCatId,
                    selectedRadioCategoryId = "*",
                    liveSearchQuery = "",
                    liveSearchEpgHits = emptyMap(),
                    liveSearchingEpg = false,
                    selectedChannel = lastCh ?: liveChs.firstOrNull(),
                    vodCategoryId = "*",
                    vodSearchQuery = "",
                    vodItems = emptyList(),
                    vodSuggestions = emptyList(),
                    seriesCategoryId = "*",
                    seriesSearchQuery = "",
                    seriesItems = emptyList(),
                    seriesSuggestions = emptyList(),
                    autoConnectingOnStartup = false,
                    statusBanner = "${p.name}: ${tr("Channels")}: ${liveChs.size}"
                )

                if (autoOpenLastChannel && liveChs.isNotEmpty()) {
                    _ui.value = _ui.value.copy(section = MainSection.LIVE_TV)
                    val targetCh = lastCh ?: liveChs.first()
                    val wantFullscreen = lastCh != null
                    val recording = recorder.active.value
                    if (needsPin(targetCh)) {
                        // Nobody asked for it now, so the app does not open with a question
                        selectChannel(targetCh)
                    } else if (recording.isRecording && recording.channelKey.startsWith("$serverId|") && !player.isBeingRecorded) {
                        // A second connection could cut the recording, so watching starts only when the viewer asks for it
                        selectChannel(targetCh)
                        showBanner("Recording...", recording.channelName)
                    } else if (_ui.value.showSplash) {
                        pendingStartupChannel = targetCh to wantFullscreen
                    } else {
                        if (!wantFullscreen) selectChannel(targetCh)
                        playChannel(targetCh, goFullscreen = wantFullscreen)
                    }
                }

                // Load VOD categories, Series categories, Radio stations & Bulk Provider EPG asynchronously in background
                // so adding/connecting a server completes 3x-5x faster without ever feeling frozen!
                viewModelScope.launch {
                    val vodCats = runCatching { provider.getCategories("vod") }.getOrDefault(emptyList())
                    val seriesCats = runCatching { provider.getCategories("series") }.getOrDefault(emptyList())
                    if (providers[serverId] === provider) {
                        updateServerState(serverId) {
                            it.copy(
                                vodCategories = if (vodCats.isNotEmpty()) vodCats else it.vodCategories,
                                seriesCategories = if (seriesCats.isNotEmpty()) seriesCats else it.seriesCategories
                            )
                        }
                    }
                    val radioChs = runCatching { provider.getRadioChannels() }.getOrDefault(emptyList())
                    if (radioChs.isNotEmpty() && providers[serverId] === provider) {
                        val radioCats = radioChs
                            .map { it.categoryName.ifBlank { it.countryHint.ifBlank { "Radio" } } }
                            .distinct()
                            .sorted()
                            .map { CategoryInfo(id = it, name = it, mediaType = "radio") }
                        updateServerState(serverId) {
                            it.copy(radioCategories = radioCats, radioChannels = radioChs)
                        }
                    }
                }

                viewModelScope.launch {
                    // Load persisted 4-hour archive EPG index immediately from disk cache (<20ms)
                    val diskArc = withContext(Dispatchers.IO) { storage.loadArchiveEpgCache(serverId) }
                    if (diskArc.isNotEmpty() && providers[serverId] === provider) {
                        for ((uKey, progs) in diskArc) {
                            archiveCatchupCache[uKey] = progs
                            val chId = uKey.substringAfter('|', "")
                            if (chId.isNotEmpty() && progs.isNotEmpty() && !com.chosenplayer.tv.epg.ChannelNormalizer.isPlaceholderCatchupList(progs)) {
                                epgEngine.mergeProviderPrograms(serverId, chId, progs)
                            }
                        }
                    }

                    if (_ui.value.appSettings.autoSyncEpg && providers[serverId] === provider) {
                        launch {
                            // The picture first: a big guide takes the whole line
                            delay(3_000L)
                            if (providers[serverId] !== provider) return@launch
                            val typed = p.customEpgUrl.trim()
                            epgEngine.setServerGuide(serverId, if (typed.isNotEmpty()) listOf(typed) else provider.providerEpgUrls)
                            retriggerLiveEpgSearchIfActive()
                        }
                    }

                    val bulk = runCatching { provider.fetchBulkProviderEpg() }.getOrDefault(emptyMap())
                    if (bulk.isNotEmpty() && providers[serverId] === provider) {
                        epgEngine.setBulkProviderPrograms(serverId, bulk)
                        _ui.value = _ui.value.copy(epgRevision = _ui.value.epgRevision + 1)
                        retriggerLiveEpgSearchIfActive()
                    }

                    // Quietly pre-index archive EPG in the background so Archive search is instant
                    delay(15_000L)
                    if (providers[serverId] === provider) {
                        prewarmArchiveCatchupCache(targetServerId = serverId)
                    }
                }
            } catch (t: Throwable) {
                if (retries > 0 && t is IOException) {
                    delay(5_000L)
                    updateServerState(serverId) { it.copy(busy = false) }
                    connectServer(serverId, autoOpenLastChannel, retries - 1)
                    return@launch
                }
                updateServerState(serverId) {
                    it.copy(connected = false, busy = false, connectProgress = 0f, statusText = "${tr("Error")}: ${describe(t)}")
                }
                _ui.value = _ui.value.copy(
                    autoConnectingOnStartup = false,
                    statusBanner = "${p.name}: ${describe(t)}"
                )
            }
        }
    }

    /** Moves everything that was saved for the channels of a list to the ids they have now. */
    private fun followRenamedChannels(serverId: String, renamed: Map<String, String>) {
        if (renamed.isEmpty()) return
        val byKey = renamed.entries.associate { (old, new) -> "$serverId|$old" to "$serverId|$new" }
        fun moved(key: String) = byKey[key] ?: key
        fun <T> ifChanged(old: T, new: T, save: (T) -> Unit): T = new.also { if (new != old) save(new) }

        val st = _ui.value
        val saved = storage.loadSettings()
        val settings = ifChanged(
            saved,
            saved.copy(
                recentChannelKeys = saved.recentChannelKeys.map(::moved),
                lockedChannels = saved.lockedChannels.map(::moved).toSet(),
                lastChannelByServer = saved.lastChannelByServer.mapValues { (srv, id) -> if (srv == serverId) renamed[id] ?: id else id }
            )
        ) { storage.saveSettings(it) }
        epgEngine.renameOverrides(byKey)
        recordings.renameChannels(::moved)
        _ui.value = st.copy(
            appSettings = settings,
            recentChannelKeys = settings.recentChannelKeys,
            favorites = ifChanged(st.favorites, st.favorites.map(::moved).toSet()) { storage.saveFavorites(it) },
            hiddenChannels = ifChanged(st.hiddenChannels, st.hiddenChannels.map(::moved).toSet()) { storage.saveHiddenChannels(it) },
            customGroups = ifChanged(st.customGroups, st.customGroups.map { it.copy(channelKeys = it.channelKeys.map(::moved)) }) {
                storage.saveCustomGroups(it)
            },
            reminders = ifChanged(
                st.reminders,
                st.reminders.map { it.copy(channelKey = moved(it.channelKey), channelId = moved(it.channelKey).substringAfter('|')) }
            ) { storage.saveReminders(it) }
        )
    }

    private fun updateServerState(serverId: String, transform: (RuntimeServerState) -> RuntimeServerState) {
        val list = _ui.value.servers.map { if (it.profile.id == serverId) transform(it) else it }
        _ui.value = _ui.value.copy(servers = list)
    }

    // Always returns a serverId that is ACTUALLY connected and present in providers!
    private fun resolveConnectedServerId(): String? {
        val cur = _ui.value.activeServerId
        if (cur != null && providers.containsKey(cur) && _ui.value.servers.any { it.profile.id == cur && it.connected }) {
            return cur
        }
        return _ui.value.servers.firstOrNull { it.connected && providers.containsKey(it.profile.id) }?.profile?.id
    }

    // ==================== LIVE TV, INSTANT CATEGORY FOCUS, 2-CLICK PREVIEW/FULLSCREEN ====================

    fun selectActiveServer(serverId: String) {
        val savedCat = storage.loadSettings().lastCategoryByServer[serverId] ?: "*"
        liveEpgSearchJob?.cancel()
        archiveEpgSearchJob?.cancel()
        archivePrewarmJob?.cancel()
        _ui.value = _ui.value.copy(
            activeServerId = serverId,
            selectedCategoryId = savedCat,
            selectedRadioCategoryId = "*",
            archiveCategoryId = "*",
            archiveSearchQuery = "",
            archiveSearchEpgHits = emptyMap(),
            archiveSearchingEpg = false,
            archiveScanStatus = "",
            liveSearchQuery = "",
            liveSearchEpgHits = emptyMap(),
            liveSearchingEpg = false,
            categorySwitchNonce = _ui.value.categorySwitchNonce + 1,
            vodCategoryId = "*",
            vodSearchQuery = "",
            vodItems = emptyList(),
            vodSuggestions = emptyList(),
            seriesCategoryId = "*",
            seriesSearchQuery = "",
            seriesItems = emptyList(),
            seriesSuggestions = emptyList()
        )
        when (_ui.value.section) {
            MainSection.VOD -> loadVod("*", "")
            MainSection.SERIES -> loadSeries("*", "")
            else -> {}
        }
    }

    // Fix #2: Moving focus onto any category immediately switches displayed channels without pressing OK!
    fun onCategoryFocused(catId: String) {
        if (_ui.value.selectedCategoryId == catId && _ui.value.liveSearchQuery.isBlank()) return
        selectCategory(catId)
    }

    fun selectCategory(catId: String) {
        liveEpgSearchJob?.cancel()
        liveCategoryLoadJob?.cancel()
        _ui.value = _ui.value.copy(
            selectedCategoryId = catId,
            liveSearchQuery = "",
            liveSearchEpgHits = emptyMap(),
            liveSearchingEpg = false,
            liveCategoryLoading = false,
            categorySwitchNonce = _ui.value.categorySwitchNonce + 1
        )
        val srvId = resolveConnectedServerId() ?: return
        val cur = storage.loadSettings()
        val cats = cur.lastCategoryByServer.toMutableMap()
        cats[srvId] = catId
        storage.saveSettings(cur.copy(lastCategoryByServer = cats))

        // On-demand fallback: if selected category currently has 0 channels in memory, fetch directly from server!
        if (catId != "*" && !catId.startsWith("custom:")) {
            val srvState = _ui.value.servers.firstOrNull { it.profile.id == srvId && it.connected }
            val hasAny = srvState?.liveChannels?.any { it.categoryId == catId || catId in it.categoryIds } == true
            val prov = providers[srvId]
            if (!hasAny && prov != null) {
                _ui.value = _ui.value.copy(liveCategoryLoading = true)
                liveCategoryLoadJob = viewModelScope.launch {
                    delay(180)
                    val fetched = runCatching { prov.getLiveChannels(catId) }.getOrDefault(emptyList())
                    if (_ui.value.activeServerId != srvId || _ui.value.selectedCategoryId != catId) return@launch
                    if (fetched.isNotEmpty()) {
                        updateServerState(srvId) { st ->
                            val byId = LinkedHashMap<String, ChannelItem>()
                            for (c in st.liveChannels) byId[c.id] = c
                            for (c in fetched) {
                                val prev = byId[c.id]
                                if (prev == null) {
                                    byId[c.id] = c
                                } else {
                                    val mergedCats = (prev.categoryIds + prev.categoryId + c.categoryIds + catId)
                                        .filter { it.isNotBlank() }.distinct()
                                    byId[c.id] = prev.copy(categoryIds = mergedCats)
                                }
                            }
                            st.copy(liveChannels = byId.values.toList())
                        }
                    }
                    _ui.value = _ui.value.copy(liveCategoryLoading = false)
                }
            }
        }
    }

    fun retriggerLiveEpgSearchIfActive() {
        val q = _ui.value.liveSearchQuery.trim()
        if (q.length >= 2) {
            runLiveEpgSearch(q, immediate = true)
        }
        val aq = _ui.value.archiveSearchQuery.trim()
        if (aq.length >= 2) {
            runArchiveEpgSearch(aq, immediate = true)
        }
    }

    fun setLiveSearch(q: String) {
        val trimmed = q.trim()
        liveEpgSearchJob?.cancel()

        val nextSection = _ui.value.section

        if (trimmed.length < 2) {
            _ui.value = _ui.value.copy(
                section = nextSection,
                liveSearchQuery = q,
                liveSearchEpgHits = emptyMap(),
                liveSearchingEpg = false
            )
            return
        }

        _ui.value = _ui.value.copy(
            section = nextSection,
            liveSearchQuery = q
        )
        runLiveEpgSearch(trimmed, immediate = false)
    }

    private fun runLiveEpgSearch(trimmed: String, immediate: Boolean) {
        val srv = _ui.value.servers.firstOrNull { it.profile.id == _ui.value.activeServerId && it.connected }
            ?: _ui.value.servers.firstOrNull { it.connected }
        if (srv == null) {
            _ui.value = _ui.value.copy(liveSearchEpgHits = emptyMap(), liveSearchingEpg = false)
            return
        }

        if (epgEngine.loadedSourceCount == 0) {
            syncEpg(force = false)
        }

        val tokens = trimmed.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) {
            _ui.value = _ui.value.copy(liveSearchEpgHits = emptyMap(), liveSearchingEpg = false)
            return
        }

        liveEpgSearchJob?.cancel()
        _ui.value = _ui.value.copy(liveSearchingEpg = true)
        liveEpgSearchJob = viewModelScope.launch {
            try {
                if (!immediate) delay(180)
                val epgHits = withContext(Dispatchers.Default) {
                    epgEngine.findMatchingProgramsForChannels(
                        serverId = srv.profile.id,
                        serverOffsetMinutes = srv.profile.epgOffsetMinutes,
                        channels = srv.liveChannels,
                        tokens = tokens
                    )
                }
                if (_ui.value.liveSearchQuery.trim() == trimmed) {
                    _ui.value = _ui.value.copy(
                        liveSearchEpgHits = epgHits,
                        liveSearchingEpg = false
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                if (_ui.value.liveSearchQuery.trim() == trimmed) {
                    _ui.value = _ui.value.copy(liveSearchingEpg = false)
                }
            } finally {
                if (_ui.value.liveSearchQuery.trim() == trimmed && _ui.value.liveSearchingEpg) {
                    _ui.value = _ui.value.copy(liveSearchingEpg = false)
                }
            }
        }
    }

    fun getDisplayedLiveChannels(): List<ChannelItem> {
        val state = _ui.value
        val activeSrv = state.servers.firstOrNull { it.profile.id == state.activeServerId && it.connected }
            ?: state.servers.firstOrNull { it.connected }
            ?: return emptyList()

        val q = state.liveSearchQuery.trim()
        val tokens = if (q.isNotEmpty()) q.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() } else emptyList()

        val hiddenChs = state.hiddenChannels
        val hiddenCats = state.hiddenCategories
        val baseList = when {
            state.selectedCategoryId.startsWith("custom:") -> {
                val gId = state.selectedCategoryId.removePrefix("custom:")
                val grp = state.customGroups.firstOrNull { it.id == gId }
                val keySet = grp?.channelKeys?.toSet() ?: emptySet()
                state.servers.filter { it.connected }.flatMap { it.liveChannels }.filter { it.uniqueKey in keySet }
            }
            tokens.isNotEmpty() -> {
                activeSrv.liveChannels.filter { it.uniqueKey !in hiddenChs }
            }
            state.selectedCategoryId == "*" -> {
                activeSrv.liveChannels.filter { ch ->
                    ch.uniqueKey !in hiddenChs && "${ch.serverId}|${ch.categoryId}" !in hiddenCats
                }
            }
            else -> {
                activeSrv.liveChannels.filter { ch ->
                    (ch.categoryId == state.selectedCategoryId || state.selectedCategoryId in ch.categoryIds) && ch.uniqueKey !in hiddenChs
                }
            }
        }

        val filtered = if (tokens.isEmpty()) {
            baseList
        } else {
            val epgHits = state.liveSearchEpgHits
            val now = System.currentTimeMillis()
            val matched = ArrayList<Pair<Int, ChannelItem>>()
            for (ch in baseList) {
                val hay = "${ch.name} ${ch.categoryName}".lowercase(Locale.ROOT)
                val nameMatch = tokens.all { hay.contains(it) }
                val epgProg = epgHits[ch.uniqueKey]
                if (!nameMatch && epgProg == null) continue

                val rank = when {
                    epgProg != null && epgProg.isLiveAt(now) -> 0
                    nameMatch -> 1
                    epgProg != null && epgProg.startUtcMs > now -> 2
                    else -> 3
                }
                matched.add(rank to ch)
            }
            matched.sortWith(compareBy<Pair<Int, ChannelItem>> { it.first }.thenBy { it.second.name.lowercase(Locale.ROOT) })
            matched.take(500).map { it.second }
        }
        activeLiveList = filtered
        return filtered
    }

    fun getFavoriteChannels(): List<ChannelItem> {
        val favs = _ui.value.favorites
        if (favs.isEmpty()) return emptyList()
        return _ui.value.servers
            .filter { it.connected }
            .flatMap { it.liveChannels + it.radioChannels }
            .distinctBy { it.uniqueKey }
            .filter { it.uniqueKey in favs }
    }

    fun toggleFavorite(channel: ChannelItem) {
        val next = _ui.value.favorites.toMutableSet()
        if (!next.add(channel.uniqueKey)) next.remove(channel.uniqueKey)
        storage.saveFavorites(next)
        _ui.value = _ui.value.copy(favorites = next)
    }

    fun onChannelFocused(channel: ChannelItem) {
        if (_ui.value.selectedChannel?.uniqueKey == channel.uniqueKey) return
        _ui.value = _ui.value.copy(selectedChannel = channel)
        val srv = _ui.value.servers.firstOrNull { it.profile.id == channel.serverId }
        val offset = srv?.profile?.epgOffsetMinutes ?: 0
        val res = epgEngine.resolve(offset, channel)
        val now = System.currentTimeMillis()
        if (res.programs.none { it.isLiveAt(now) }) {
            val prov = providers[channel.serverId] ?: return
            focusEpgJob?.cancel()
            focusEpgJob = viewModelScope.launch {
                delay(280)
                val shortProgs = runCatching { prov.fetchChannelShortEpg(channel) }.getOrDefault(emptyList())
                if (shortProgs.isNotEmpty()) {
                    epgEngine.setProviderPrograms(channel.serverId, channel.id, shortProgs)
                    _ui.value = _ui.value.copy(epgRevision = _ui.value.epgRevision + 1)
                }
            }
        }
    }

    fun selectChannel(channel: ChannelItem) {
        onChannelFocused(channel)
    }

    fun onChannelClickedInLiveList(channel: ChannelItem, isCompactPhone: Boolean) {
        if (isCompactPhone) {
            playChannel(channel, goFullscreen = true)
            return
        }
        if (_ui.value.previewingChannelKey == channel.uniqueKey) {
            setFullscreen(true)
        } else {
            playChannel(channel, goFullscreen = false)
        }
    }

    fun playChannel(channel: ChannelItem, goFullscreen: Boolean = true) {
        if (channel.serverId !in providers) return
        if (askPin(needsPin(channel)) { playChannel(channel, goFullscreen) }) return
        val prevKey = lastLiveKey?.takeIf { it != channel.uniqueKey } ?: _ui.value.previousChannelKey
        lastLiveKey = channel.uniqueKey
        val nextRecent = (listOf(channel.uniqueKey) + _ui.value.recentChannelKeys.filterNot { it == channel.uniqueKey }).take(25)

        _ui.value = _ui.value.copy(
            selectedChannel = channel,
            previewingChannelKey = channel.uniqueKey,
            previousChannelKey = prevKey,
            recentChannelKeys = nextRecent,
            playingRadioStation = null,
            isFullscreen = goFullscreen,
            zapNonce = if (goFullscreen) _ui.value.zapNonce + 1 else _ui.value.zapNonce
        )

        val curSettings = storage.loadSettings()
        val chMap = curSettings.lastChannelByServer.toMutableMap().apply { put(channel.serverId, channel.id) }
        val catMap = curSettings.lastCategoryByServer.toMutableMap().apply {
            if (channel.categoryId.isNotBlank()) put(channel.serverId, channel.categoryId)
        }
        val updatedSettings = curSettings.copy(
            lastServerId = channel.serverId,
            lastChannelByServer = chMap,
            lastCategoryByServer = catMap,
            recentChannelKeys = nextRecent
        )
        storage.saveSettings(updatedSettings)
        _ui.value = _ui.value.copy(appSettings = updatedSettings)

        val srv = _ui.value.servers.firstOrNull { it.profile.id == channel.serverId }
        val res = epgEngine.resolve(srv?.profile?.epgOffsetMinutes ?: 0, channel)
        val nowProg = res.programs.firstOrNull {
            it.isLiveAt(System.currentTimeMillis())
        }

        startPlaying(NowPlaying.Live(channel, subtitle = nowProg?.title ?: channel.categoryName))
    }

    fun zapChannel(delta: Int) {
        val state = _ui.value
        val cur = state.playingChannel ?: state.selectedChannel ?: return
        var list = activeLiveList.ifEmpty { getDisplayedLiveChannels() }
        if (list.none { it.uniqueKey == cur.uniqueKey }) {
            // Another category was opened in the side list: move inside the category of the channel that plays
            list = state.servers.firstOrNull { it.profile.id == cur.serverId }?.liveChannels.orEmpty()
                .filter { it.categoryId == cur.categoryId && (it.uniqueKey == cur.uniqueKey || it.uniqueKey !in state.hiddenChannels) }
        }
        list = list.filter { it.uniqueKey == cur.uniqueKey || !needsPin(it) }
        val idx = list.indexOfFirst { it.uniqueKey == cur.uniqueKey }
        if (idx < 0) return
        playChannel(list[(idx + delta + list.size) % list.size], goFullscreen = state.isFullscreen)
    }

    // ==================== OPENING, RECONNECTING AND CLOSING THE STREAM ====================

    /** Every playback starts here, so that recovery always opens the item that was really playing. */
    private fun startPlaying(target: NowPlaying, startPositionMs: Long = 0L) {
        player.pollProgress(force = true)
        saveActiveVodProgressIfNeeded()
        // Stalker portals need a moment to release the previous stream
        val switchDelayMs = if (_ui.value.nowPlaying != null && !target.isLive &&
            providers[target.serverId]?.type == SourceType.STALKER
        ) 300L else 0L
        reconnect.reset()
        freshLinkTried = false
        reconnectsBesideRecording = 0
        resumeOnReturn = false
        val liveKey = (target as? NowPlaying.Live)?.channel?.uniqueKey ?: ""
        player.prepareLoading(target.title, target.subtitle, target.isLive, liveKey, startPositionMs)
        _ui.value = _ui.value.copy(nowPlaying = target)
        openStream(target, switchDelayMs)
    }

    private fun stopPlayback() {
        playbackJob?.cancel()
        player.stop()
        reopenOnReturn = false
        resumeOnReturn = false
        _ui.value = _ui.value.copy(nowPlaying = null, previewingChannelKey = null, playingRadioStation = null)
    }

    private fun openStream(target: NowPlaying, delayMs: Long) {
        playbackJob?.cancel()
        reopenOnReturn = !appVisible
        if (!appVisible) return
        // Dispatchers.Main: must not run before playbackJob is assigned
        playbackJob = viewModelScope.launch(Dispatchers.Main) {
            try {
                delay(delayMs)
                playLink(target, resolveStream(target))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if ((player.hasPlayed || e is IOException) && scheduleReconnect(player.hasPlayed)) {
                    player.showWaiting()
                } else {
                    val text = "${tr(target.errorLabel)}: ${describe(e)}"
                    player.showError(if (player.hasPlayed) ChosenExoPlayer.CONNECTION_LOST else text)
                    _ui.value = _ui.value.copy(statusBanner = text)
                }
            }
        }
    }

    private suspend fun resolveStream(target: NowPlaying): Pair<String, Map<String, String>> {
        if (target is NowPlaying.Recording) return Uri.fromFile(File(target.item.filePath)).toString() to emptyMap()
        val prov = providers[target.serverId] ?: throw IllegalStateException("Server is offline")
        return when (target) {
            is NowPlaying.Live -> prov.resolveLiveUrl(target.channel)
            is NowPlaying.Radio -> prov.resolveRadioUrl(target.station)
            is NowPlaying.Movie -> prov.resolveVodUrl(target.item)
            is NowPlaying.Episode -> prov.resolveEpisodeUrl(target.episode)
            is NowPlaying.Catchup -> prov.resolveCatchupUrl(target.channel, target.program.original())
                ?: throw IllegalStateException("Catchup URL not supported by this server")
            is NowPlaying.Recording -> error("handled above")
        }
    }

    private fun playLink(target: NowPlaying, link: Pair<String, Map<String, String>>) {
        val profile = _ui.value.servers.firstOrNull { it.profile.id == target.serverId }?.profile
        player.playStream(
            url = link.first,
            headers = link.second,
            startPositionMs = player.resumePositionMs(),
            customUserAgent = if (target is NowPlaying.Radio || target is NowPlaying.Catchup) "" else profile?.customUserAgent ?: "",
            liveChannelKey = (target as? NowPlaying.Live)?.channel?.uniqueKey ?: ""
        )
    }

    /** Opens the current item again after a pause. Returns false when it is time to tell the viewer. */
    private fun scheduleReconnect(hadPlayed: Boolean): Boolean {
        val target = _ui.value.nowPlaying ?: return false
        if (target is NowPlaying.Recording) return false
        if (!appVisible) {
            reopenOnReturn = true
            return true
        }
        // On a server that allows one connection, insisting would keep cutting a recording that runs beside the player
        val rec = recorder.active.value
        val besideRecording = rec.isRecording && !player.isBeingRecorded && rec.channelKey.startsWith("${target.serverId}|")
        if (besideRecording && ++reconnectsBesideRecording > 2) return false
        val waitMs = reconnect.nextDelayMs(SystemClock.elapsedRealtime(), hadPlayed) ?: return false
        freshLinkTried = false
        openStream(target, waitMs)
        return true
    }

    /** The server refused the address (expired token, HTTP 405...): ask for another one, once per attempt. */
    private fun openFreshLink(httpCode: Int?): Boolean {
        val target = _ui.value.nowPlaying ?: return false
        val prov = providers[target.serverId] ?: return false
        if (!appVisible || freshLinkTried || target is NowPlaying.Radio || target is NowPlaying.Catchup) return false
        freshLinkTried = true
        val failedUrl = player.currentUrl
        _ui.value = _ui.value.copy(statusBanner = "${target.title}: ${tr("Asking the server for a new link...")}")
        playbackJob?.cancel()
        playbackJob = viewModelScope.launch(Dispatchers.Main) {
            val link = try {
                when {
                    prov is StalkerProvider && target is NowPlaying.Live -> prov.resolveLiveFallbackAfter405(target.channel, failedUrl)
                    prov is StalkerProvider && target is NowPlaying.Movie -> prov.resolveVodForceFresh(target.item, failedUrl)
                    prov is StalkerProvider && target is NowPlaying.Episode -> prov.resolveEpisodeForceFresh(target.episode, failedUrl)
                    else -> resolveStream(target)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
            when {
                link != null && link.first.isNotBlank() -> playLink(target, link)
                player.hasPlayed && scheduleReconnect(true) -> player.showWaiting()
                player.hasPlayed -> player.showError(ChosenExoPlayer.CONNECTION_LOST)
                else -> player.showError("HTTP $httpCode: fresh stream link unavailable")
            }
        }
        return true
    }

    /** OK on the error message. */
    fun retryPlayback() {
        val target = _ui.value.nowPlaying ?: return
        startPlaying(target, player.resumePositionMs())
    }

    fun onAppHidden() {
        appVisible = false
        player.pollProgress(force = true)
        saveActiveVodProgressIfNeeded()
        lockNow()
        val target = _ui.value.nowPlaying ?: return
        if (player.state.value.errorMessage != null) return
        val opening = playbackJob?.isActive == true || !player.hasPicture
        if (target.isLive || opening) {
            // A broadcast cannot wait: it is opened again at the present moment
            resumeOnReturn = target.isLive || player.exoPlayer.playWhenReady
            playbackJob?.cancel()
            player.closeConnection()
            reopenOnReturn = true
        } else {
            resumeOnReturn = player.exoPlayer.playWhenReady
            player.exoPlayer.pause()
        }
    }

    fun onAppVisible() {
        if (appVisible) return
        appVisible = true
        val target = _ui.value.nowPlaying ?: return
        if (needsPin(target)) {
            // Somebody else may be holding the remote now
            val position = player.resumePositionMs()
            val fullscreen = _ui.value.isFullscreen
            stopPlayback()
            _ui.value = _ui.value.copy(isFullscreen = false)
            askPin(true) {
                if (target is NowPlaying.Live) {
                    playChannel(target.channel, fullscreen)
                } else {
                    startPlaying(target, position)
                    _ui.value = _ui.value.copy(isFullscreen = true)
                }
            }
            return
        }
        if (resumeOnReturn) player.exoPlayer.play()
        resumeOnReturn = false
        if (reopenOnReturn) {
            reconnect.reset()
            freshLinkTried = false
            player.showWaiting(reconnecting = false)
            openStream(target, 0L)
        }
    }

    // ==================== RADIO WORKSPACE (FIX #4) ====================

    fun selectRadioCategory(catId: String) {
        if (_ui.value.selectedRadioCategoryId == catId && _ui.value.radioSearchQuery.isBlank()) return
        _ui.value = _ui.value.copy(selectedRadioCategoryId = catId, radioSearchQuery = "")
    }

    fun setRadioSearch(q: String) {
        _ui.value = _ui.value.copy(radioSearchQuery = q)
    }

    fun getDisplayedRadioStations(): List<ChannelItem> {
        val state = _ui.value
        val activeSrv = state.servers.firstOrNull { it.profile.id == state.activeServerId && it.connected }
            ?: state.servers.firstOrNull { it.connected }
            ?: return emptyList()

        val q = state.radioSearchQuery.trim()
        val tokens = if (q.isNotEmpty()) q.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() } else emptyList()
        val base = if (tokens.isNotEmpty() || state.selectedRadioCategoryId == "*") {
            activeSrv.radioChannels
        } else {
            activeSrv.radioChannels.filter { it.categoryId == state.selectedRadioCategoryId }
        }
        return if (tokens.isEmpty()) base else base.filter { ch ->
            val hay = "${ch.name} ${ch.categoryName}".lowercase(Locale.ROOT)
            tokens.all { hay.contains(it) }
        }
    }

    fun playRadioStation(station: ChannelItem) {
        if (station.serverId !in providers) return
        startPlaying(NowPlaying.Radio(station))
        _ui.value = _ui.value.copy(
            playingRadioStation = station,
            previewingChannelKey = null,
            statusBanner = "📻 ${station.name}"
        )
    }

    fun stopRadio() {
        stopPlayback()
        _ui.value = _ui.value.copy(statusBanner = tr("Radio stopped"))
    }

    // ==================== CHANNEL CONTEXT MENU (LONG-PRESS OK) ====================

    fun openChannelContextMenu(channel: ChannelItem) {
        _ui.value = _ui.value.copy(selectedChannel = channel, contextMenuChannel = channel)
    }

    fun closeChannelContextMenu() {
        _ui.value = _ui.value.copy(contextMenuChannel = null)
    }

    // ==================== CATCHUP ARCHIVE ====================

    private fun findBestOverlappingProviderSlot(provSlots: List<EpgProgram>, target: EpgProgram): EpgProgram? {
        if (provSlots.isEmpty()) return null
        val playable = provSlots.filter { it.providerProgramId.isNotBlank() || it.providerCmd.isNotBlank() }
        if (playable.isEmpty()) return null
        var best: EpgProgram? = null
        var bestOverlap = -1L
        for (slot in playable) {
            val ovStart = maxOf(slot.startUtcMs, target.startUtcMs)
            val ovEnd = minOf(slot.endUtcMs, target.endUtcMs)
            val overlap = ovEnd - ovStart
            if (overlap > bestOverlap) {
                bestOverlap = overlap
                best = slot
            }
        }
        if (best != null && bestOverlap > 0L) return best
        var minDist = 5_400_000L // 90 min
        for (slot in playable) {
            val d = kotlin.math.abs(slot.startUtcMs - target.startUtcMs)
            if (d < minDist) {
                minDist = d
                best = slot
            }
        }
        return best
    }

    fun openCatchupForChannel(channel: ChannelItem) {
        if (askPin(needsPin(channel)) { openCatchupForChannel(channel) }) return
        val srv = _ui.value.servers.firstOrNull { it.profile.id == channel.serverId }
        val offset = srv?.profile?.epgOffsetMinutes ?: 0
        val res = epgEngine.resolve(offset, channel)
        val now = System.currentTimeMillis()
        val serverShiftMs = offset * 60_000L
        val archiveHorizonMs = (channel.archiveHours.takeIf { it > 0 } ?: 72) * 3_600_000L
        val xmltvPast = res.programs
            .filter {
                !com.chosenplayer.tv.epg.ChannelNormalizer.isPlaceholderProgramTitle(it.title) &&
                    it.startUtcMs <= now &&
                    it.endUtcMs >= now - archiveHorizonMs
            }
            .sortedByDescending { it.startUtcMs }

        _ui.value = _ui.value.copy(
            contextMenuChannel = null,
            showCatchupDialog = true,
            catchupLoading = true,
            catchupChannel = channel,
            catchupPrograms = xmltvPast
        )

        val cachedPast = archiveCatchupCache[channel.uniqueKey]
        if (!cachedPast.isNullOrEmpty() && !com.chosenplayer.tv.epg.ChannelNormalizer.isPlaceholderCatchupList(cachedPast)) {
            _ui.value = _ui.value.copy(catchupPrograms = cachedPast.map { it.shifted(serverShiftMs) })
        }

        val prov = providers[channel.serverId]
        if (prov != null) {
            viewModelScope.launch {
                val provPast = runCatching { prov.fetchCatchupPrograms(channel) }.getOrDefault(emptyList())
                val provIsPlaceholder = provPast.isEmpty() ||
                    com.chosenplayer.tv.epg.ChannelNormalizer.isPlaceholderCatchupList(provPast)
                if (!provIsPlaceholder && provPast.isNotEmpty()) {
                    archiveCatchupCache[channel.uniqueKey] = provPast
                    epgEngine.mergeProviderPrograms(channel.serverId, channel.id, provPast)
                }
                val merged = when {
                    provIsPlaceholder && xmltvPast.isNotEmpty() -> {
                        // Replace TimeShift placeholders with real XMLTV programs while attaching the overlapping Stalker slot's providerProgramId/providerCmd!
                        xmltvPast.map { xp ->
                            val slot = findBestOverlappingProviderSlot(provPast, xp.original())
                            if (slot != null) {
                                xp.copy(
                                    providerProgramId = slot.providerProgramId.ifBlank { xp.providerProgramId },
                                    providerCmd = slot.providerCmd.ifBlank { xp.providerCmd }
                                )
                            } else xp
                        }
                    }
                    provPast.isNotEmpty() -> provPast.map { it.shifted(serverShiftMs) }
                    else -> xmltvPast
                }
                _ui.value = _ui.value.copy(catchupLoading = false, catchupPrograms = merged)
            }
        } else {
            _ui.value = _ui.value.copy(catchupLoading = false)
        }
    }

    fun closeCatchupDialog() {
        _ui.value = _ui.value.copy(showCatchupDialog = false, catchupLoading = false)
    }

    fun playCatchupProgram(channel: ChannelItem, program: EpgProgram) {
        if (channel.serverId !in providers) return
        if (askPin(needsPin(channel)) { playCatchupProgram(channel, program) }) return
        startPlaying(NowPlaying.Catchup(channel, program))
        _ui.value = _ui.value.copy(
            showCatchupDialog = false,
            previewingChannelKey = null,
            isFullscreen = true
        )
    }

    // ==================== LIVE STREAM RECORDING ====================

    fun toggleRecordChannel(channel: ChannelItem) {
        if (recorder.active.value.isRecording && recorder.active.value.channelKey == channel.uniqueKey) {
            stopRecording()
            return
        }
        startRecordingChannel(channel)
    }

    fun startRecordingChannel(channel: ChannelItem) {
        val prov = providers[channel.serverId] ?: return
        if (askPin(needsPin(channel)) { startRecordingChannel(channel) }) return
        val userAgent = _ui.value.servers.firstOrNull { it.profile.id == channel.serverId }?.profile?.customUserAgent ?: ""
        _ui.value = _ui.value.copy(contextMenuChannel = null)
        viewModelScope.launch {
            try {
                recordings.recordNow(channel, prov, userAgent)
                showBanner("Recording...", channel.name)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (e.message == StreamRecorder.NO_ROOM) showBanner(StreamRecorder.NO_ROOM, channel.name)
                else showBanner("Recording failed", e.message ?: channel.name)
            }
        }
    }

    fun stopRecording() {
        recordings.stop()
        _ui.value = _ui.value.copy(contextMenuChannel = null)
    }

    private fun tr(key: String): String = Loc.t(key, _ui.value.language)

    /** The usual network problems in words that say what to check. */
    private fun describe(e: Throwable): String = when (e) {
        is java.net.UnknownHostException -> tr("The server address was not found. Check the internet connection")
        is java.net.SocketTimeoutException, is java.net.ConnectException -> tr("The server does not answer")
        else -> e.message?.let { tr(it) } ?: e.javaClass.simpleName
    }

    /** [text] is a key of Loc, [detail] is shown as is. */
    private fun showBanner(text: String, detail: String = "") {
        val shown = Loc.t(text, _ui.value.language)
        _ui.value = _ui.value.copy(statusBanner = if (detail.isBlank()) shown else "$shown · $detail")
    }

    fun playRecording(item: RecordingFileItem) {
        val file = File(item.filePath)
        if (!file.exists()) {
            recorder.refreshFiles()
            return
        }
        startPlaying(NowPlaying.Recording(item))
        _ui.value = _ui.value.copy(previewingChannelKey = null, isFullscreen = true)
    }

    fun deleteRecording(item: RecordingFileItem) {
        recorder.deleteRecording(item.filePath)
    }

    // ==================== ARCHIVE (CATCHUP-ENABLED CHANNELS) ====================

    fun selectArchiveCategory(catId: String) {
        if (_ui.value.archiveCategoryId == catId) return
        _ui.value = _ui.value.copy(archiveCategoryId = catId)
    }

    private fun persistArchiveCacheForServer(serverId: String) {
        val prefix = "$serverId|"
        val snap = HashMap<String, List<EpgProgram>>()
        for ((k, v) in archiveCatchupCache) {
            if (k.startsWith(prefix)) snap[k] = v
        }
        if (snap.isNotEmpty()) {
            storage.saveArchiveEpgCache(serverId, snap)
        }
    }

    private fun isSportsSearchQuery(tokens: List<String>): Boolean {
        val sportsWords = setOf(
            "nba", "nfl", "nhl", "mlb", "ufc", "mma", "f1", "wwe", "atp", "wta", "pga", "fifa", "uefa",
            "sport", "sports", "football", "soccer", "basketball", "tennis", "boxing", "golf", "cricket",
            "rugby", "racing", "premier", "champions", "euroleague", "warriors", "lakers", "celtics", "knicks",
            "ספורט", "כדורגל", "כדורסל", "ליגה", "מכבי", "הפועל", "טניס", "אלופות"
        )
        return tokens.any { it in sportsWords }
    }

    fun prewarmArchiveCatchupCache(targetServerId: String? = null) {
        val srv = if (targetServerId != null) {
            _ui.value.servers.firstOrNull { it.profile.id == targetServerId && it.connected }
        } else {
            _ui.value.servers.firstOrNull { it.profile.id == _ui.value.activeServerId && it.connected }
                ?: _ui.value.servers.firstOrNull { it.connected }
        } ?: return
        val prov = providers[srv.profile.id] ?: return
        val hiddenChs = _ui.value.hiddenChannels
        val archiveChannels = srv.liveChannels.filter { it.hasArchive && it.uniqueKey !in hiddenChs }
        if (archiveChannels.isEmpty() || archiveChannels.size > 160) return

        // Prioritize sports & channels without XMLTV past EPG first during background prewarm
        val uncached = archiveChannels
            .filter { !archiveCatchupCache.containsKey(it.uniqueKey) }
            .sortedBy { ch ->
                val hasXml = epgEngine.hasRecentPastPrograms(srv.profile.epgOffsetMinutes, ch)
                when {
                    ch.isSports && !hasXml -> 0
                    !hasXml -> 1
                    ch.isSports -> 2
                    else -> 3
                }
            }
        if (uncached.isEmpty()) return

        archivePrewarmJob?.cancel()
        archivePrewarmJob = viewModelScope.launch(Dispatchers.IO) {
            // Nobody waits for this, and many requests at once make some servers block the user
            val gate = Semaphore(2)
            var updatedAny = false
            coroutineScope {
                uncached.map { ch ->
                    async {
                        if (_ui.value.archiveSearchingEpg || archiveCatchupCache.containsKey(ch.uniqueKey)) return@async
                        gate.withPermit {
                            if (_ui.value.archiveSearchingEpg || archiveCatchupCache.containsKey(ch.uniqueKey)) return@withPermit
                            val progs = withTimeoutOrNull(9_000L) {
                                runCatching { prov.fetchCatchupProgramsForIndex(ch) }.getOrNull()
                            }
                            delay(250)
                            if (progs == null) return@withPermit
                            archiveCatchupCache[ch.uniqueKey] = progs
                            updatedAny = true
                            if (progs.isNotEmpty() && !com.chosenplayer.tv.epg.ChannelNormalizer.isPlaceholderCatchupList(progs)) {
                                epgEngine.mergeProviderPrograms(ch.serverId, ch.id, progs)
                            }
                        }
                    }
                }.awaitAll()
            }
            if (updatedAny) {
                persistArchiveCacheForServer(srv.profile.id)
            }
        }
    }

    fun setArchiveSearch(q: String) {
        val trimmed = q.trim()
        archiveEpgSearchJob?.cancel()
        if (trimmed.length < 2) {
            _ui.value = _ui.value.copy(
                archiveSearchQuery = q,
                archiveSearchEpgHits = emptyMap(),
                archiveSearchingEpg = false,
                archiveScanStatus = ""
            )
            return
        }
        _ui.value = _ui.value.copy(archiveSearchQuery = q)
        runArchiveEpgSearch(trimmed, immediate = false)
    }

    private fun runArchiveEpgSearch(trimmed: String, immediate: Boolean) {
        val srv = _ui.value.servers.firstOrNull { it.profile.id == _ui.value.activeServerId && it.connected }
            ?: _ui.value.servers.firstOrNull { it.connected }
        if (srv == null) {
            _ui.value = _ui.value.copy(archiveSearchEpgHits = emptyMap(), archiveSearchingEpg = false, archiveScanStatus = "")
            return
        }
        val tokens = trimmed.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) {
            _ui.value = _ui.value.copy(archiveSearchEpgHits = emptyMap(), archiveSearchingEpg = false, archiveScanStatus = "")
            return
        }
        val hiddenChs = _ui.value.hiddenChannels
        val allArchive = srv.liveChannels.filter { it.hasArchive && it.uniqueKey !in hiddenChs }
        if (allArchive.isEmpty()) {
            _ui.value = _ui.value.copy(archiveSearchEpgHits = emptyMap(), archiveSearchingEpg = false, archiveScanStatus = "")
            return
        }

        val catId = _ui.value.archiveCategoryId
        val sportsQuery = isSportsSearchQuery(tokens)
        archivePrewarmJob?.cancel()
        archiveEpgSearchJob?.cancel()
        _ui.value = _ui.value.copy(archiveSearchingEpg = true, archiveScanStatus = "")
        archiveEpgSearchJob = viewModelScope.launch {
            try {
                if (!immediate) delay(200)
                // The archive answers of the server are kept with its own times
                val shiftMs = srv.profile.epgOffsetMinutes * 60_000L
                val checkNow = System.currentTimeMillis() - shiftMs

                // Phase 1 (<20ms): Instant search across RAM/Disk archive cache + XMLTV/Provider EPG!
                val mergedHits = ConcurrentHashMap<String, EpgProgram>()
                val (instantHits, toScan) = withContext(Dispatchers.Default) {
                    val xmlHits = epgEngine.findMatchingProgramsForChannels(
                        serverId = srv.profile.id,
                        serverOffsetMinutes = srv.profile.epgOffsetMinutes,
                        channels = allArchive,
                        tokens = tokens,
                        preferArchivePast = true
                    )
                    val out = LinkedHashMap<String, EpgProgram>(xmlHits)
                    for (ch in allArchive) {
                        val cached = archiveCatchupCache[ch.uniqueKey] ?: continue
                        val hit = com.chosenplayer.tv.epg.EpgEngine.pickBestArchiveProgram(cached, tokens, checkNow)
                        if (hit != null) out[ch.uniqueKey] = hit.shifted(shiftMs)
                    }

                    // Smart Priority Order for uncached channels:
                    // 0 = Sports channels first if sports query (hits SKY SPORTS+ HD in 2-3 seconds!)
                    // 1 = Active category channels
                    // 2 = Channels missing XMLTV past EPG (most likely to have server-only archive EPG)
                    // 3 = Remaining uncached archive channels
                    val uncachedOrdered = allArchive
                        .filter { !archiveCatchupCache.containsKey(it.uniqueKey) }
                        .sortedBy { ch ->
                            val inCat = catId != "*" && (ch.categoryId == catId || catId in ch.categoryIds)
                            val hasXml = epgEngine.hasRecentPastPrograms(srv.profile.epgOffsetMinutes, ch)
                            when {
                                sportsQuery && ch.isSports -> 0
                                inCat && !hasXml -> 1
                                inCat -> 2
                                !hasXml -> 3
                                else -> 4
                            }
                        }
                        .take(160)
                    out to uncachedOrdered
                }
                mergedHits.putAll(instantHits)
                if (_ui.value.archiveSearchQuery.trim() != trimmed) return@launch
                _ui.value = _ui.value.copy(archiveSearchEpgHits = LinkedHashMap(mergedHits))

                // Phase 2: ask the server about the channels that are still unknown, a few at a time
                val prov = providers[srv.profile.id]
                if (prov != null && toScan.isNotEmpty()) {
                    val lang = _ui.value.language
                    val scanLabel = Loc.t("Scanning archive EPG", lang)
                    val total = toScan.size
                    val doneCount = AtomicInteger(0)
                    val lastUiUpdateMs = java.util.concurrent.atomic.AtomicLong(0L)
                    val gate = Semaphore(5)

                    _ui.value = _ui.value.copy(archiveScanStatus = "$scanLabel (0/$total)...")
                    withContext(Dispatchers.IO) {
                        coroutineScope {
                            toScan.map { ch ->
                                async {
                                    gate.withPermit {
                                        if (_ui.value.archiveSearchQuery.trim() != trimmed) return@withPermit
                                        val progs = withTimeoutOrNull(9_000L) {
                                            runCatching { prov.fetchCatchupProgramsForIndex(ch) }.getOrNull()
                                        }.also { if (it != null) archiveCatchupCache[ch.uniqueKey] = it } ?: emptyList()
                                        if (progs.isNotEmpty() && !com.chosenplayer.tv.epg.ChannelNormalizer.isPlaceholderCatchupList(progs)) {
                                            epgEngine.mergeProviderPrograms(ch.serverId, ch.id, progs)
                                        }
                                        val hit = com.chosenplayer.tv.epg.EpgEngine.pickBestArchiveProgram(progs, tokens, checkNow)
                                        val foundHit = hit != null
                                        if (hit != null) {
                                            mergedHits[ch.uniqueKey] = hit.shifted(shiftMs)
                                        }
                                        val done = doneCount.incrementAndGet()
                                        val nowMs = System.currentTimeMillis()
                                        val shouldPushUi = foundHit || done == total || (nowMs - lastUiUpdateMs.get() >= 350L)
                                        if (shouldPushUi && _ui.value.archiveSearchQuery.trim() == trimmed) {
                                            lastUiUpdateMs.set(nowMs)
                                            _ui.value = _ui.value.copy(
                                                archiveSearchEpgHits = LinkedHashMap(mergedHits),
                                                archiveScanStatus = "$scanLabel ($done/$total)..."
                                            )
                                        }
                                    }
                                }
                            }.awaitAll()
                        }
                        // Persist full archive index to disk (4-hour TTL) so future searches are <20ms!
                        persistArchiveCacheForServer(srv.profile.id)
                    }
                }

                if (_ui.value.archiveSearchQuery.trim() == trimmed) {
                    _ui.value = _ui.value.copy(
                        archiveSearchEpgHits = LinkedHashMap(mergedHits),
                        archiveSearchingEpg = false,
                        archiveScanStatus = ""
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                if (_ui.value.archiveSearchQuery.trim() == trimmed) {
                    _ui.value = _ui.value.copy(archiveSearchingEpg = false, archiveScanStatus = "")
                }
            } finally {
                if (_ui.value.archiveSearchQuery.trim() == trimmed && _ui.value.archiveSearchingEpg) {
                    _ui.value = _ui.value.copy(archiveSearchingEpg = false, archiveScanStatus = "")
                }
            }
        }
    }

    fun getArchiveChannels(): List<ChannelItem> {
        val state = _ui.value
        val activeSrv = state.servers.firstOrNull { it.profile.id == state.activeServerId && it.connected }
            ?: state.servers.firstOrNull { it.connected }
            ?: return emptyList()
        val hiddenChs = state.hiddenChannels
        val q = state.archiveSearchQuery.trim()
        val tokens = if (q.isNotEmpty()) q.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() } else emptyList()

        val base = activeSrv.liveChannels.filter { ch ->
            if (!ch.hasArchive || ch.uniqueKey in hiddenChs) return@filter false
            if (tokens.isEmpty() && state.archiveCategoryId != "*") {
                if (ch.categoryId != state.archiveCategoryId && state.archiveCategoryId !in ch.categoryIds) return@filter false
            }
            true
        }

        if (tokens.isEmpty()) return base

        val epgHits = state.archiveSearchEpgHits
        val matched = ArrayList<Pair<Int, ChannelItem>>()
        for (ch in base) {
            val hay = "${ch.name} ${ch.categoryName}".lowercase(Locale.ROOT)
            val nameMatch = tokens.all { com.chosenplayer.tv.epg.EpgEngine.matchesToken(hay, it) }
            val epgProg = epgHits[ch.uniqueKey]
            if (!nameMatch && epgProg == null) continue

            val titleMatch = epgProg != null && com.chosenplayer.tv.epg.EpgEngine.matchesProgram(epgProg, tokens) == 2
            val rank = when {
                titleMatch -> 0
                nameMatch -> 1
                else -> 2
            }
            matched.add(rank to ch)
        }
        matched.sortWith(compareBy<Pair<Int, ChannelItem>> { it.first }.thenBy { it.second.name.lowercase(Locale.ROOT) })
        return matched.take(500).map { it.second }
    }

    // ==================== LIVE SPORTS GUIDE ====================

    fun setSportsQuery(q: String) {
        _ui.value = _ui.value.copy(sportsQuery = q)
    }

    fun setSportsOnlyWithEpg(v: Boolean) {
        _ui.value = _ui.value.copy(sportsOnlyWithEpg = v)
    }

    fun refreshSportsGuide() {
        _ui.value = _ui.value.copy(sportsLoading = true)
        viewModelScope.launch {
            val rows = withContext(Dispatchers.Default) {
                val now = System.currentTimeMillis()
                val out = ArrayList<SportsGuideRow>()
                for (srv in _ui.value.servers.filter { it.connected }) {
                    val off = srv.profile.epgOffsetMinutes
                    for (ch in srv.liveChannels) {
                        if (!ch.isSports) continue
                        val res = epgEngine.resolve(off, ch)
                        val cur = res.programs.firstOrNull { it.isLiveAt(now) }
                        val nxt = res.programs.firstOrNull { it.startUtcMs > now }
                        out.add(SportsGuideRow(srv.profile.id, srv.profile.name, ch, cur, nxt, res.sourceLabel))
                    }
                }
                out.sortWith(compareByDescending<SportsGuideRow> { it.current != null }.thenBy { it.channel.countryHint }.thenBy { it.channel.name })
                out
            }
            val anyWithEpg = rows.any { it.current != null }
            _ui.value = _ui.value.copy(
                sportsRows = rows,
                sportsLoading = false,
                sportsOnlyWithEpg = anyWithEpg
            )
        }
    }

    // ==================== VOD & SERIES + LIVE AUTOCOMPLETE SUGGESTIONS ====================

    private val loadedSeriesCache = HashMap<String, LinkedHashMap<String, SeriesItem>>()
    private val loadedVodCache = HashMap<String, LinkedHashMap<String, VodItem>>()

    private fun cacheSeriesList(serverId: String, items: List<SeriesItem>) {
        if (items.isEmpty()) return
        val map = loadedSeriesCache.getOrPut(serverId) { LinkedHashMap() }
        for (it in items) map[it.uniqueKey] = it
    }

    private fun cacheVodList(serverId: String, items: List<VodItem>) {
        if (items.isEmpty()) return
        val map = loadedVodCache.getOrPut(serverId) { LinkedHashMap() }
        for (it in items) map[it.uniqueKey] = it
    }

    private fun localSeriesMatches(serverId: String, query: String): List<SeriesItem> {
        val qLower = query.trim().lowercase(Locale.ROOT)
        val tokens = qLower.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        val pool = loadedSeriesCache[serverId]?.values ?: emptyList()
        return pool.filter { s ->
            val hay = "${s.name} ${s.originalName}".lowercase(Locale.ROOT)
            tokens.all { hay.contains(it) }
        }.sortedWith(
            compareBy<SeriesItem> {
                val n = it.name.lowercase(Locale.ROOT)
                when {
                    n == qLower -> 0
                    n.startsWith(qLower) -> 1
                    n.contains(qLower) -> 2
                    else -> 3
                }
            }.thenBy { it.name.lowercase(Locale.ROOT) }
        )
    }

    private fun localVodMatches(serverId: String, query: String): List<VodItem> {
        val qLower = query.trim().lowercase(Locale.ROOT)
        val tokens = qLower.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        val pool = loadedVodCache[serverId]?.values ?: emptyList()
        return pool.filter { v ->
            val hay = "${v.name} ${v.originalName}".lowercase(Locale.ROOT)
            tokens.all { hay.contains(it) }
        }.sortedWith(
            compareBy<VodItem> {
                val n = it.name.lowercase(Locale.ROOT)
                when {
                    n == qLower -> 0
                    n.startsWith(qLower) -> 1
                    n.contains(qLower) -> 2
                    else -> 3
                }
            }.thenBy { it.name.lowercase(Locale.ROOT) }
        )
    }

    fun onVodSearchQueryChanged(query: String) {
        val trimmed = query.trim()
        vodSuggestJob?.cancel()
        if (trimmed.length < 2) {
            _ui.value = _ui.value.copy(vodSearchQuery = query, vodSuggestions = emptyList(), vodSearching = false)
            if (trimmed.isEmpty()) loadVod(_ui.value.vodCategoryId, "")
            return
        }
        val srvId = resolveConnectedServerId() ?: run {
            _ui.value = _ui.value.copy(vodSearchQuery = query)
            return
        }
        val prov = providers[srvId] ?: return
        val instantLocal = localVodMatches(srvId, trimmed)
        _ui.value = _ui.value.copy(
            vodSearchQuery = query,
            vodSearching = true,
            vodSuggestions = instantLocal.take(12),
            vodItems = if (instantLocal.isNotEmpty()) instantLocal else _ui.value.vodItems
        )
        vodSuggestJob = viewModelScope.launch {
            delay(220)
            val remote = runCatching { prov.searchVod(trimmed) }.getOrDefault(emptyList())
            cacheVodList(srvId, remote)
            val merged = (remote + localVodMatches(srvId, trimmed)).distinctBy { it.uniqueKey }
            if (_ui.value.vodSearchQuery.trim() == trimmed) {
                _ui.value = _ui.value.copy(
                    vodSearching = false,
                    vodSuggestions = merged.take(12),
                    vodItems = merged
                )
            }
        }
    }

    fun loadVod(categoryId: String = "*", searchQuery: String = "") {
        val srvId = resolveConnectedServerId() ?: return
        val prov = providers[srvId] ?: return
        vodSuggestJob?.cancel()
        vodLoadJob?.cancel()
        vodMoreJob?.cancel()
        val trimmed = searchQuery.trim()
        val cacheKey = "$srvId|$categoryId"

        if (trimmed.length < 2) {
            val cached = synchronized(vodPageCache) { vodPageCache[cacheKey] }
            if (cached != null) {
                _ui.value = _ui.value.copy(
                    activeServerId = srvId,
                    vodCategoryId = categoryId,
                    vodSearchQuery = searchQuery,
                    vodWatchlistOnly = false,
                    vodItems = cached.first,
                    vodHasMore = cached.second,
                    vodNextPage = cached.third,
                    vodLoading = false,
                    vodLoadingMore = false,
                    vodSearching = false,
                    vodSuggestions = emptyList()
                )
                return
            }
        }

        _ui.value = _ui.value.copy(
            activeServerId = srvId,
            vodLoading = true,
            vodLoadingMore = false,
            vodSearching = false,
            vodCategoryId = categoryId,
            vodSearchQuery = searchQuery,
            vodWatchlistOnly = false,
            vodNextPage = 1,
            vodHasMore = false,
            vodSuggestions = if (trimmed.length < 2) emptyList() else _ui.value.vodSuggestions
        )
        vodLoadJob = viewModelScope.launch {
            val srvState = _ui.value.servers.firstOrNull { it.profile.id == srvId }
            if (srvState != null && srvState.vodCategories.isEmpty()) {
                val fetchedCats = runCatching { prov.getCategories("vod") }.getOrDefault(emptyList())
                if (fetchedCats.isNotEmpty()) {
                    updateServerState(srvId) { it.copy(vodCategories = fetchedCats) }
                }
            }
            val pageStep = if (prov is StalkerProvider) 3 else 1
            val (items, hasMore) = runCatching {
                if (trimmed.length >= 2) prov.searchVod(trimmed) to false
                else prov.getVodItems(categoryId, 1)
            }.getOrDefault(emptyList<VodItem>() to false)
            val deduped = items.distinctBy { it.uniqueKey }
            cacheVodList(srvId, deduped)
            val nextPage = 1 + pageStep
            if (trimmed.length < 2 && deduped.isNotEmpty()) {
                synchronized(vodPageCache) {
                    if (vodPageCache.size > 40) vodPageCache.remove(vodPageCache.keys.first())
                    vodPageCache[cacheKey] = Triple(deduped, hasMore, nextPage)
                }
            }
            _ui.value = _ui.value.copy(
                vodItems = deduped,
                vodHasMore = hasMore,
                vodNextPage = nextPage,
                vodSuggestions = if (trimmed.length >= 2) deduped.take(12) else emptyList(),
                vodLoading = false,
                vodLoadingMore = false
            )
        }
    }

    fun loadMoreVod() {
        val st = _ui.value
        if (st.vodLoading || st.vodLoadingMore || !st.vodHasMore || st.vodSearchQuery.trim().length >= 2) return
        val srvId = resolveConnectedServerId() ?: return
        val prov = providers[srvId] ?: return
        val catId = st.vodCategoryId
        val reqPage = st.vodNextPage.coerceAtLeast(2)
        val cacheKey = "$srvId|$catId"
        _ui.value = st.copy(vodLoadingMore = true)

        vodMoreJob?.cancel()
        vodMoreJob = viewModelScope.launch {
            val pageStep = if (prov is StalkerProvider) 3 else 1
            val (fetched, hasMore) = runCatching {
                prov.getVodItems(catId, reqPage)
            }.getOrDefault(emptyList<VodItem>() to false)
            val cur = _ui.value
            if (cur.vodCategoryId != catId || cur.activeServerId != srvId) return@launch
            val existingKeys = cur.vodItems.map { it.uniqueKey }.toHashSet()
            val added = fetched.filter { existingKeys.add(it.uniqueKey) }
            val merged = if (added.isNotEmpty()) cur.vodItems + added else cur.vodItems
            val finalHasMore = hasMore && added.isNotEmpty()
            val nextPage = reqPage + pageStep
            if (added.isNotEmpty()) cacheVodList(srvId, added)
            synchronized(vodPageCache) {
                vodPageCache[cacheKey] = Triple(merged, finalHasMore, nextPage)
            }
            _ui.value = cur.copy(
                vodItems = merged,
                vodHasMore = finalHasMore,
                vodNextPage = nextPage,
                vodLoadingMore = false
            )
        }
    }

    fun selectVod(item: VodItem) {
        if (_ui.value.selectedVod?.uniqueKey == item.uniqueKey && _ui.value.selectedImdbForKey == item.uniqueKey && _ui.value.selectedImdb != null) return
        _ui.value = _ui.value.copy(selectedVod = item, selectedImdb = null, selectedImdbForKey = item.uniqueKey, imdbLoading = true)
        imdbJob?.cancel()
        imdbJob = viewModelScope.launch {
            val meta = runCatching { imdbService.lookup(item.originalName.ifBlank { item.name }, isSeries = item.isSeries) }.getOrNull()
            if (_ui.value.selectedImdbForKey == item.uniqueKey) {
                _ui.value = _ui.value.copy(selectedImdb = meta, imdbLoading = false)
            }
        }
    }

    fun openVodDetails(item: VodItem) {
        if (askPin(isVodLocked()) { openVodDetails(item) }) return
        if (item.isSeries) {
            openSeriesDetails(
                SeriesItem(
                    serverId = item.serverId,
                    id = item.id,
                    name = item.name,
                    originalName = item.originalName,
                    categoryId = item.categoryId,
                    categoryName = item.categoryName,
                    posterUrl = item.posterUrl,
                    year = item.year,
                    rating = item.rating,
                    description = item.description,
                    cmd = item.cmd
                )
            )
            return
        }
        _ui.value = _ui.value.copy(vodDetailsItem = item)
        selectVod(item)
    }

    fun closeVodDetails() {
        _ui.value = _ui.value.copy(vodDetailsItem = null)
    }

    fun playVod(item: VodItem, startPositionMs: Long = 0L) {
        if (item.serverId !in providers) return
        if (askPin(isVodLocked()) { playVod(item, startPositionMs) }) return
        startPlaying(NowPlaying.Movie(item), startPositionMs)
        _ui.value = _ui.value.copy(
            selectedVod = item,
            vodDetailsItem = null,
            previewingChannelKey = null,
            isFullscreen = true,
            statusBanner = if (startPositionMs > 10_000L) "▶ ${Loc.t("Resume", _ui.value.language)}: ${item.name} (${formatResumeClock(startPositionMs)})" else "${tr("Loading...")} ${item.name}"
        )
    }

    fun onSeriesSearchQueryChanged(query: String) {
        val trimmed = query.trim()
        seriesSuggestJob?.cancel()
        if (trimmed.length < 2) {
            _ui.value = _ui.value.copy(seriesSearchQuery = query, seriesSuggestions = emptyList(), seriesSearching = false)
            if (trimmed.isEmpty()) loadSeries(_ui.value.seriesCategoryId, "")
            return
        }
        val srvId = resolveConnectedServerId() ?: run {
            _ui.value = _ui.value.copy(seriesSearchQuery = query)
            return
        }
        val prov = providers[srvId] ?: return
        val instantLocal = localSeriesMatches(srvId, trimmed)
        _ui.value = _ui.value.copy(
            seriesSearchQuery = query,
            seriesSearching = true,
            seriesSuggestions = instantLocal.take(12),
            seriesItems = instantLocal
        )
        seriesSuggestJob = viewModelScope.launch {
            delay(220)
            val remote = runCatching { prov.searchSeries(trimmed) }.getOrDefault(emptyList())
            cacheSeriesList(srvId, remote)
            val merged = (remote + localSeriesMatches(srvId, trimmed)).distinctBy { it.uniqueKey }
            if (_ui.value.seriesSearchQuery.trim() == trimmed) {
                _ui.value = _ui.value.copy(
                    seriesSearching = false,
                    seriesSuggestions = merged.take(12),
                    seriesItems = merged
                )
            }
        }
    }

    fun loadSeries(categoryId: String = "*", searchQuery: String = "") {
        val srvId = resolveConnectedServerId() ?: return
        val prov = providers[srvId] ?: return
        seriesSuggestJob?.cancel()
        seriesCatalogJob?.cancel()
        seriesMoreJob?.cancel()
        val trimmed = searchQuery.trim()
        val cacheKey = "$srvId|$categoryId"

        if (trimmed.length < 2) {
            val cached = synchronized(seriesPageCache) { seriesPageCache[cacheKey] }
            if (cached != null) {
                _ui.value = _ui.value.copy(
                    activeServerId = srvId,
                    seriesCategoryId = categoryId,
                    seriesSearchQuery = searchQuery,
                    seriesWatchlistOnly = false,
                    seriesItems = cached.first,
                    seriesHasMore = cached.second,
                    seriesNextPage = cached.third,
                    seriesLoading = false,
                    seriesLoadingMore = false,
                    seriesSearching = false,
                    seriesSuggestions = emptyList()
                )
                return
            }
        }

        _ui.value = _ui.value.copy(
            activeServerId = srvId,
            seriesLoading = true,
            seriesLoadingMore = false,
            seriesSearching = false,
            seriesCategoryId = categoryId,
            seriesSearchQuery = searchQuery,
            seriesWatchlistOnly = false,
            seriesNextPage = 1,
            seriesHasMore = false,
            seriesSuggestions = if (trimmed.length < 2) emptyList() else _ui.value.seriesSuggestions
        )
        seriesCatalogJob = viewModelScope.launch {
            val srvState = _ui.value.servers.firstOrNull { it.profile.id == srvId }
            if (srvState != null && srvState.seriesCategories.isEmpty()) {
                val fetchedCats = runCatching { prov.getCategories("series") }.getOrDefault(emptyList())
                if (fetchedCats.isNotEmpty()) {
                    updateServerState(srvId) { it.copy(seriesCategories = fetchedCats) }
                }
            }
            val pageStep = if (prov is StalkerProvider) 3 else 1
            val (items, hasMore) = runCatching {
                if (trimmed.length >= 2) prov.searchSeries(trimmed) to false
                else prov.getSeriesItems(categoryId, 1)
            }.getOrDefault(emptyList<SeriesItem>() to false)
            val deduped = items.distinctBy { it.uniqueKey }
            cacheSeriesList(srvId, deduped)
            val nextPage = 1 + pageStep
            if (trimmed.length < 2 && deduped.isNotEmpty()) {
                synchronized(seriesPageCache) {
                    if (seriesPageCache.size > 40) seriesPageCache.remove(seriesPageCache.keys.first())
                    seriesPageCache[cacheKey] = Triple(deduped, hasMore, nextPage)
                }
            }
            _ui.value = _ui.value.copy(
                seriesItems = deduped,
                seriesHasMore = hasMore,
                seriesNextPage = nextPage,
                seriesSuggestions = if (trimmed.length >= 2) deduped.take(12) else emptyList(),
                seriesLoading = false,
                seriesLoadingMore = false
            )
        }
    }

    fun loadMoreSeries() {
        val st = _ui.value
        if (st.seriesLoading || st.seriesLoadingMore || !st.seriesHasMore || st.seriesSearchQuery.trim().length >= 2) return
        val srvId = resolveConnectedServerId() ?: return
        val prov = providers[srvId] ?: return
        val catId = st.seriesCategoryId
        val reqPage = st.seriesNextPage.coerceAtLeast(2)
        val cacheKey = "$srvId|$catId"
        _ui.value = st.copy(seriesLoadingMore = true)

        seriesMoreJob?.cancel()
        seriesMoreJob = viewModelScope.launch {
            val pageStep = if (prov is StalkerProvider) 3 else 1
            val (fetched, hasMore) = runCatching {
                prov.getSeriesItems(catId, reqPage)
            }.getOrDefault(emptyList<SeriesItem>() to false)
            val cur = _ui.value
            if (cur.seriesCategoryId != catId || cur.activeServerId != srvId) return@launch
            val existingKeys = cur.seriesItems.map { it.uniqueKey }.toHashSet()
            val added = fetched.filter { existingKeys.add(it.uniqueKey) }
            val merged = if (added.isNotEmpty()) cur.seriesItems + added else cur.seriesItems
            val finalHasMore = hasMore && added.isNotEmpty()
            val nextPage = reqPage + pageStep
            if (added.isNotEmpty()) cacheSeriesList(srvId, added)
            synchronized(seriesPageCache) {
                seriesPageCache[cacheKey] = Triple(merged, finalHasMore, nextPage)
            }
            _ui.value = cur.copy(
                seriesItems = merged,
                seriesHasMore = finalHasMore,
                seriesNextPage = nextPage,
                seriesLoadingMore = false
            )
        }
    }

    fun openSeriesDetails(item: SeriesItem) {
        val prov = providers[item.serverId] ?: return
        if (askPin(isVodLocked()) { openSeriesDetails(item) }) return
        _ui.value = _ui.value.copy(
            selectedSeries = item,
            seriesDetailsItem = item,
            seasonsLoading = true,
            episodesLoading = false,
            seasons = emptyList(),
            selectedSeason = null,
            episodes = emptyList(),
            selectedImdb = null,
            selectedImdbForKey = item.uniqueKey,
            imdbLoading = true
        )
        imdbJob?.cancel()
        imdbJob = viewModelScope.launch {
            val meta = runCatching { imdbService.lookup(item.originalName.ifBlank { item.name }, isSeries = true) }.getOrNull()
            if (_ui.value.selectedImdbForKey == item.uniqueKey) {
                _ui.value = _ui.value.copy(selectedImdb = meta, imdbLoading = false)
            }
        }
        seriesLoadJob?.cancel()
        seriesLoadJob = viewModelScope.launch {
            try {
                val seas = runCatching { prov.getSeasons(item) }.getOrDefault(emptyList())
                val latestProg = getSeriesLatestProgress(item.serverId, item.id)
                val firstSeason = (if (latestProg != null) seas.firstOrNull { it.seasonNumber == latestProg.seasonNumber } else null)
                    ?: seas.firstOrNull()
                _ui.value = _ui.value.copy(
                    seasonsLoading = false,
                    seasons = seas,
                    selectedSeason = firstSeason,
                    episodesLoading = firstSeason != null && firstSeason.preloadedEpisodes.isEmpty(),
                    episodes = firstSeason?.preloadedEpisodes ?: emptyList()
                )
                if (firstSeason != null && firstSeason.preloadedEpisodes.isEmpty()) {
                    val eps = runCatching { prov.getEpisodes(item, firstSeason) }.getOrDefault(emptyList())
                    _ui.value = _ui.value.copy(episodesLoading = false, episodes = eps)
                }
            } catch (t: Throwable) {
                _ui.value = _ui.value.copy(
                    seasonsLoading = false,
                    episodesLoading = false,
                    statusBanner = "${tr("Error")}: ${describe(t)}"
                )
            }
        }
    }

    fun closeSeriesDetails() {
        _ui.value = _ui.value.copy(seriesDetailsItem = null)
    }

    fun selectSeason(season: SeasonItem) {
        val series = _ui.value.selectedSeries ?: return
        val prov = providers[series.serverId] ?: return
        if (season.preloadedEpisodes.isNotEmpty()) {
            _ui.value = _ui.value.copy(
                selectedSeason = season,
                episodesLoading = false,
                episodes = season.preloadedEpisodes
            )
            return
        }
        _ui.value = _ui.value.copy(selectedSeason = season, episodesLoading = true, episodes = emptyList())
        seriesLoadJob?.cancel()
        seriesLoadJob = viewModelScope.launch {
            val eps = runCatching { prov.getEpisodes(series, season) }.getOrDefault(emptyList())
            _ui.value = _ui.value.copy(episodesLoading = false, episodes = eps)
        }
    }

    fun playEpisode(series: SeriesItem, ep: EpisodeItem, startPositionMs: Long = -1L) {
        if (ep.serverId !in providers) return
        if (askPin(isVodLocked()) { playEpisode(series, ep, startPositionMs) }) return
        val effSeriesId = ep.seriesId.ifBlank { series.id }
        val epKey = "${ep.serverId}|ep|$effSeriesId|${ep.seasonNumber}|${ep.episodeNumber}"
        val altEpKey = "${ep.serverId}|ep|${series.id}|${ep.seasonNumber}|${ep.episodeNumber}"
        val resumeMs = when {
            startPositionMs >= 0L -> startPositionMs
            else -> _ui.value.watchProgress[epKey]?.positionMs ?: _ui.value.watchProgress[altEpKey]?.positionMs ?: 0L
        }
        startPlaying(NowPlaying.Episode(series, ep), resumeMs)
        _ui.value = _ui.value.copy(
            selectedSeries = series,
            seriesDetailsItem = null,
            previewingChannelKey = null,
            isFullscreen = true
        )
    }

    // ==================== SUBTITLES (EXACT SEASON & EPISODE AWARE!) ====================

    fun openSubtitlesSearch(season: Int? = null, episode: Int? = null) {
        val st = _ui.value

        var targetSeason = season
        var targetEpisode = episode
        if (targetSeason == null || targetEpisode == null) {
            val ep = (st.nowPlaying as? NowPlaying.Episode)?.episode
            if (ep != null) {
                targetSeason = ep.seasonNumber
                targetEpisode = ep.episodeNumber
            } else {
                val m = Regex("(?i)S(\\d{1,2})\\s*E(\\d{1,3})").find(player.state.value.title)
                if (m != null) {
                    targetSeason = m.groupValues[1].toIntOrNull()
                    targetEpisode = m.groupValues[2].toIntOrNull()
                }
            }
        }

        val isSeriesSearch = targetSeason != null && targetEpisode != null && targetSeason > 0 && targetEpisode > 0

        val targetKey: String
        val rawTitle: String
        if (isSeriesSearch) {
            val ser = (st.nowPlaying as? NowPlaying.Episode)?.series ?: st.selectedSeries
            targetKey = ser?.uniqueKey ?: ""
            rawTitle = ser?.originalName?.ifBlank { ser.name }
                ?: player.state.value.title.substringBefore(" · S").trim()
        } else {
            val mov = (st.nowPlaying as? NowPlaying.Movie)?.item ?: st.selectedVod
            targetKey = mov?.uniqueKey ?: ""
            rawTitle = mov?.originalName?.ifBlank { mov.name }
                ?: player.state.value.title
        }

        val cleanTitle = imdbService.cleanMediaTitle(rawTitle)
        val cachedImdbId = if (targetKey.isNotEmpty() && st.selectedImdbForKey == targetKey) {
            st.selectedImdb?.imdbId ?: ""
        } else ""

        val contextHeader = if (isSeriesSearch) {
            "$cleanTitle · S%02dE%02d".format(targetSeason, targetEpisode)
        } else {
            cleanTitle
        }

        _ui.value = _ui.value.copy(
            showSubtitlesDialog = true,
            subtitleHeaderContext = contextHeader,
            subtitlesLoading = true,
            subtitleResults = emptyList(),
            subtitleMessage = ""
        )
        viewModelScope.launch {
            var resolvedId = cachedImdbId
            if (resolvedId.isBlank() && cleanTitle.isNotBlank()) {
                val meta = runCatching { imdbService.lookup(cleanTitle, isSeriesSearch) }.getOrNull()
                resolvedId = meta?.imdbId ?: ""
            }
            val list = runCatching {
                subtitleService.search(resolvedId, cleanTitle, targetSeason, targetEpisode)
            }.getOrDefault(emptyList())
            _ui.value = _ui.value.copy(subtitlesLoading = false, subtitleResults = list)
        }
    }

    fun closeSubtitlesDialog() {
        _ui.value = _ui.value.copy(showSubtitlesDialog = false)
    }

    fun loadSubtitle(item: SubtitleItem) {
        _ui.value = _ui.value.copy(subtitlesLoading = true)
        val target = _ui.value.nowPlaying
        viewModelScope.launch {
            try {
                val srtFile: File = subtitleService.downloadToUtf8Srt(item)
                // The viewer may have moved on to something else during the download
                if (_ui.value.nowPlaying === target) player.attachExternalSubtitle(srtFile, item.language)
                _ui.value = _ui.value.copy(
                    subtitlesLoading = false,
                    showSubtitlesDialog = false,
                    statusBanner = "${tr("Subtitles loaded")}: ${item.title}"
                )
            } catch (e: Throwable) {
                _ui.value = _ui.value.copy(subtitlesLoading = false, subtitleMessage = "${tr("Error")}: ${describe(e)}")
            }
        }
    }

    // ==================== EPG & APK UPDATES ====================

    fun syncEpg(force: Boolean) {
        viewModelScope.launch {
            epgEngine.syncEnabledSources(force) { status ->
                _ui.value = _ui.value.copy(epgStatus = status, epgRevision = _ui.value.epgRevision + 1)
                retriggerLiveEpgSearchIfActive()
            }
        }
    }

    private fun updateText(key: String?): String = Loc.t(key ?: "Unknown error", _ui.value.language)

    fun checkForUpdates(silent: Boolean = false) {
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

    fun downloadAndInstallApkUpdate() {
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


    // ==================== v2.0 PREVIOUS CHANNEL & HISTORY ====================

    fun switchToPreviousChannel(): Boolean {
        val prevKey = _ui.value.previousChannelKey ?: return false
        val ch = _ui.value.servers.filter { it.connected }
            .flatMap { it.liveChannels }
            .firstOrNull { it.uniqueKey == prevKey } ?: return false
        playChannel(ch, goFullscreen = _ui.value.isFullscreen)
        return true
    }

    fun getRecentChannels(): List<ChannelItem> {
        val keys = _ui.value.recentChannelKeys
        if (keys.isEmpty()) return emptyList()
        val byKey = _ui.value.servers.filter { it.connected }
            .flatMap { it.liveChannels }
            .associateBy { it.uniqueKey }
        return keys.mapNotNull { byKey[it] }
    }

    // ==================== v2.0 HIDE CATEGORIES / CHANNELS & CUSTOM GROUPS ====================

    fun openManageGroupsDialog() {
        _ui.value = _ui.value.copy(showManageGroupsDialog = true)
    }

    fun closeManageGroupsDialog() {
        _ui.value = _ui.value.copy(showManageGroupsDialog = false)
    }

    fun toggleHideCategory(serverId: String, categoryId: String) {
        val key = "$serverId|$categoryId"
        val next = _ui.value.hiddenCategories.toMutableSet()
        if (!next.add(key)) next.remove(key)
        storage.saveHiddenCategories(next)
        val nextCat = if (_ui.value.selectedCategoryId == categoryId && key in next) "*" else _ui.value.selectedCategoryId
        _ui.value = _ui.value.copy(hiddenCategories = next, selectedCategoryId = nextCat)
    }

    fun toggleHideChannel(channel: ChannelItem) {
        val next = _ui.value.hiddenChannels.toMutableSet()
        if (!next.add(channel.uniqueKey)) next.remove(channel.uniqueKey)
        storage.saveHiddenChannels(next)
        _ui.value = _ui.value.copy(hiddenChannels = next, contextMenuChannel = null)
        if (channel.uniqueKey in next) showBanner("Hidden. To show it again: Manage Groups, Show All Hidden", channel.name)
    }

    fun unhideAllCategoriesAndChannels() {
        storage.saveHiddenCategories(emptySet())
        storage.saveHiddenChannels(emptySet())
        _ui.value = _ui.value.copy(hiddenCategories = emptySet(), hiddenChannels = emptySet())
    }

    fun createCustomGroup(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        val next = _ui.value.customGroups + CustomGroup(name = clean)
        storage.saveCustomGroups(next)
        _ui.value = _ui.value.copy(customGroups = next)
    }

    fun deleteCustomGroup(groupId: String) {
        val next = _ui.value.customGroups.filterNot { it.id == groupId }
        storage.saveCustomGroups(next)
        val nextCat = if (_ui.value.selectedCategoryId == "custom:$groupId") "*" else _ui.value.selectedCategoryId
        _ui.value = _ui.value.copy(customGroups = next, selectedCategoryId = nextCat)
    }

    fun toggleChannelInCustomGroup(groupId: String, channel: ChannelItem) {
        val next = _ui.value.customGroups.map { grp ->
            if (grp.id != groupId) grp
            else {
                val keys = grp.channelKeys.toMutableList()
                if (channel.uniqueKey in keys) keys.remove(channel.uniqueKey) else keys.add(channel.uniqueKey)
                grp.copy(channelKeys = keys)
            }
        }
        storage.saveCustomGroups(next)
        _ui.value = _ui.value.copy(customGroups = next)
    }

    // ==================== v2.0 CONTINUE WATCHING, WATCHED EPISODES & WATCHLIST ====================

    fun saveActiveVodProgressIfNeeded() {
        val target = _ui.value.nowPlaying
        if (target !is NowPlaying.Movie && target !is NowPlaying.Episode) return
        val prog = player.progress.value
        if (prog.positionMs < 10_000L) return
        if (prog.durationMs in 1L..59_999L) return

        val frac = if (prog.durationMs > 0L) prog.positionMs.toFloat() / prog.durationMs.toFloat() else 0f
        val nextMap = _ui.value.watchProgress.toMutableMap()
        val nextWatched = _ui.value.watchedEpisodes.toMutableSet()

        // The length is unknown until the movie opens: keep the one from last time
        fun durationFor(key: String) = prog.durationMs.takeIf { it > 0L } ?: nextMap[key]?.durationMs ?: 0L

        if (target is NowPlaying.Movie) {
            val mov = target.item
            if (frac >= 0.92f) {
                nextMap.remove(mov.uniqueKey)
            } else {
                nextMap[mov.uniqueKey] = WatchProgressEntry(
                    mediaKey = mov.uniqueKey,
                    serverId = mov.serverId,
                    mediaType = "vod",
                    itemId = mov.id,
                    title = mov.name,
                    subtitle = mov.categoryName,
                    posterUrl = mov.posterUrl,
                    positionMs = prog.positionMs,
                    durationMs = durationFor(mov.uniqueKey),
                    updatedAtMs = System.currentTimeMillis(),
                    cmd = mov.cmd,
                    streamUrl = mov.streamUrl,
                    containerExtension = mov.containerExtension
                )
            }
        } else if (target is NowPlaying.Episode) {
            val ser = target.series
            val ep = target.episode
            val effSeriesId = ep.seriesId.ifBlank { ser.id }
            val epKey = "${ep.serverId}|ep|$effSeriesId|${ep.seasonNumber}|${ep.episodeNumber}"
            if (frac >= 0.90f) {
                nextMap.remove(epKey)
                nextWatched.add(epKey)
            } else {
                nextMap[epKey] = WatchProgressEntry(
                    mediaKey = epKey,
                    serverId = ser.serverId,
                    mediaType = "episode",
                    itemId = ep.id,
                    seriesId = ser.id,
                    title = ser.name,
                    subtitle = "S%02dE%02d · %s".format(ep.seasonNumber, ep.episodeNumber, ep.title),
                    posterUrl = ser.posterUrl,
                    positionMs = prog.positionMs,
                    durationMs = durationFor(epKey),
                    seasonNumber = ep.seasonNumber,
                    episodeNumber = ep.episodeNumber,
                    updatedAtMs = System.currentTimeMillis(),
                    cmd = ep.cmd,
                    streamUrl = ep.streamUrl,
                    containerExtension = ep.containerExtension
                )
            }
        }

        storage.saveWatchProgress(nextMap)
        storage.saveWatchedEpisodes(nextWatched)
        _ui.value = _ui.value.copy(watchProgress = nextMap, watchedEpisodes = nextWatched)
    }

    private fun formatResumeClock(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return if (h > 0L) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }

    fun getContinueWatchingForType(mediaType: String): List<WatchProgressEntry> {
        return _ui.value.watchProgress.values
            .filter { it.mediaType == mediaType }
            .sortedByDescending { it.updatedAtMs }
            .take(12)
    }

    fun getSeriesLatestProgress(serverId: String, seriesId: String): WatchProgressEntry? {
        if (serverId.isBlank() || seriesId.isBlank()) return null
        return _ui.value.watchProgress.values
            .filter {
                it.mediaType == "episode" &&
                    it.serverId == serverId &&
                    it.positionMs > 10_000L &&
                    (it.seriesId == seriesId || it.mediaKey.startsWith("$serverId|ep|$seriesId|"))
            }
            .maxByOrNull { it.updatedAtMs }
    }

    fun getUnifiedVodWatchlist(query: String = ""): List<WatchlistEntry> {
        val st = _ui.value
        val byKey = LinkedHashMap<String, WatchlistEntry>()
        // 1. All In-Progress / Continue Watching movies first (sorted by most recently watched)
        val inProgress = st.watchProgress.values
            .filter { it.mediaType == "vod" && it.positionMs >= 10_000L }
            .sortedByDescending { it.updatedAtMs }
        for (p in inProgress) {
            val existingWl = st.watchlist.firstOrNull { it.mediaKey == p.mediaKey }
            byKey[p.mediaKey] = existingWl ?: WatchlistEntry(
                mediaKey = p.mediaKey,
                serverId = p.serverId,
                mediaType = "vod",
                itemId = p.itemId,
                title = p.title,
                posterUrl = p.posterUrl,
                categoryName = p.subtitle,
                cmd = p.cmd,
                streamUrl = p.streamUrl,
                containerExtension = p.containerExtension
            )
        }
        // 2. All manually bookmarked movies
        for (w in st.watchlist) {
            if (w.mediaType == "vod") byKey.putIfAbsent(w.mediaKey, w)
        }
        val q = query.trim().lowercase(Locale.ROOT)
        val list = byKey.values.toList()
        return if (q.isEmpty()) list else list.filter { it.title.lowercase(Locale.ROOT).contains(q) }
    }

    fun getUnifiedSeriesWatchlist(query: String = ""): List<WatchlistEntry> {
        val st = _ui.value
        val byKey = LinkedHashMap<String, WatchlistEntry>()
        // 1. All In-Progress / Continue Watching series first (most recently watched episode per series)
        val latestBySeries = st.watchProgress.values
            .filter { it.mediaType == "episode" && it.positionMs >= 10_000L && it.seriesId.isNotBlank() }
            .sortedByDescending { it.updatedAtMs }
        for (p in latestBySeries) {
            val sKey = "${p.serverId}|series|${p.seriesId}"
            if (byKey.containsKey(sKey)) continue
            val existingWl = st.watchlist.firstOrNull { it.mediaKey == sKey }
            val cached = loadedSeriesCache[p.serverId]?.get(sKey)
                ?: st.seriesItems.firstOrNull { it.uniqueKey == sKey }
            byKey[sKey] = existingWl ?: WatchlistEntry(
                mediaKey = sKey,
                serverId = p.serverId,
                mediaType = "series",
                itemId = p.seriesId,
                title = cached?.name ?: p.title,
                posterUrl = (cached?.posterUrl ?: "").ifBlank { p.posterUrl },
                year = cached?.year ?: "",
                rating = cached?.rating ?: "",
                originalName = cached?.originalName ?: "",
                categoryId = cached?.categoryId ?: "",
                categoryName = cached?.categoryName ?: "",
                cmd = cached?.cmd ?: ""
            )
        }
        // 2. All manually bookmarked series
        for (w in st.watchlist) {
            if (w.mediaType == "series") byKey.putIfAbsent(w.mediaKey, w)
        }
        val q = query.trim().lowercase(Locale.ROOT)
        val list = byKey.values.toList()
        return if (q.isEmpty()) list else list.filter { it.title.lowercase(Locale.ROOT).contains(q) }
    }

    fun toggleVodWatchlistMode() {
        _ui.value = _ui.value.copy(vodWatchlistOnly = !_ui.value.vodWatchlistOnly)
    }

    fun toggleSeriesWatchlistMode() {
        _ui.value = _ui.value.copy(seriesWatchlistOnly = !_ui.value.seriesWatchlistOnly)
    }

    fun toggleWatchlistVod(movie: VodItem) {
        val next = _ui.value.watchlist.toMutableList()
        val idx = next.indexOfFirst { it.mediaKey == movie.uniqueKey }
        val lang = _ui.value.language
        val banner = if (idx >= 0) {
            next.removeAt(idx)
            "${Loc.t("Removed from Watchlist", lang)}: ${movie.name}"
        } else {
            next.add(
                0,
                WatchlistEntry(
                    mediaKey = movie.uniqueKey,
                    serverId = movie.serverId,
                    mediaType = "vod",
                    itemId = movie.id,
                    title = movie.name,
                    posterUrl = movie.posterUrl,
                    year = movie.year,
                    rating = movie.rating,
                    originalName = movie.originalName,
                    categoryId = movie.categoryId,
                    categoryName = movie.categoryName,
                    cmd = movie.cmd,
                    streamUrl = movie.streamUrl,
                    containerExtension = movie.containerExtension
                )
            )
            "★ ${Loc.t("Added to Watchlist", lang)}: ${movie.name}"
        }
        storage.saveWatchlist(next)
        _ui.value = _ui.value.copy(watchlist = next, statusBanner = banner)
    }

    fun toggleWatchlistSeries(series: SeriesItem) {
        val next = _ui.value.watchlist.toMutableList()
        val idx = next.indexOfFirst { it.mediaKey == series.uniqueKey }
        val lang = _ui.value.language
        val banner = if (idx >= 0) {
            next.removeAt(idx)
            "${Loc.t("Removed from Watchlist", lang)}: ${series.name}"
        } else {
            next.add(
                0,
                WatchlistEntry(
                    mediaKey = series.uniqueKey,
                    serverId = series.serverId,
                    mediaType = "series",
                    itemId = series.id,
                    title = series.name,
                    posterUrl = series.posterUrl,
                    year = series.year,
                    rating = series.rating,
                    originalName = series.originalName,
                    categoryId = series.categoryId,
                    categoryName = series.categoryName,
                    cmd = series.cmd
                )
            )
            "★ ${Loc.t("Added to Watchlist", lang)}: ${series.name}"
        }
        storage.saveWatchlist(next)
        _ui.value = _ui.value.copy(watchlist = next, statusBanner = banner)
    }

    /** Continues a movie or an episode from the place where it was stopped. */
    fun resumeFromEntry(entry: WatchProgressEntry) {
        if (entry.serverId !in providers) {
            showBanner("Connect a server first", entry.title)
            return
        }
        if (entry.mediaType == "vod") {
            resumeVodFromEntry(entry)
            return
        }
        val series = loadedSeriesCache[entry.serverId]?.values?.firstOrNull { it.id == entry.seriesId }
            ?: SeriesItem(serverId = entry.serverId, id = entry.seriesId, name = entry.title, posterUrl = entry.posterUrl)
        resumeSeriesFromProgress(series, entry)
    }

    private fun resumeVodFromEntry(entry: WatchProgressEntry) {
        val cached = loadedVodCache[entry.serverId]?.get(entry.mediaKey)
            ?: _ui.value.vodItems.firstOrNull { it.uniqueKey == entry.mediaKey }
        if (cached != null) {
            playVod(cached, startPositionMs = entry.positionMs)
        } else {
            val stub = VodItem(
                serverId = entry.serverId,
                id = entry.itemId,
                name = entry.title,
                categoryName = entry.subtitle,
                posterUrl = entry.posterUrl,
                cmd = entry.cmd,
                streamUrl = entry.streamUrl,
                containerExtension = entry.containerExtension
            )
            playVod(stub, startPositionMs = entry.positionMs)
        }
    }

    fun resumeSeriesFromProgress(series: SeriesItem, progress: WatchProgressEntry) {
        val prov = providers[series.serverId] ?: return
        if (askPin(isVodLocked()) { resumeSeriesFromProgress(series, progress) }) return
        val canDirectPlay = progress.streamUrl.isNotBlank() ||
            (prov.type != SourceType.STALKER && progress.itemId.isNotBlank()) ||
            (prov.type == SourceType.STALKER && progress.cmd.isNotBlank())
        if (canDirectPlay) {
            val epTitle = progress.subtitle.substringAfter("· ", progress.subtitle).ifBlank {
                "Episode ${progress.episodeNumber}"
            }
            val ep = EpisodeItem(
                serverId = series.serverId,
                seriesId = series.id,
                seasonNumber = progress.seasonNumber,
                episodeNumber = progress.episodeNumber,
                id = progress.itemId,
                title = epTitle,
                streamUrl = progress.streamUrl,
                cmd = progress.cmd,
                containerExtension = progress.containerExtension
            )
            _ui.value = _ui.value.copy(
                statusBanner = "▶ ${Loc.t("Resume", _ui.value.language)}: ${series.name} S%02dE%02d (${formatResumeClock(progress.positionMs)})".format(progress.seasonNumber, progress.episodeNumber)
            )
            playEpisode(series, ep, startPositionMs = progress.positionMs)
            return
        }

        // Legacy saved progress without cmd/streamUrl: resolve exact season & episode from portal, then auto-resume!
        _ui.value = _ui.value.copy(
            statusBanner = "▶ ${Loc.t("Resume", _ui.value.language)}: ${series.name} S%02dE%02d...".format(progress.seasonNumber, progress.episodeNumber)
        )
        seriesLoadJob?.cancel()
        seriesLoadJob = viewModelScope.launch {
            val seas = runCatching { prov.getSeasons(series) }.getOrDefault(emptyList())
            val targetSeason = seas.firstOrNull { it.seasonNumber == progress.seasonNumber } ?: seas.firstOrNull()
            if (targetSeason != null) {
                val eps = targetSeason.preloadedEpisodes.ifEmpty {
                    runCatching { prov.getEpisodes(series, targetSeason) }.getOrDefault(emptyList())
                }
                val targetEp = eps.firstOrNull { it.episodeNumber == progress.episodeNumber }
                    ?: eps.firstOrNull { it.id == progress.itemId }
                if (targetEp != null) {
                    playEpisode(series, targetEp, startPositionMs = progress.positionMs)
                    return@launch
                }
            }
            openSeriesDetails(series)
        }
    }

    private fun resolveWatchlistVodItem(entry: WatchlistEntry): VodItem {
        val prog = _ui.value.watchProgress[entry.mediaKey]
        return loadedVodCache[entry.serverId]?.get(entry.mediaKey)
            ?: _ui.value.vodItems.firstOrNull { it.uniqueKey == entry.mediaKey }
            ?: VodItem(
                serverId = entry.serverId,
                id = entry.itemId,
                name = entry.title,
                originalName = entry.originalName,
                categoryId = entry.categoryId,
                categoryName = entry.categoryName,
                posterUrl = entry.posterUrl,
                year = entry.year,
                rating = entry.rating,
                cmd = entry.cmd.ifBlank { prog?.cmd ?: "" },
                streamUrl = entry.streamUrl.ifBlank { prog?.streamUrl ?: "" },
                containerExtension = entry.containerExtension.ifBlank { prog?.containerExtension ?: "mp4" }
            )
    }

    private fun resolveWatchlistSeriesItem(entry: WatchlistEntry): SeriesItem {
        return loadedSeriesCache[entry.serverId]?.get(entry.mediaKey)
            ?: _ui.value.seriesItems.firstOrNull { it.uniqueKey == entry.mediaKey }
            ?: SeriesItem(
                serverId = entry.serverId,
                id = entry.itemId,
                name = entry.title,
                originalName = entry.originalName,
                categoryId = entry.categoryId,
                categoryName = entry.categoryName,
                posterUrl = entry.posterUrl,
                year = entry.year,
                rating = entry.rating,
                cmd = entry.cmd
            )
    }

    fun openWatchlistVod(entry: WatchlistEntry, forceDetails: Boolean = false) {
        val item = resolveWatchlistVodItem(entry)
        val resumeMs = _ui.value.watchProgress[entry.mediaKey]?.positionMs ?: 0L
        if (!forceDetails && resumeMs > 10_000L && providers.containsKey(item.serverId)) {
            playVod(item, startPositionMs = resumeMs)
        } else {
            openVodDetails(item)
        }
    }

    fun openWatchlistSeries(entry: WatchlistEntry, forceDetails: Boolean = false) {
        val item = resolveWatchlistSeriesItem(entry)
        val latest = getSeriesLatestProgress(entry.serverId, entry.itemId)
        if (!forceDetails && latest != null && latest.positionMs > 10_000L && providers.containsKey(item.serverId)) {
            resumeSeriesFromProgress(item, latest)
        } else {
            openSeriesDetails(item)
        }
    }

    // ==================== v2.0 SLEEP TIMER & EXTERNAL PLAYER ====================

    fun setSleepTimerMinutes(minutes: Int) {
        if (minutes <= 0) {
            _ui.value = _ui.value.copy(sleepTimerEndMs = 0L, sleepTimerRemainingMin = 0, statusBanner = tr("Sleep timer off"))
        } else {
            val end = System.currentTimeMillis() + minutes * 60_000L
            _ui.value = _ui.value.copy(sleepTimerEndMs = end, sleepTimerRemainingMin = minutes, statusBanner = "${tr("Sleep Timer")}: $minutes ${tr("min")}")
        }
    }

    fun openCurrentInExternalPlayer() {
        val url = player.currentUrl
        if (url.isBlank()) {
            _ui.value = _ui.value.copy(statusBanner = tr("Nothing is playing now"))
            return
        }
        val title = player.state.value.title.ifBlank { "Chosen Player" }
        stopPlayback()
        _ui.value = _ui.value.copy(isFullscreen = false)
        val ok = ChosenExoPlayer.openInExternalPlayer(getApplication(), url, title)
        if (!ok) _ui.value = _ui.value.copy(statusBanner = tr("No other player is installed. Install VLC or MX Player"))
    }

    fun openChannelInExternalPlayer(channel: ChannelItem) {
        val prov = providers[channel.serverId] ?: return
        if (askPin(needsPin(channel)) { openChannelInExternalPlayer(channel) }) return
        _ui.value = _ui.value.copy(contextMenuChannel = null, statusBanner = "${tr("Opening in another player...")} ${channel.name}")
        viewModelScope.launch {
            try {
                val (url, _) = prov.resolveLiveUrl(channel)
                stopPlayback()
                _ui.value = _ui.value.copy(isFullscreen = false)
                val ok = ChosenExoPlayer.openInExternalPlayer(getApplication(), url, channel.name)
                if (!ok) _ui.value = _ui.value.copy(statusBanner = tr("No other player is installed. Install VLC or MX Player"))
            } catch (e: Throwable) {
                _ui.value = _ui.value.copy(statusBanner = "${tr("Error")}: ${describe(e)}")
            }
        }
    }

    fun openVodInExternalPlayer(item: VodItem) {
        val prov = providers[item.serverId] ?: return
        if (askPin(isVodLocked()) { openVodInExternalPlayer(item) }) return
        _ui.value = _ui.value.copy(vodDetailsItem = null, statusBanner = "${tr("Opening in another player...")} ${item.name}")
        viewModelScope.launch {
            try {
                val (url, _) = prov.resolveVodUrl(item)
                stopPlayback()
                val ok = ChosenExoPlayer.openInExternalPlayer(getApplication(), url, item.name)
                if (!ok) _ui.value = _ui.value.copy(statusBanner = tr("No other player is installed. Install VLC or MX Player"))
            } catch (e: Throwable) {
                _ui.value = _ui.value.copy(statusBanner = "${tr("Error")}: ${describe(e)}")
            }
        }
    }

    // ==================== v2.0 PLAYER SETTINGS, PARENTAL PIN & BACKUP/RESTORE ====================

    fun updatePlayerSettings(transform: (AppSettings) -> AppSettings) {
        // The saved ones: the language, the theme and the last channel are saved without going through here
        val updated = transform(storage.loadSettings())
        storage.saveSettings(updated)
        player.applySettings(updated)
        _ui.value = _ui.value.copy(appSettings = updated)
    }

    // ==================== PARENTAL LOCK ====================

    private fun isLockOn(): Boolean = _ui.value.appSettings.parentalPin.isNotEmpty() && !_ui.value.parentalUnlocked

    private fun isVodLocked(): Boolean = isLockOn() && _ui.value.appSettings.parentalLockVod

    private fun isSectionLocked(sec: MainSection): Boolean = when (sec) {
        MainSection.VOD, MainSection.SERIES -> isVodLocked()
        MainSection.SETTINGS -> isLockOn() && _ui.value.appSettings.parentalLockSettings
        else -> false
    }

    private fun needsPin(channel: ChannelItem): Boolean = isLockOn() && channel.isLockedIn(_ui.value.appSettings)

    private fun needsPin(target: NowPlaying): Boolean = when (target) {
        is NowPlaying.Live -> needsPin(target.channel)
        is NowPlaying.Catchup -> needsPin(target.channel)
        is NowPlaying.Movie, is NowPlaying.Episode -> isVodLocked()
        is NowPlaying.Radio, is NowPlaying.Recording -> false
    }

    /** Every way to locked content goes through here. Returns true when the PIN is asked first, and [then] runs after the right one. */
    private fun askPin(needed: Boolean, then: () -> Unit): Boolean {
        if (!needed) return false
        afterPin = then
        _ui.value = _ui.value.copy(showPinDialog = true, pinDialogMode = "unlock", pinError = "")
        return true
    }

    /** The PIN is asked again from now on. */
    fun lockNow() {
        if (_ui.value.appSettings.parentalPin.isEmpty() || !_ui.value.parentalUnlocked) return
        _ui.value = _ui.value.copy(parentalUnlocked = false)
        if (isVodLocked()) _ui.value = _ui.value.copy(vodDetailsItem = null, seriesDetailsItem = null)
        if (isSectionLocked(_ui.value.section)) _ui.value = _ui.value.copy(section = MainSection.HOME)
    }

    fun openSetPinDialog() {
        if (askPin(isLockOn()) { openSetPinDialog() }) return
        afterPin = null
        _ui.value = _ui.value.copy(showPinDialog = true, pinDialogMode = "set_pin", pinError = "")
    }

    fun closePinDialog() {
        afterPin = null
        _ui.value = _ui.value.copy(showPinDialog = false, pinError = "")
    }

    fun clearParentalPin() {
        if (askPin(isLockOn()) { clearParentalPin() }) return
        saveLock {
            it.copy(
                parentalPin = "", parentalLockVod = false, parentalLockSettings = false,
                lockedCategories = emptySet(), lockedChannels = emptySet(), pinFailures = 0, pinBlockedUntilMs = 0L
            )
        }
        closePinDialog()
    }

    fun toggleLockVod() = changeLock { it.copy(parentalLockVod = !it.parentalLockVod) }

    fun toggleLockSettings() = changeLock { it.copy(parentalLockSettings = !it.parentalLockSettings) }

    fun toggleLockCategory(serverId: String, categoryId: String) =
        changeLock { it.copy(lockedCategories = it.lockedCategories.toggled("$serverId|$categoryId")) }

    fun toggleLockChannel(channel: ChannelItem) {
        closeChannelContextMenu()
        changeLock { it.copy(lockedChannels = it.lockedChannels.toggled(channel.uniqueKey)) }
    }

    private fun Set<String>.toggled(key: String): Set<String> = if (key in this) this - key else this + key

    private fun changeLock(transform: (AppSettings) -> AppSettings) {
        if (askPin(isLockOn()) { changeLock(transform) }) return
        if (_ui.value.appSettings.parentalPin.isEmpty()) {
            openSetPinDialog()
            afterPin = { changeLock(transform) }
            return
        }
        saveLock(transform)
    }

    private fun saveLock(transform: (AppSettings) -> AppSettings) {
        val updated = transform(storage.loadSettings())
        storage.saveSettings(updated)
        _ui.value = _ui.value.copy(appSettings = updated)
    }

    fun submitPin(pin: String) {
        val clean = pin.trim()
        val lang = _ui.value.language
        if (_ui.value.pinDialogMode == "set_pin") {
            if (clean.length < 4) {
                _ui.value = _ui.value.copy(pinError = Loc.t("PIN must be at least 4 digits", lang))
                return
            }
            saveLock { it.copy(parentalPin = clean, pinFailures = 0, pinBlockedUntilMs = 0L) }
            showBanner("PIN saved. It will be asked after you leave the app or press Lock Now")
            pinAccepted()
            return
        }

        val settings = _ui.value.appSettings
        val now = System.currentTimeMillis()
        // Not more than the longest wait, also when the clock of the TV was wrong and moved back
        val waitMs = (settings.pinBlockedUntilMs - now).coerceAtMost(MAX_PIN_WAIT_MS)
        if (waitMs > 0L) {
            _ui.value = _ui.value.copy(pinError = "${Loc.t("Too many wrong tries. Minutes to wait:", lang)} ${(waitMs + 59_999L) / 60_000L}")
        } else if (clean == settings.parentalPin) {
            if (settings.pinFailures > 0) saveLock { it.copy(pinFailures = 0, pinBlockedUntilMs = 0L) }
            pinAccepted()
        } else {
            val failures = settings.pinFailures + 1
            val block = if (failures < 5) 0L else (60_000L shl (failures - 5).coerceAtMost(4)).coerceAtMost(MAX_PIN_WAIT_MS)
            saveLock { it.copy(pinFailures = failures, pinBlockedUntilMs = if (block > 0L) now + block else 0L) }
            _ui.value = _ui.value.copy(
                pinError = if (block > 0L) "${Loc.t("Too many wrong tries. Minutes to wait:", lang)} ${block / 60_000L}" else Loc.t("Wrong PIN", lang)
            )
        }
    }

    private fun pinAccepted() {
        val then = afterPin
        afterPin = null
        _ui.value = _ui.value.copy(showPinDialog = false, pinError = "", parentalUnlocked = true)
        then?.invoke()
    }

    // ==================== BACKUP & RESTORE ====================

    private fun currentBackupData(): BackupBundle {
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

    private fun restoreBlocker(): String? = when {
        recorder.active.value.isRecording -> "Stop the recording before restoring a backup"
        _ui.value.servers.any { it.busy } -> "Wait until the server finishes connecting, then try again"
        else -> null
    }

    private fun applyRestoredBackup(bundle: BackupBundle): Boolean {
        stopPlayback()
        providers.clear()
        // Shown servers must match the saved ones, also when lastServerId points to a server that is gone
        val activeId = bundle.settings.lastServerId.takeIf { id -> bundle.servers.any { it.id == id } }
            ?: bundle.servers.firstOrNull()?.id
        val complete = storage.applyBackup(bundle)

        applyAppThemePreset(bundle.settings.themeId)
        player.applySettings(bundle.settings)
        recorder.customDirPath = bundle.settings.recordingFolderPath
        epgEngine.replaceManualOverrides(bundle.epgOverrides)
        epgEngine.setCustomXmltvUrls(bundle.settings.customXmltvUrls)
        _ui.value = _ui.value.copy(
            appSettings = bundle.settings,
            themeId = bundle.settings.themeId,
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

    // ==================== v2.1 PiP, DIRECT CHANNEL NUMBER DIAL & REMOTE MAPPING ====================

    fun requestPipMode() {
        onRequestPip?.invoke()
    }

    fun jumpToChannelNumber(oneBasedNumber: Int): Boolean {
        val list = if (activeLiveList.isNotEmpty()) activeLiveList else getDisplayedLiveChannels()
        if (list.isEmpty()) return false
        val idx = (oneBasedNumber - 1).coerceIn(0, list.lastIndex)
        playChannel(list[idx], goFullscreen = true)
        return true
    }

    // ==================== v2.1 EPG GRID, MANUAL ASSIGN EPG, OFFSET & CUSTOM XMLTV ====================

    fun shiftEpgGridHours(delta: Int) {
        val next = (_ui.value.epgGridOffsetHours + delta).coerceIn(-24, 48)
        _ui.value = _ui.value.copy(epgGridOffsetHours = next)
    }

    fun resetEpgGridNow() {
        _ui.value = _ui.value.copy(epgGridOffsetHours = 0)
    }

    fun openEpgProgramAction(channel: ChannelItem, program: EpgProgram) {
        _ui.value = _ui.value.copy(epgGridProgramAction = channel to program)
    }

    fun closeEpgProgramAction() {
        _ui.value = _ui.value.copy(epgGridProgramAction = null)
    }

    fun openAssignEpgDialog(channel: ChannelItem) {
        _ui.value = _ui.value.copy(contextMenuChannel = null, assignEpgChannel = channel)
    }

    fun closeAssignEpgDialog() {
        _ui.value = _ui.value.copy(assignEpgChannel = null)
    }

    fun assignManualEpg(channel: ChannelItem, xmltvId: String, offsetMinutes: Int) {
        epgEngine.setManualOverride(channel.uniqueKey, xmltvId, offsetMinutes)
        _ui.value = _ui.value.copy(
            assignEpgChannel = null,
            epgRevision = _ui.value.epgRevision + 1,
            statusBanner = "${tr("Guide updated")}: ${channel.name}"
        )
    }

    fun adjustServerEpgOffset(serverId: String, deltaMinutes: Int) {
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

    fun addCustomXmltvUrl(url: String) {
        val clean = url.trim()
        if (!clean.startsWith("http", ignoreCase = true)) return
        updatePlayerSettings { s ->
            if (clean in s.customXmltvUrls) s else s.copy(customXmltvUrls = s.customXmltvUrls + clean)
        }
        epgEngine.setCustomXmltvUrls(_ui.value.appSettings.customXmltvUrls)
        syncEpg(force = false)
    }

    fun removeCustomXmltvUrl(url: String) {
        updatePlayerSettings { s -> s.copy(customXmltvUrls = s.customXmltvUrls - url) }
        epgEngine.setCustomXmltvUrls(_ui.value.appSettings.customXmltvUrls)
        _ui.value = _ui.value.copy(epgRevision = _ui.value.epgRevision + 1)
    }

    // ==================== START WITH THE TV ====================

    /** Since Android 10 an app may open by itself only when the user allows it to appear on top of other apps. */
    fun canStartOnBoot(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || Settings.canDrawOverlays(getApplication())

    fun toggleAutoStartOnBoot() {
        val on = !_ui.value.appSettings.autoStartOnBoot
        updatePlayerSettings { it.copy(autoStartOnBoot = on) }
        if (on && !canStartOnBoot()) askToStartOnBoot()
    }

    fun askToStartOnBoot() {
        val app = getApplication<Application>()
        val screen = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${app.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opened = runCatching { app.startActivity(screen) }.isSuccess
        val text = if (opened) "Allow Chosen Player to appear on top of other apps, then come back"
        else "This TV does not let apps open by themselves"
        _ui.value = _ui.value.copy(statusBanner = Loc.t(text, _ui.value.language))
    }

    // ==================== v2.1 SCHEDULED RECORDINGS, REMINDERS & RECORDING FOLDER ====================

    fun setRecordingFolderPath(path: String) {
        recorder.customDirPath = path.trim()
        updatePlayerSettings { it.copy(recordingFolderPath = path.trim()) }
        recorder.refreshFiles()
    }

    fun scheduleRecording(channel: ChannelItem, program: EpgProgram) {
        if (askPin(needsPin(channel)) { scheduleRecording(channel, program) }) return
        val overlap = recordings.add(
            ScheduledRecording(
                serverId = channel.serverId,
                channelId = channel.id,
                channelKey = channel.uniqueKey,
                channelName = channel.name,
                programTitle = program.title,
                startUtcMs = program.startUtcMs,
                endUtcMs = program.endUtcMs
            )
        )
        _ui.value = _ui.value.copy(epgGridProgramAction = null)
        if (overlap == null) showBanner("Recording scheduled", program.title)
        else showBanner("Only one channel can be recorded at a time. At the same hour there is also", overlap.programTitle)
    }

    fun cancelScheduledRecording(id: String) = recordings.cancel(id)

    fun addProgramReminder(channel: ChannelItem, program: EpgProgram) {
        val item = ProgramReminder(
            serverId = channel.serverId,
            channelId = channel.id,
            channelKey = channel.uniqueKey,
            channelName = channel.name,
            programTitle = program.title,
            startUtcMs = program.startUtcMs
        )
        val next = (_ui.value.reminders + item).sortedBy { it.startUtcMs }
        storage.saveReminders(next)
        _ui.value = _ui.value.copy(
            reminders = next,
            epgGridProgramAction = null,
            statusBanner = "${tr("Reminder set")}: ${program.title}"
        )
    }

    fun cancelReminder(id: String) {
        val next = _ui.value.reminders.filterNot { it.id == id }
        storage.saveReminders(next)
        _ui.value = _ui.value.copy(reminders = next)
    }

    private fun checkReminders() {
        val now = System.currentTimeMillis()
        val waiting = _ui.value.reminders.filter { now - it.startUtcMs < 10 * 60_000L }
        val due = waiting.firstOrNull { !it.triggered && it.startUtcMs <= now }
        val next = waiting.map { if (it.id == due?.id) it.copy(triggered = true) else it }
        if (next != _ui.value.reminders) {
            storage.saveReminders(next)
            _ui.value = _ui.value.copy(reminders = next)
        }
        if (due == null) return
        _ui.value = _ui.value.copy(statusBanner = "🔔 ${due.programTitle} (${due.channelName})")
        _ui.value.servers.firstOrNull { it.connected && it.profile.id == due.serverId }?.liveChannels
            ?.firstOrNull { it.uniqueKey == due.channelKey }
            ?.let { playChannel(it, goFullscreen = true) }
    }

    // ==================== v2.2 QR PHONE PAIRING, VESPERTV SHELL & HOME HUB ====================

    fun toggleLiveWideEpgMode() {
        _ui.value = _ui.value.copy(liveWideEpgMode = !_ui.value.liveWideEpgMode)
    }

    fun toggleSidebarPinned() {
        _ui.value = _ui.value.copy(sidebarPinned = !_ui.value.sidebarPinned)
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
