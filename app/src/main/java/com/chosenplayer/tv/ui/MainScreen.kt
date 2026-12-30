package com.chosenplayer.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chosenplayer.tv.*
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.ui.theme.*
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

@Composable
fun ChosenPlayerAppRoot(
    vm: AppViewModel,
    onConfirmExit: () -> Unit
) {
    val state by vm.ui.collectAsState()
    val pState by vm.player.state.collectAsState()
    val recState by vm.recorder.active.collectAsState()
    val recFiles by vm.recorder.files.collectAsState()
    val lang = state.language
    val density = LocalDensity.current

    val liveCatListState = rememberLazyListState()
    val liveChannelListState = rememberLazyListState()
    var previewBounds by remember { mutableStateOf<Rect?>(null) }
    var sidebarHasFocus by remember { mutableStateOf(false) }
    // Both outlive the full screen picture, so every screen comes back as it was left
    val screens = rememberSaveableStateHolder()
    val screenFocus = remember { ScreenFocus() }
    var somethingMarked by remember { mutableStateOf(false) }
    val screenVisible = !state.isFullscreen && !state.showSplash

    // Asked for the servers: at them, and not at the page of the settings from last time. Has to run before the next one.
    LaunchedEffect(state.section) {
        if (state.section == MainSection.SERVERS) screenFocus.startSettingsAt(if (state.servers.isEmpty()) "add" else "page_SERVERS")
    }
    LaunchedEffect(state.section, screenVisible, screenFocus.requests) {
        if (screenVisible) screenFocus.place()
    }
    // The marked item was deleted
    LaunchedEffect(somethingMarked, screenVisible) {
        if (screenVisible && !somethingMarked) {
            delay(350)
            screenFocus.again()
        }
    }

    // What just happened, for a moment
    var notice by remember { mutableStateOf("") }
    LaunchedEffect(state.statusBanner) {
        notice = state.statusBanner
        delay(3_000L + 50L * notice.length)
        notice = ""
    }

    Box(modifier = Modifier.fillMaxSize().background(if (state.isFullscreen) Color.Black else NavyMain)) {
        // Layer 1: Main TV Workspace (only mounted when NOT fullscreen and splash finished)
        if (screenVisible) {
            val screenWidthDp = LocalConfiguration.current.screenWidthDp
            val isCompactPhone = screenWidthDp < 720

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .background(NavyMain)
                    .onFocusChanged { somethingMarked = it.hasFocus }
                    .onPreviewKeyEvent {
                        if (it.type == KeyEventType.KeyDown) screenFocus.onKey(it.nativeKeyEvent.keyCode)
                        false
                    }
            ) {
                val sidebarExpanded = state.sidebarPinned ||
                    sidebarHasFocus ||
                    state.section == MainSection.HOME
                NavigationSidebar(
                    section = state.section,
                    lang = lang,
                    activeServer = state.servers.firstOrNull { it.profile.id == state.activeServerId && it.connected } ?: state.servers.firstOrNull { it.connected },
                    hiddenChannels = state.hiddenChannels,
                    hasTelegram = state.hasTelegram,
                    hasUpdate = state.updateInfo?.hasUpdate == true,
                    isRecording = recState.isRecording,
                    compact = isCompactPhone,
                    expanded = sidebarExpanded,
                    onFocusStateChanged = {
                        // Opened only when asked for: its width moves everything on the screen
                        sidebarHasFocus = it && (sidebarHasFocus || screenFocus.onMenuMarked())
                    },
                    onSelectSection = { vm.setSection(it) }
                )

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (state.section.menuEntry == MainSection.FAVORITES) {
                        LibraryTabs(state.section, lang) { vm.setSection(it) }
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .enterFromSideAt { screenFocus.find()?.requester }
                            .focusGroup()
                    ) {
                        // The servers are a page of the settings
                        val screen = if (state.section == MainSection.SERVERS) MainSection.SETTINGS else state.section
                        screenFocus.section = screen
                        screens.SaveableStateProvider(screen.name) {
                        CompositionLocalProvider(LocalScreenFocus provides screenFocus) {
                        when (state.section) {
                            MainSection.HOME -> HomeWorkspace(vm = vm, state = state)
                            MainSection.SEARCH -> SearchWorkspace(vm = vm, state = state, recState = recState)
                            MainSection.LIVE_TV -> LiveTvWorkspace(
                                vm = vm,
                                state = state,
                                recState = recState,
                                isCompact = isCompactPhone,
                                catListState = liveCatListState,
                                channelListState = liveChannelListState,
                                onPreviewBoundsChanged = { previewBounds = it }
                            )
                            MainSection.EPG_GRID -> EpgGridWorkspace(vm = vm, state = state)
                            MainSection.LIVE_SPORTS -> LiveSportsWorkspace(vm = vm, state = state)
                            MainSection.ARCHIVE -> ArchiveWorkspace(vm = vm, state = state, recState = recState)
                            MainSection.VOD -> VodWorkspace(vm = vm, state = state)
                            MainSection.SERIES -> SeriesWorkspace(vm = vm, state = state)
                            MainSection.RADIO -> RadioWorkspace(vm = vm, state = state)
                            MainSection.TELEGRAM -> TelegramWorkspace(vm = vm, state = state)
                            MainSection.FAVORITES -> FavoritesWorkspace(vm = vm, state = state)
                            MainSection.HISTORY -> HistoryWorkspace(vm = vm, state = state)
                            MainSection.RECORDINGS -> RecordingsWorkspace(vm = vm, recState = recState, files = recFiles, lang = lang)
                            MainSection.SERVERS, MainSection.SETTINGS -> SettingsWorkspace(vm = vm, state = state)
                        }
                        }
                        }
                    }
                }
            }
        }

        // Layer 2: ONE SINGLE PERSISTENT Hardware SurfaceView ExoPlayerSurface (0ms Fullscreen <-> Preview)
        val showMiniPreview = !state.showSplash &&
            !state.isFullscreen &&
            state.section == MainSection.LIVE_TV &&
            previewBounds != null &&
            (previewBounds?.width ?: 0f) > 20f &&
            (previewBounds?.height ?: 0f) > 20f

        val videoModifier = when {
            state.isFullscreen && !state.showSplash -> Modifier.fillMaxSize()
            showMiniPreview -> {
                val r = previewBounds!!
                with(density) {
                    Modifier
                        .align(AbsoluteAlignment.TopLeft) // the frame is measured from the left also in Hebrew
                        .absoluteOffset { IntOffset(r.left.roundToInt(), r.top.roundToInt()) }
                        .size(r.width.toDp(), r.height.toDp())
                }
            }
            else -> Modifier.absoluteOffset(x = (-4000).dp, y = (-4000).dp).size(1.dp)
        }

        ExoPlayerSurface(
            chosenPlayer = vm.player,
            resizeMode = pState.resizeMode,
            modifier = videoModifier
        )

        if (showMiniPreview && (pState.isBuffering || pState.errorMessage != null)) {
            val r = previewBounds!!
            Box(
                modifier = with(density) {
                    Modifier
                        .align(AbsoluteAlignment.TopLeft) // the frame is measured from the left also in Hebrew
                        .absoluteOffset { IntOffset(r.left.roundToInt(), r.top.roundToInt()) }
                        .size(r.width.toDp(), r.height.toDp())
                },
                contentAlignment = Alignment.Center
            ) {
                val note = playerNote(pState, state.playingAccount, lang)
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (pState.isBuffering) CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(28.dp))
                    if (note != null) {
                        Text(
                            text = note,
                            color = Color.White,
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center,
                            maxLines = 5,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .background(NavyPanel.copy(alpha = 0.92f), RoundedCornerShape(8.dp))
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }

        // Layer 3: Fullscreen Live TV Side Drawer + Clean Zap Banner + VOD/Series OSD
        if (state.isFullscreen && !state.showSplash) {
            FullscreenControlsOverlay(
                vm = vm,
                appState = state,
                chosenPlayer = vm.player,
                recordingState = recState,
                lang = lang,
                onExitFullscreen = { vm.setFullscreen(false) },
                onZapChannel = { vm.zapChannel(it) },
                onOpenSubtitles = { vm.openSubtitlesSearch() }
            )
        }

        if (screenVisible && notice.isNotBlank()) {
            Text(
                text = notice,
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 22.dp)
                    .widthIn(max = 620.dp)
                    .background(NavyDeep.copy(alpha = 0.96f), RoundedCornerShape(12.dp))
                    .border(1.dp, RoyalGold.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 18.dp, vertical = 11.dp)
            )
        }

        if (state.isFullscreen && state.screenNotice.isNotBlank()) {
            Text(
                text = state.screenNotice,
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 26.dp)
                    .widthIn(max = 620.dp)
                    .background(NavyDeep.copy(alpha = 0.94f), RoundedCornerShape(12.dp))
                    .border(1.dp, RoyalGold.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 18.dp, vertical = 11.dp)
            )
        }

        // Layer 4: Animated Fullscreen Launch Splash Screen (Fix #11)
        if (state.showSplash) {
            LaunchSplashScreen(onFinished = { vm.dismissSplash() })
        }
    }

    // Phone QR Server Pairing Dialog (v2.2)
    if (state.showQrPairingDialog) {
        QrPairingDialog(
            pairingUrl = state.qrPairingUrl,
            statusMessage = state.qrPairingMessage,
            lang = lang,
            onDismiss = { vm.closeQrPairingDialog() }
        )
    }

    state.faultReport?.let { report -> FaultReportDialog(report, lang) { vm.closeFaultReport() } }

    // Backup & Restore Dialog
    BackupDialogHost(backup = vm.backup, lang = lang)

    // Manage Groups & Hidden Categories Dialog (v2.0)
    if (state.showManageGroupsDialog) {
        val activeSrv = state.servers.firstOrNull { it.profile.id == state.activeServerId && it.connected }
            ?: state.servers.firstOrNull { it.connected }
        if (activeSrv != null) {
            ManageGroupsDialog(
                serverId = activeSrv.profile.id,
                categories = activeSrv.liveCategories,
                hiddenCategories = state.hiddenCategories,
                lockedCategories = state.appSettings.lockedCategories,
                customGroups = state.customGroups,
                lang = lang,
                onToggleHideCategory = { catId -> vm.toggleHideCategory(activeSrv.profile.id, catId) },
                onToggleLockCategory = { catId -> vm.toggleLockCategory(activeSrv.profile.id, catId) },
                onUnhideAll = { vm.unhideAllCategoriesAndChannels() },
                onCreateCustomGroup = { vm.createCustomGroup(it) },
                onDeleteCustomGroup = { vm.askToDeleteCustomGroup(it) },
                onDismiss = { vm.closeManageGroupsDialog() }
            )
        }
    }

    // Parental Controls PIN Prompt Dialog (v2.0)
    if (state.showPinDialog) {
        PinPromptDialog(
            mode = state.pinDialogMode,
            errorText = state.pinError,
            lang = lang,
            onSubmit = { vm.submitPin(it) },
            onDismiss = { vm.closePinDialog() }
        )
    }

    // Exit Confirmation Dialog (Fix #3)
    if (state.showExitDialog) {
        ConfirmDialog(
            title = Loc.t("Exit App", lang),
            text = Loc.t("Are you sure you want to exit Chosen Player?", lang),
            lang = lang,
            note = if (recState.isRecording) Loc.t("The recording goes on also after you exit", lang) else "",
            onConfirm = onConfirmExit,
            onDismiss = { vm.dismissExitDialog() }
        )
    }

    if (state.deleteQuestion.isNotEmpty()) {
        ConfirmDialog(
            title = Loc.t(state.deleteQuestion, lang),
            text = state.deleteName,
            lang = lang,
            onConfirm = { vm.confirmDelete() },
            onDismiss = { vm.cancelDelete() }
        )
    }

    state.watchMenu?.let { menu -> WatchMenuDialog(vm, menu, lang) }

    // VOD IMDb Movie Details Modal
    val vodDetails = state.vodDetailsItem
    if (vodDetails != null) {
        val resumeMs = state.watchProgress[vodDetails.uniqueKey]?.positionMs ?: 0L
        val inWl = state.watchlist.any { it.mediaKey == vodDetails.uniqueKey }
        VodDetailsDialog(
            movie = vodDetails,
            imdb = if (state.selectedVod?.uniqueKey == vodDetails.uniqueKey) state.selectedImdb else null,
            loadingImdb = state.imdbLoading,
            resumePositionMs = resumeMs,
            inWatchlist = inWl,
            lang = lang,
            onPlay = { vm.playVod(vodDetails, startPositionMs = resumeMs) },
            onPlayFromStart = { vm.playVod(vodDetails, startPositionMs = 0L) },
            onToggleWatchlist = { vm.toggleWatchlistVod(vodDetails) },
            onOpenExternal = { vm.openVodInExternalPlayer(vodDetails) },
            onSubtitles = { vm.openSubtitlesSearch() },
            onDismiss = { vm.closeVodDetails() }
        )
    }

    // Series Details, Seasons & Episodes Modal
    val seriesDetails = state.seriesDetailsItem
    if (seriesDetails != null) {
        val inWl = state.watchlist.any { it.mediaKey == seriesDetails.uniqueKey }
        val latestSerProg = remember(state.watchProgress, seriesDetails.uniqueKey) {
            vm.getSeriesLatestProgress(seriesDetails.serverId, seriesDetails.id)
        }
        SeriesDetailsDialog(
            series = seriesDetails,
            imdb = if (state.selectedSeries?.uniqueKey == seriesDetails.uniqueKey) state.selectedImdb else null,
            loadingImdb = state.imdbLoading,
            seasonsLoading = state.seasonsLoading,
            episodesLoading = state.episodesLoading,
            seasons = state.seasons,
            selectedSeason = state.selectedSeason,
            episodes = state.episodes,
            watchedEpisodes = state.watchedEpisodes,
            watchProgress = state.watchProgress,
            latestProgress = latestSerProg,
            inWatchlist = inWl,
            lang = lang,
            onSelectSeason = { vm.selectSeason(it) },
            onPlayEpisode = { ep -> vm.playEpisode(seriesDetails, ep) },
            onPlayEpisodeFromStart = { ep -> vm.playEpisode(seriesDetails, ep, startPositionMs = 0L) },
            onResumeLatest = latestSerProg?.let { lp -> { vm.resumeSeriesFromProgress(seriesDetails, lp) } },
            onToggleWatchlist = { vm.toggleWatchlistSeries(seriesDetails) },
            onSearchEpisodeSubtitles = { ep -> vm.openSubtitlesSearch(ep.seasonNumber, ep.episodeNumber) },
            onDismiss = { vm.closeSeriesDetails() }
        )
    }

    // Long-press Channel Context Menu (Catchup / Record / Play / Favorites / External / Custom Groups / Hide)
    val ctxChannel = state.contextMenuChannel
    if (ctxChannel != null) {
        ChannelActionsDialog(
            channel = ctxChannel,
            isFavorite = ctxChannel.uniqueKey in state.favorites,
            isRecordingThisChannel = recState.isRecording && recState.channelKey == ctxChannel.uniqueKey,
            isRecordingAny = recState.isRecording,
            isLocked = ctxChannel.uniqueKey in state.appSettings.lockedChannels,
            customGroups = state.customGroups,
            lang = lang,
            onPlayFullscreen = {
                vm.closeChannelContextMenu()
                vm.playChannel(ctxChannel, goFullscreen = true)
            },
            onOpenCatchup = { vm.openCatchupForChannel(ctxChannel) },
            onToggleRecord = { vm.toggleRecordChannel(ctxChannel) },
            onToggleFavorite = {
                vm.toggleFavorite(ctxChannel)
                vm.closeChannelContextMenu()
            },
            onOpenExternal = { vm.openChannelInExternalPlayer(ctxChannel) },
            onAssignEpg = { vm.openAssignEpgDialog(ctxChannel) },
            onHideChannel = { vm.toggleHideChannel(ctxChannel) },
            onToggleLock = { vm.toggleLockChannel(ctxChannel) },
            onToggleCustomGroup = { gId -> vm.toggleChannelInCustomGroup(gId, ctxChannel) },
            onDismiss = { vm.closeChannelContextMenu() }
        )
    }

    if (state.showServerDialog) {
        ServerEditorDialog(
            existing = state.editingServer,
            lang = lang,
            onDismiss = { vm.closeServerDialog() },
            onSave = { id, name, type, url, user, pass, mac, epg, ua ->
                vm.saveServer(id, name, type, url, user, pass, mac, epg, ua)
            }
        )
    }

    if (state.showSubtitlesDialog) {
        SubtitlesSearchDialog(
            headerContext = state.subtitleHeaderContext,
            loading = state.subtitlesLoading,
            results = state.subtitleResults,
            message = state.subtitleMessage,
            lang = lang,
            onSelect = { vm.loadSubtitle(it) },
            onDismiss = { vm.closeSubtitlesDialog() }
        )
    }

    val assignCh = state.assignEpgChannel
    if (assignCh != null) {
        AssignEpgDialog(
            channel = assignCh,
            searchResults = { q -> vm.epgEngine.searchIndexedChannels(q) },
            lang = lang,
            onAssign = { xmlId, off -> vm.assignManualEpg(assignCh, xmlId, off) },
            onDismiss = { vm.closeAssignEpgDialog() }
        )
    }

    val epgAct = state.epgGridProgramAction
    if (epgAct != null) {
        EpgProgramActionDialog(
            channel = epgAct.first,
            program = epgAct.second,
            lang = lang,
            onSetReminder = { vm.addProgramReminder(epgAct.first, epgAct.second) },
            onScheduleRecording = { vm.scheduleRecording(epgAct.first, epgAct.second) },
            onDismiss = { vm.closeEpgProgramAction() }
        )
    }

    if (state.showCatchupDialog) {
        val catchupCh = state.catchupChannel
        // Opened from a search result: the list begins with what was looked for
        val prefill = when (state.section) {
            MainSection.ARCHIVE -> state.archiveSearchQuery.trim().takeIf { catchupCh != null && catchupCh.uniqueKey in state.archiveSearchEpgHits }
            MainSection.SEARCH -> state.liveSearchQuery.trim().takeIf { catchupCh != null && catchupCh.uniqueKey in state.liveSearchEpgHits }
            else -> null
        }.orEmpty()
        CatchupArchiveDialog(
            channel = catchupCh,
            loading = state.catchupLoading,
            programs = state.catchupPrograms,
            lang = lang,
            initialFilter = prefill,
            onPlayProgram = { ch, prog -> vm.playCatchupProgram(ch, prog) },
            onDismiss = { vm.closeCatchupDialog() }
        )
    }
}
