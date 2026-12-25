package com.chosenplayer.tv.ui

import android.view.KeyEvent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.chosenplayer.tv.AppUiState
import com.chosenplayer.tv.AppViewModel
import com.chosenplayer.tv.BuildConfig
import com.chosenplayer.tv.MainSection
import com.chosenplayer.tv.R
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.player.ActiveRecordingState
import com.chosenplayer.tv.ui.components.TvActionButton
import com.chosenplayer.tv.ui.components.TvFocusCard
import com.chosenplayer.tv.ui.components.TvFocusCardStateful
import com.chosenplayer.tv.ui.components.TvMarqueeText
import com.chosenplayer.tv.ui.components.TvNavRailButton
import com.chosenplayer.tv.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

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

    Box(modifier = Modifier.fillMaxSize().background(if (state.isFullscreen) Color.Black else NavyMain)) {
        // Layer 1: Main TV Workspace (only mounted when NOT fullscreen and splash finished)
        if (!state.isFullscreen && !state.showSplash) {
            val screenWidthDp = LocalConfiguration.current.screenWidthDp
            val isCompactPhone = screenWidthDp < 720

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .background(NavyMain)
            ) {
                val sidebarExpanded = state.sidebarPinned ||
                    sidebarHasFocus ||
                    state.section == MainSection.HOME ||
                    state.section == MainSection.SERVERS
                NavigationSidebar(
                    state = state,
                    recordingsCount = recFiles.size,
                    isRecording = recState.isRecording,
                    compact = isCompactPhone,
                    expanded = sidebarExpanded,
                    onFocusStateChanged = { sidebarHasFocus = it },
                    onTogglePin = { vm.toggleSidebarPinned() },
                    onSelectSection = { vm.setSection(it) }
                )

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TopHeaderStrip(
                        state = state,
                        recState = recState,
                        onStopRecording = { vm.stopRecording() },
                        onOpenThemes = { vm.openThemesDialog() },
                        onToggleLanguage = {
                            vm.setLanguage(if (state.language == "he") "en" else "he")
                        }
                    )

                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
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
                            MainSection.FAVORITES -> FavoritesWorkspace(vm = vm, state = state)
                            MainSection.HISTORY -> HistoryWorkspace(vm = vm, state = state)
                            MainSection.RECORDINGS -> RecordingsWorkspace(vm = vm, recState = recState, files = recFiles, lang = lang)
                            MainSection.SERVERS -> ServersWorkspace(vm = vm, state = state)
                            MainSection.SETTINGS -> SettingsWorkspace(vm = vm, state = state)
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
                val note = pState.errorMessage ?: if (pState.isReconnecting) "Reconnecting..." else null
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (pState.isBuffering) CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(28.dp))
                    if (note != null) {
                        Text(
                            text = Loc.t(note, lang),
                            color = Color.White,
                            fontSize = 13.sp,
                            maxLines = 3,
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

    // Backup & Restore Dialog
    BackupDialogHost(backup = vm.backup, lang = lang)

    // Themes Selector Dialog
    if (state.showThemesDialog) {
        ThemesDialog(
            currentThemeId = state.themeId,
            lang = lang,
            onSelectTheme = { vm.setTheme(it) },
            onDismiss = { vm.closeThemesDialog() }
        )
    }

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
        val prefill = if (state.section == MainSection.ARCHIVE &&
            state.archiveSearchQuery.isNotBlank() &&
            catchupCh != null &&
            state.archiveSearchEpgHits.containsKey(catchupCh.uniqueKey)
        ) state.archiveSearchQuery.trim() else ""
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

@Composable
private fun NavigationSidebar(
    state: AppUiState,
    recordingsCount: Int,
    isRecording: Boolean,
    compact: Boolean,
    expanded: Boolean,
    onFocusStateChanged: (Boolean) -> Unit,
    onTogglePin: () -> Unit,
    onSelectSection: (MainSection) -> Unit
) {
    val lang = state.language
    val onlineCount = state.servers.count { it.connected }
    val activeSrv = state.servers.firstOrNull { it.profile.id == state.activeServerId && it.connected }
        ?: state.servers.firstOrNull { it.connected }
    val radioCount = activeSrv?.radioChannels?.size ?: 0
    val updateBadge = if (state.updateInfo?.hasUpdate == true) "NEW" else null

    var clockText by remember { mutableStateOf(SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())) }
    LaunchedEffect(Unit) {
        val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        while (true) {
            clockText = fmt.format(Date())
            delay(15_000)
        }
    }

    val isCollapsed = !expanded
    val targetWidth = when {
        isCollapsed -> 64.dp
        compact -> 162.dp
        else -> 212.dp
    }
    val animWidth by animateDpAsState(targetValue = targetWidth, label = "sidebarWidth")

    Column(
        modifier = Modifier
            .width(animWidth)
            .fillMaxHeight()
            .background(NavyDeep)
            .border(1.dp, NavyBorder.copy(alpha = 0.75f))
            .onFocusChanged { onFocusStateChanged(it.hasFocus) }
            .padding(horizontal = if (isCollapsed) 6.dp else 10.dp, vertical = 10.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        if (isCollapsed) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Image(
                    painter = painterResource(id = R.drawable.chosen_logo),
                    contentDescription = "Chosen Player",
                    modifier = Modifier.size(30.dp)
                )
                Text(
                    text = clockText,
                    color = TextMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.chosen_logo),
                        contentDescription = "Chosen Player",
                        modifier = Modifier.size(32.dp)
                    )
                    Column {
                        Text(
                            text = "CHOSEN",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Black,
                            letterSpacing = 0.8.sp
                        )
                        Text(
                            text = "v${BuildConfig.VERSION_NAME}",
                            color = RoyalGold,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Text(
                    text = clockText,
                    color = TextSecondary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        TvNavRailButton(
            label = Loc.t("Home", lang),
            icon = Icons.Default.Home,
            selected = state.section == MainSection.HOME,
            collapsed = isCollapsed,
            onClick = { onSelectSection(MainSection.HOME) }
        )
        TvNavRailButton(
            label = Loc.t("Search", lang),
            icon = Icons.Default.Search,
            selected = state.section == MainSection.SEARCH,
            collapsed = isCollapsed,
            onClick = { onSelectSection(MainSection.SEARCH) }
        )
        TvNavRailButton(
            label = Loc.t("Live TV", lang),
            icon = Icons.Default.LiveTv,
            selected = state.section == MainSection.LIVE_TV,
            collapsed = isCollapsed,
            onClick = { onSelectSection(MainSection.LIVE_TV) }
        )
        TvNavRailButton(
            label = Loc.t("EPG Guide", lang),
            icon = Icons.Default.CalendarMonth,
            selected = state.section == MainSection.EPG_GRID,
            collapsed = isCollapsed,
            onClick = { onSelectSection(MainSection.EPG_GRID) }
        )
        TvNavRailButton(
            label = Loc.t("Live Sports", lang),
            icon = Icons.Default.SportsSoccer,
            selected = state.section == MainSection.LIVE_SPORTS,
            collapsed = isCollapsed,
            onClick = { onSelectSection(MainSection.LIVE_SPORTS) }
        )
        val archiveCount = activeSrv?.liveChannels?.count { it.hasArchive && it.uniqueKey !in state.hiddenChannels } ?: 0
        TvNavRailButton(
            label = Loc.t("Archive", lang),
            icon = Icons.Default.Replay,
            selected = state.section == MainSection.ARCHIVE,
            badge = if (archiveCount > 0) archiveCount.toString() else null,
            collapsed = isCollapsed,
            onClick = { onSelectSection(MainSection.ARCHIVE) }
        )
        TvNavRailButton(
            label = Loc.t("VOD", lang),
            icon = Icons.Default.Movie,
            selected = state.section == MainSection.VOD,
            collapsed = isCollapsed,
            onClick = { onSelectSection(MainSection.VOD) }
        )
        TvNavRailButton(
            label = Loc.t("Series", lang),
            icon = Icons.Default.Tv,
            selected = state.section == MainSection.SERIES,
            collapsed = isCollapsed,
            onClick = { onSelectSection(MainSection.SERIES) }
        )
        TvNavRailButton(
            label = Loc.t("Radio", lang),
            icon = Icons.Default.Radio,
            selected = state.section == MainSection.RADIO,
            badge = radioCount.takeIf { it > 0 }?.toString(),
            collapsed = isCollapsed,
            onClick = { onSelectSection(MainSection.RADIO) }
        )
        TvNavRailButton(
            label = Loc.t("Favorites", lang),
            icon = Icons.Default.Star,
            selected = state.section == MainSection.FAVORITES,
            badge = state.favorites.size.takeIf { it > 0 }?.toString(),
            collapsed = isCollapsed,
            onClick = { onSelectSection(MainSection.FAVORITES) }
        )
        TvNavRailButton(
            label = Loc.t("History", lang),
            icon = Icons.Default.History,
            selected = state.section == MainSection.HISTORY,
            badge = state.recentChannelKeys.size.takeIf { it > 0 }?.toString(),
            collapsed = isCollapsed,
            onClick = { onSelectSection(MainSection.HISTORY) }
        )
        TvNavRailButton(
            label = Loc.t("Recordings", lang),
            icon = Icons.Default.FiberManualRecord,
            selected = state.section == MainSection.RECORDINGS,
            badge = if (isRecording) "REC" else recordingsCount.takeIf { it > 0 }?.toString(),
            collapsed = isCollapsed,
            onClick = { onSelectSection(MainSection.RECORDINGS) }
        )
        TvNavRailButton(
            label = Loc.t("Servers", lang),
            icon = Icons.Default.Dns,
            selected = state.section == MainSection.SERVERS,
            badge = "$onlineCount/${state.servers.size}",
            collapsed = isCollapsed,
            onClick = { onSelectSection(MainSection.SERVERS) }
        )

        Spacer(modifier = Modifier.height(6.dp))
        HorizontalDivider(color = NavyBorder.copy(alpha = 0.7f))
        Spacer(modifier = Modifier.height(4.dp))

        TvNavRailButton(
            label = if (state.sidebarPinned) Loc.t("Pinned", lang) else Loc.t("Pin Sidebar", lang),
            icon = Icons.Default.PushPin,
            selected = state.sidebarPinned,
            collapsed = isCollapsed,
            onClick = onTogglePin
        )
        TvNavRailButton(
            label = Loc.t("Settings", lang),
            icon = Icons.Default.Settings,
            selected = state.section == MainSection.SETTINGS,
            badge = updateBadge,
            collapsed = isCollapsed,
            onClick = { onSelectSection(MainSection.SETTINGS) }
        )
    }
}

@Composable
private fun TopHeaderStrip(
    state: AppUiState,
    recState: ActiveRecordingState,
    onStopRecording: () -> Unit,
    onOpenThemes: () -> Unit,
    onToggleLanguage: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(NavyPanel, RoundedCornerShape(12.dp))
            .border(1.dp, NavyBorder.copy(alpha = 0.85f), RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f)
        ) {
            Text(
                text = state.epgStatus,
                color = TurqBright,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (state.statusBanner.isNotBlank()) {
                Text(
                    text = "·  ${state.statusBanner}",
                    color = TextSecondary,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (recState.isRecording) {
                val mb = String.format(Locale.US, "%.1f MB", recState.bytesWritten / (1024.0 * 1024.0))
                TvActionButton(
                    text = "● REC $mb",
                    accentColor = DangerRed,
                    onClick = onStopRecording
                )
            }
            TvActionButton(
                text = Loc.t("Themes", state.language),
                icon = Icons.Default.Palette,
                accentColor = NavySurface,
                onClick = onOpenThemes
            )
            TvActionButton(
                text = if (state.language == "he") "🌐 עברית" else "🌐 English",
                accentColor = NavySurface,
                onClick = onToggleLanguage
            )
        }
    }
}

// ==================== 0A. CINEMATIC HOME HUB WORKSPACE (v2.2) ====================

private val CLEAN_YEAR_REGEX = Regex("\\b((?:19|20)\\d{2})\\b")

private fun formatCleanYear(raw: String): String {
    if (raw.isBlank()) return ""
    return CLEAN_YEAR_REGEX.find(raw)?.groupValues?.getOrNull(1).orEmpty()
}

private fun formatCleanRating(raw: String): String {
    val s = raw.trim()
    if (s.isEmpty() || s.equals("N/A", true) || s == "0" || s == "0.0") return ""
    val num = s.toDoubleOrNull()
    if (num != null) {
        if (num <= 0.0 || num > 10.0) return ""
        return String.format(Locale.US, "%.1f", num)
    }
    return if (s.length <= 4) s else ""
}

@Composable
private fun HomeWorkspace(
    vm: AppViewModel,
    state: AppUiState
) {
    val lang = state.language
    val connectedServers = state.servers.filter { it.connected }
    val totalChannels = connectedServers.sumOf { it.liveChannels.size }
    val allChannelsByKey = remember(state.servers) {
        val map = LinkedHashMap<String, Pair<RuntimeServerState, ChannelItem>>()
        state.servers.filter { it.connected }.forEach { srv ->
            srv.liveChannels.forEach { ch ->
                if (!map.containsKey(ch.uniqueKey)) map[ch.uniqueKey] = srv to ch
            }
        }
        map
    }
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }

    val continueItems = remember(state.watchProgress) {
        state.watchProgress.values
            .filter { it.positionMs > 15_000L && it.progressFraction < 0.90f }
            .sortedByDescending { it.updatedAtMs }
            .take(12)
    }
    val recentChannels = remember(state.recentChannelKeys, allChannelsByKey) {
        state.recentChannelKeys.mapNotNull { allChannelsByKey[it] }.take(14)
    }
    val favChannels = remember(state.favorites, allChannelsByKey) {
        state.favorites.mapNotNull { allChannelsByKey[it] }.take(14)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(bottom = 20.dp)
    ) {
        item(key = "home_hero") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.horizontalGradient(listOf(NavySurface, NavyPanel, NavyDeep)),
                        RoundedCornerShape(18.dp)
                    )
                    .border(1.5.dp, RoyalGold.copy(alpha = 0.55f), RoundedCornerShape(18.dp))
                    .padding(horizontal = 22.dp, vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                Image(
                    painter = painterResource(id = R.drawable.chosen_logo),
                    contentDescription = "Chosen Player",
                    modifier = Modifier.size(72.dp)
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "CHOSEN PLAYER  ·  ${Loc.t("Your Cinema Hub", lang)}",
                        color = Color.White,
                        fontSize = 21.sp,
                        fontWeight = FontWeight.Black
                    )
                    Text(
                        text = if (connectedServers.isNotEmpty()) {
                            "${connectedServers.size}/${state.servers.size} ${Loc.t("Online", lang)}  ·  $totalChannels ${Loc.t("Channels", lang)}  ·  ${state.epgStatus}"
                        } else {
                            Loc.t("Connect a server to populate your library", lang)
                        },
                        color = RoyalGoldLight,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(
                        modifier = Modifier.padding(top = 6.dp).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (connectedServers.isNotEmpty()) {
                            TvActionButton(
                                text = Loc.t("Resume Last", lang),
                                icon = Icons.Default.PlayArrow,
                                accentColor = RoyalGold,
                                contentColor = NavyDeep,
                                onClick = { vm.resumeLastRecentChannel() }
                            )
                            TvActionButton(
                                text = Loc.t("Live TV", lang),
                                icon = Icons.Default.LiveTv,
                                accentColor = TurqAccent,
                                onClick = { vm.setSection(MainSection.LIVE_TV) }
                            )
                        } else if (state.servers.isNotEmpty()) {
                            TvActionButton(
                                text = Loc.t("Connect All", lang),
                                icon = Icons.Default.Link,
                                accentColor = RoyalGold,
                                contentColor = NavyDeep,
                                onClick = { vm.connectAllServers() }
                            )
                        }
                        TvActionButton(
                            text = Loc.t("Add via Phone QR", lang),
                            icon = Icons.Default.QrCode2,
                            accentColor = NavySurface,
                            onClick = { vm.openQrPairingDialog() }
                        )
                        TvActionButton(
                            text = Loc.t("Servers", lang),
                            icon = Icons.Default.Dns,
                            accentColor = NavySurface,
                            onClick = { vm.setSection(MainSection.SERVERS) }
                        )
                    }
                }
            }
        }

        if (continueItems.isNotEmpty()) {
            item(key = "home_cw") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "▶ ${Loc.t("Continue Watching", lang)}",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        itemsIndexed(continueItems, key = { idx, e -> "hcw_${idx}_${e.mediaKey}" }) { _, entry ->
                            TvFocusCard(
                                onClick = { vm.resumeFromEntry(entry) },
                                modifier = Modifier.width(228.dp)
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = if (entry.mediaType == "episode") "📺 ${Loc.t("Series", lang)}" else "🎬 ${Loc.t("VOD", lang)}",
                                        color = RoyalGoldLight,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.ExtraBold
                                    )
                                    Text(
                                        text = entry.title,
                                        color = Color.White,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (entry.mediaType == "episode") {
                                        Text(entry.subtitle, color = TextSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    LinearProgressIndicator(
                                        progress = { entry.progressFraction },
                                        color = RoyalGold,
                                        trackColor = NavyDeep,
                                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(3.dp))
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (recentChannels.isNotEmpty()) {
            item(key = "home_recent") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "🕒 ${Loc.t("Recent Channels", lang)}",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        itemsIndexed(recentChannels, key = { idx, p -> "hrec_${idx}_${p.second.uniqueKey}" }) { _, (srv, ch) ->
                            val epg = remember(ch.uniqueKey, state.epgRevision) {
                                vm.epgEngine.resolve(srv.profile.epgOffsetMinutes, ch)
                            }
                            val nowCheck = System.currentTimeMillis()
                            val nowProg = epg.programs.firstOrNull { it.isLiveAt(nowCheck) }
                            TvFocusCard(
                                onClick = {
                                    vm.setSection(MainSection.LIVE_TV)
                                    vm.playChannel(ch, goFullscreen = false)
                                },
                                modifier = Modifier.width(235.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    if (ch.logoUrl.isNotBlank()) {
                                        AsyncImage(
                                            model = ch.logoUrl,
                                            contentDescription = null,
                                            contentScale = ContentScale.Fit,
                                            modifier = Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)).background(NavyDeep)
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(ch.name, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            text = nowProg?.let { "${timeFmt.format(Date(it.startUtcMs))} · ${it.title}" } ?: srv.profile.name,
                                            color = TurqBright,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (favChannels.isNotEmpty()) {
            item(key = "home_favs") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "★ ${Loc.t("Favorite Channels", lang)}",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        itemsIndexed(favChannels, key = { idx, p -> "hfav_${idx}_${p.second.uniqueKey}" }) { _, (srv, ch) ->
                            val epg = remember(ch.uniqueKey, state.epgRevision) {
                                vm.epgEngine.resolve(srv.profile.epgOffsetMinutes, ch)
                            }
                            val nowCheck = System.currentTimeMillis()
                            val nowProg = epg.programs.firstOrNull { it.isLiveAt(nowCheck) }
                            TvFocusCard(
                                onClick = {
                                    vm.setSection(MainSection.LIVE_TV)
                                    vm.playChannel(ch, goFullscreen = false)
                                },
                                modifier = Modifier.width(235.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    if (ch.logoUrl.isNotBlank()) {
                                        AsyncImage(
                                            model = ch.logoUrl,
                                            contentDescription = null,
                                            contentScale = ContentScale.Fit,
                                            modifier = Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)).background(NavyDeep)
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text("★ ${ch.name}", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            text = nowProg?.title ?: ch.categoryName.ifBlank { srv.profile.name },
                                            color = RoyalGoldLight,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (state.watchlist.isNotEmpty()) {
            item(key = "home_watchlist") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "🔖 ${Loc.t("Watchlist", lang)}",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        itemsIndexed(state.watchlist.take(14), key = { idx, w -> "hwl_${idx}_${w.mediaKey}" }) { _, wl ->
                            TvFocusCard(
                                onClick = {
                                    if (wl.mediaType == "series") vm.openWatchlistSeries(wl)
                                    else vm.openWatchlistVod(wl)
                                },
                                modifier = Modifier.width(210.dp)
                            ) {
                                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = if (wl.mediaType == "series") "📺 ${Loc.t("Series", lang)}" else "🎬 ${Loc.t("VOD", lang)}",
                                        color = TurqBright,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(wl.title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ==================== 0. DEDICATED SEARCH WORKSPACE (CHANNELS + EPG, LIKE LIVE SPORTS) ====================

@Composable
private fun SearchWorkspace(
    vm: AppViewModel,
    state: AppUiState,
    recState: ActiveRecordingState
) {
    val lang = state.language
    val connectedServers = state.servers.filter { it.connected }
    if (connectedServers.isEmpty()) {
        EmptyStatePrompt(
            message = if (state.servers.isEmpty()) Loc.t("No servers configured", lang) else Loc.t("Connect a server first", lang),
            buttonText = Loc.t("Servers", lang),
            onClick = { vm.setSection(MainSection.SERVERS) }
        )
        return
    }

    val activeServer = connectedServers.firstOrNull { it.profile.id == state.activeServerId } ?: connectedServers.first()
    val hasQuery = state.liveSearchQuery.trim().isNotEmpty()
    val results = remember(state.activeServerId, state.liveSearchQuery, state.liveSearchEpgHits, activeServer.liveChannels, state.hiddenChannels, state.hiddenCategories, state.customGroups) {
        if (hasQuery) vm.getDisplayedLiveChannels() else emptyList()
    }
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val dateTimeFmt = remember { SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()) }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Top Row: Server Switcher (if >1) + Search Field + Clear Button
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (connectedServers.size > 1) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(connectedServers, key = { idx, s -> "srchsrv_${idx}_${s.profile.id}" }) { _, srv ->
                        TvActionButton(
                            text = srv.profile.name,
                            accentColor = if (srv.profile.id == activeServer.profile.id) TurqAccent else NavySurface,
                            onClick = { vm.selectActiveServer(srv.profile.id) }
                        )
                    }
                }
            }

            OutlinedTextField(
                value = state.liveSearchQuery,
                onValueChange = { vm.setLiveSearch(it) },
                placeholder = { Text(Loc.t("Search channels & EPG (e.g. Boston)...", lang), color = TextMuted, fontSize = 13.sp) },
                leadingIcon = {
                    if (state.liveSearchingEpg) {
                        CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Default.Search, contentDescription = null, tint = TurqBright)
                    }
                },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = RoyalGold,
                    unfocusedBorderColor = NavyBorder,
                    focusedContainerColor = NavySurface,
                    unfocusedContainerColor = NavyPanel,
                    focusedTextColor = Color.White,
                    unfocusedTextColor = TextPrimary,
                    cursorColor = RoyalGold
                ),
                modifier = Modifier.weight(1f).height(54.dp)
            )

            if (state.liveSearchQuery.isNotEmpty()) {
                TvActionButton(
                    text = Loc.t("Clear", lang),
                    icon = Icons.Default.Close,
                    accentColor = NavySurface,
                    onClick = { vm.setLiveSearch("") }
                )
            }
        }

        // Status strip showing result count & remote tip
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (!hasQuery) Loc.t("Type a channel, team, or program name to search", lang)
                else "${results.size} ${Loc.t("Channels", lang)} · ${Loc.t("Searching channels & EPG", lang)}",
                color = RoyalGoldLight,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            if (results.isNotEmpty()) {
                Text(
                    text = Loc.t("Press Down after closing keyboard to browse results", lang),
                    color = TurqBright,
                    fontSize = 12.sp
                )
            }
        }

        // Full-width Results List directly underneath (no categories pane, just like Live Sports!)
        if (!hasQuery) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.Search, contentDescription = null, tint = TurqBright.copy(alpha = 0.65f), modifier = Modifier.size(54.dp))
                    Text(
                        text = Loc.t("Type a channel, team, or program name to search", lang),
                        color = TextSecondary,
                        fontSize = 15.sp
                    )
                }
            }
        } else if (results.isEmpty() && !state.liveSearchingEpg) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(Loc.t("No channels found", lang), color = TextMuted, fontSize = 15.sp)
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(results, key = { idx, ch -> "srch_${idx}_${ch.uniqueKey}" }) { _, ch ->
                    val isFav = ch.uniqueKey in state.favorites
                    val isRec = recState.isRecording && recState.channelKey == ch.uniqueKey
                    val epg = remember(ch.uniqueKey, state.epgRevision) {
                        vm.epgEngine.resolve(activeServer.profile.epgOffsetMinutes, ch)
                    }
                    val nowCheck = System.currentTimeMillis()
                    val nowProg = epg.programs.firstOrNull { it.isLiveAt(nowCheck) }
                    val epgHit = state.liveSearchEpgHits[ch.uniqueKey]

                    TvFocusCardStateful(
                        onClick = { vm.playChannel(ch, goFullscreen = true) },
                        onLongClick = { vm.openChannelContextMenu(ch) },
                        modifier = Modifier.fillMaxWidth()
                    ) { focused ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (ch.logoUrl.isNotBlank()) {
                                AsyncImage(
                                    model = ch.logoUrl,
                                    contentDescription = null,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(NavyDeep)
                                )
                            } else {
                                Icon(Icons.Default.LiveTv, contentDescription = null, tint = TurqBright, modifier = Modifier.size(28.dp))
                            }

                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    TvMarqueeText(
                                        text = ch.name,
                                        isFocused = focused,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 15.sp,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (isRec) Text("● REC", color = DangerRed, fontSize = 12.sp, fontWeight = FontWeight.Black)
                                    if (ch.hasArchive) Text("↺", color = TurqBright, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
                                    if (isFav) Text("★", color = RoyalGold, fontSize = 13.sp)
                                }
                                if (ch.categoryName.isNotBlank()) {
                                    Text(
                                        text = ch.categoryName,
                                        color = TextMuted,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            Column(modifier = Modifier.weight(1.45f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                if (epgHit != null) {
                                    val isHitLive = epgHit.isLiveAt(nowCheck)
                                    val isHitFuture = epgHit.startUtcMs > nowCheck
                                    val badge = when {
                                        isHitLive -> "● LIVE ${timeFmt.format(Date(epgHit.startUtcMs))}–${timeFmt.format(Date(epgHit.endUtcMs))}"
                                        isHitFuture -> "🕒 ${dateTimeFmt.format(Date(epgHit.startUtcMs))}"
                                        else -> "↺ ${Loc.t("Aired", lang)} ${dateTimeFmt.format(Date(epgHit.startUtcMs))}"
                                    }
                                    TvMarqueeText(
                                        text = epgHit.title,
                                        isFocused = focused,
                                        color = if (isHitLive) RoyalGoldLight else TurqBright,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 14.sp
                                    )
                                    Text(badge, color = TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                    if (isHitLive) {
                                        LinearProgressIndicator(
                                            progress = { epgHit.progressAt(nowCheck) },
                                            color = RoyalGold,
                                            trackColor = NavyDeep,
                                            modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(3.dp))
                                        )
                                    }
                                } else if (nowProg != null) {
                                    TvMarqueeText(
                                        text = "● ${nowProg.title}",
                                        isFocused = focused,
                                        color = TurqBright,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp
                                    )
                                    Text(
                                        text = "${timeFmt.format(Date(nowProg.startUtcMs))} – ${timeFmt.format(Date(nowProg.endUtcMs))}",
                                        color = RoyalGoldLight,
                                        fontSize = 12.sp
                                    )
                                } else {
                                    Text(Loc.t("No guide data", lang), color = TextMuted, fontSize = 13.sp)
                                }
                            }

                            Icon(Icons.Default.PlayArrow, contentDescription = null, tint = RoyalGold)
                        }
                    }
                }
            }
        }
    }
}

// ==================== 1. LIVE TV WORKSPACE (FIX #2 INSTANT CATEGORY FOCUS + FIX #5 MARQUEE) ====================

@Composable
private fun LiveTvWorkspace(
    vm: AppViewModel,
    state: AppUiState,
    recState: ActiveRecordingState,
    isCompact: Boolean,
    catListState: LazyListState,
    channelListState: LazyListState,
    onPreviewBoundsChanged: (Rect?) -> Unit
) {
    val lang = state.language
    val connectedServers = state.servers.filter { it.connected }
    if (connectedServers.isEmpty()) {
        LaunchedEffect(Unit) { onPreviewBoundsChanged(null) }
        if (state.autoConnectingOnStartup || state.servers.any { it.busy }) {
            val busySrv = state.servers.firstOrNull { it.busy }
            val prog = (busySrv?.connectProgress ?: 0.15f).coerceIn(0.05f, 1.0f)
            val pct = (prog * 100).toInt()
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(
                    modifier = Modifier
                        .widthIn(min = 340.dp, max = 500.dp)
                        .background(NavyPanel, RoundedCornerShape(16.dp))
                        .border(1.5.dp, RoyalGold.copy(alpha = 0.65f), RoundedCornerShape(16.dp))
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(28.dp), strokeWidth = 3.dp)
                        Text(
                            text = "${busySrv?.profile?.name ?: Loc.t("Loading server...", lang)}  ·  $pct%",
                            color = Color.White,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                    LinearProgressIndicator(
                        progress = { prog },
                        color = RoyalGold,
                        trackColor = NavyDeep,
                        modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp))
                    )
                    Text(
                        text = busySrv?.statusText?.ifBlank { state.statusBanner }?.let { Loc.t(it, lang) } ?: Loc.t("Connecting...", lang),
                        color = TurqBright,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        } else {
            EmptyStatePrompt(
                message = if (state.servers.isEmpty()) Loc.t("No servers configured", lang) else Loc.t("Connect a server first", lang),
                buttonText = Loc.t("Servers", lang),
                onClick = { vm.setSection(MainSection.SERVERS) }
            )
        }
        return
    }

    val activeServer = connectedServers.firstOrNull { it.profile.id == state.activeServerId } ?: connectedServers.first()
    val channels = remember(state.activeServerId, state.selectedCategoryId, state.liveSearchQuery, state.liveSearchEpgHits, activeServer.liveChannels, state.hiddenChannels, state.hiddenCategories, state.customGroups) {
        vm.getDisplayedLiveChannels()
    }
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val dateTimeFmt = remember { SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()) }

    val selectedChannelFocus = remember { FocusRequester() }

    LaunchedEffect(state.fullscreenExitNonce) {
        if (state.fullscreenExitNonce > 0 && channels.isNotEmpty()) {
            val targetIdx = state.selectedChannel?.let { sel ->
                channels.indexOfFirst { it.uniqueKey == sel.uniqueKey }
            }?.takeIf { it >= 0 } ?: 0
            channelListState.scrollToItem(targetIdx)
            delay(80)
            runCatching { selectedChannelFocus.requestFocus() }
        }
    }

    LaunchedEffect(state.categorySwitchNonce) {
        if (state.categorySwitchNonce > 0) {
            channelListState.scrollToItem(0)
        }
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (connectedServers.size > 1) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f, fill = false)
                ) {
                    itemsIndexed(connectedServers, key = { idx, s -> "${idx}_${s.profile.id}" }) { _, srv ->
                        TvActionButton(
                            text = srv.profile.name,
                            accentColor = if (srv.profile.id == activeServer.profile.id) TurqAccent else NavySurface,
                            onClick = { vm.selectActiveServer(srv.profile.id) }
                        )
                    }
                }
            } else {
                Spacer(modifier = Modifier.weight(1f))
            }
            if (state.liveSearchQuery.isNotEmpty()) {
                Text(
                    text = "🔍 \"${state.liveSearchQuery.trim()}\" (${channels.size})",
                    color = RoyalGoldLight,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!isCompact) {
                if (state.liveWideEpgMode) {
                    TvActionButton(text = "‹", accentColor = NavySurface, onClick = { vm.shiftInlineEpgHours(-1) })
                    TvActionButton(text = Loc.t("Now", lang), accentColor = NavySurface, onClick = { vm.resetInlineEpgHours() })
                    TvActionButton(text = "›", accentColor = NavySurface, onClick = { vm.shiftInlineEpgHours(1) })
                }
                TvActionButton(
                    text = if (state.liveWideEpgMode) Loc.t("Classic View", lang) else Loc.t("4.5h EPG", lang),
                    icon = if (state.liveWideEpgMode) Icons.Default.ViewList else Icons.Default.GridView,
                    accentColor = if (state.liveWideEpgMode) NavySurface else TurqAccent,
                    onClick = { vm.toggleLiveWideEpgMode() }
                )
            }
        }

        if (!isCompact && state.liveWideEpgMode) {
            VesperLiveTvWideWorkspace(
                vm = vm,
                state = state,
                activeServer = activeServer,
                channels = channels,
                recState = recState,
                catListState = catListState,
                channelListState = channelListState,
                selectedChannelFocus = selectedChannelFocus,
                onPreviewBoundsChanged = onPreviewBoundsChanged
            )
            return@Column
        }

        Row(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Left Categories Column — Instant preview on focus + Wrap-Around D-Pad scrolling (top <-> bottom)
            if (!isCompact) {
                val visibleLiveCats = activeServer.liveCategories.filter { "${activeServer.profile.id}|${it.id}" !in state.hiddenCategories }
                val totalCatRows = 2 + state.customGroups.size + visibleLiveCats.size
                val lastCatLazyIdx = (totalCatRows - 1).coerceAtLeast(0)
                val catScope = rememberCoroutineScope()
                val firstCatFocus = remember { FocusRequester() }
                val lastCatFocus = remember { FocusRequester() }
                var catWrapTarget by remember { mutableStateOf<String?>(null) }

                LaunchedEffect(catWrapTarget, totalCatRows) {
                    val target = catWrapTarget ?: return@LaunchedEffect
                    val req = if (target == "first") firstCatFocus else lastCatFocus
                    repeat(6) {
                        delay(35)
                        if (runCatching { req.requestFocus(); true }.getOrDefault(false)) {
                            catWrapTarget = null
                            return@LaunchedEffect
                        }
                    }
                    catWrapTarget = null
                }

                fun wrapCatUpMod(): Modifier = Modifier
                    .focusRequester(firstCatFocus)
                    .onPreviewKeyEvent { ev ->
                        if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_UP && totalCatRows > 1) {
                            catWrapTarget = "last"
                            catScope.launch { catListState.scrollToItem(lastCatLazyIdx) }
                            true
                        } else false
                    }

                fun wrapCatDownMod(): Modifier = Modifier
                    .focusRequester(lastCatFocus)
                    .onPreviewKeyEvent { ev ->
                        if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_DOWN && totalCatRows > 1) {
                            catWrapTarget = "first"
                            catScope.launch { catListState.scrollToItem(0) }
                            true
                        } else false
                    }

                LazyColumn(
                    state = catListState,
                    modifier = Modifier
                        .width(190.dp)
                        .fillMaxHeight()
                        .background(NavyPanel, RoundedCornerShape(12.dp))
                        .border(1.dp, NavyBorder.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    item(key = "cat_manage") {
                        TvActionButton(
                            text = Loc.t("Manage Groups", lang),
                            icon = Icons.Default.Tune,
                            accentColor = NavySurface,
                            modifier = Modifier.fillMaxWidth().then(wrapCatUpMod()),
                            onClick = { vm.openManageGroupsDialog() }
                        )
                    }
                    item(key = "cat_all") {
                        val isLastCat = state.customGroups.isEmpty() && visibleLiveCats.isEmpty()
                        TvFocusCardStateful(
                            onClick = { vm.selectCategory("*") },
                            onFocused = { vm.onCategoryFocused("*") },
                            selected = state.selectedCategoryId == "*" && state.liveSearchQuery.isBlank(),
                            modifier = Modifier.fillMaxWidth().then(if (isLastCat) wrapCatDownMod() else Modifier)
                        ) { focused ->
                            TvMarqueeText(
                                text = "${Loc.t("All Categories", lang)} (${activeServer.liveChannels.size})",
                                isFocused = focused,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
                            )
                        }
                    }
                    itemsIndexed(state.customGroups, key = { idx, g -> "cg_${idx}_${g.id}" }) { idx, grp ->
                        val cid = "custom:${grp.id}"
                        val isLastCat = visibleLiveCats.isEmpty() && idx == state.customGroups.lastIndex
                        TvFocusCardStateful(
                            onClick = { vm.selectCategory(cid) },
                            onFocused = { vm.onCategoryFocused(cid) },
                            selected = state.selectedCategoryId == cid && state.liveSearchQuery.isBlank(),
                            modifier = Modifier.fillMaxWidth().then(if (isLastCat) wrapCatDownMod() else Modifier)
                        ) { focused ->
                            TvMarqueeText(
                                text = "★ ${grp.name} (${grp.channelKeys.size})",
                                isFocused = focused,
                                color = RoyalGoldLight,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
                            )
                        }
                    }
                    itemsIndexed(visibleLiveCats, key = { idx, c -> "${idx}_${c.id}" }) { idx, cat ->
                        val isLastCat = idx == visibleLiveCats.lastIndex
                        TvFocusCardStateful(
                            onClick = { vm.selectCategory(cat.id) },
                            onFocused = { vm.onCategoryFocused(cat.id) },
                            selected = state.selectedCategoryId == cat.id && state.liveSearchQuery.isBlank(),
                            modifier = Modifier.fillMaxWidth().then(if (isLastCat) wrapCatDownMod() else Modifier)
                        ) { focused ->
                            TvMarqueeText(
                                text = cat.name,
                                isFocused = focused,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
                            )
                        }
                    }
                }
            }

            // Center Channels List — Fix #5: Marquee scrolling on long channel names when focused!
            Column(
                modifier = Modifier
                    .weight(1.0f)
                    .fillMaxHeight()
                    .background(NavyPanel, RoundedCornerShape(12.dp))
                    .border(1.dp, NavyBorder.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${channels.size} ${Loc.t("Channels", lang)}",
                        color = RoyalGoldLight,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (state.liveSearchingEpg) {
                            CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(11.dp), strokeWidth = 1.6.dp)
                        }
                        Text(
                            text = if (state.liveSearchQuery.isNotBlank()) Loc.t("Searching channels & EPG", lang)
                            else Loc.t("Long-press OK for Catchup & Record", lang),
                            color = TurqBright,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (channels.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (state.liveCategoryLoading) {
                            CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(28.dp))
                        } else {
                            Text(Loc.t("No channels found", lang), color = TextMuted)
                        }
                    }
                } else {
                    val targetFocusKey = state.selectedChannel?.uniqueKey ?: channels.first().uniqueKey
                    val chScope = rememberCoroutineScope()
                    val firstChFocus = remember { FocusRequester() }
                    val lastChFocus = remember { FocusRequester() }
                    var chWrapTarget by remember { mutableStateOf<String?>(null) }

                    LaunchedEffect(chWrapTarget, channels.size) {
                        val target = chWrapTarget ?: return@LaunchedEffect
                        val req = if (target == "first") firstChFocus else lastChFocus
                        repeat(6) {
                            delay(35)
                            if (runCatching { req.requestFocus(); true }.getOrDefault(false)) {
                                chWrapTarget = null
                                return@LaunchedEffect
                            }
                        }
                        chWrapTarget = null
                    }

                    LazyColumn(
                        state = channelListState,
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        itemsIndexed(channels, key = { idx, ch -> "${idx}_${ch.uniqueKey}" }) { idx, ch ->
                            val isSelected = state.selectedChannel?.uniqueKey == ch.uniqueKey
                            val isPreviewing = state.previewingChannelKey == ch.uniqueKey
                            val isFav = ch.uniqueKey in state.favorites
                            val isRec = recState.isRecording && recState.channelKey == ch.uniqueKey
                            val epg = remember(ch.uniqueKey, state.epgRevision) {
                                vm.epgEngine.resolve(activeServer.profile.epgOffsetMinutes, ch)
                            }
                            val nowCheck = System.currentTimeMillis()
                            val nowProg = epg.programs.firstOrNull { it.isLiveAt(nowCheck) }

                            var cardModifier: Modifier = Modifier.fillMaxWidth()
                            if (ch.uniqueKey == targetFocusKey) {
                                cardModifier = cardModifier.focusRequester(selectedChannelFocus)
                            }
                            if (idx == 0) {
                                cardModifier = cardModifier
                                    .focusRequester(firstChFocus)
                                    .onPreviewKeyEvent { ev ->
                                        if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_UP && channels.size > 1) {
                                            vm.onChannelFocused(channels.last())
                                            chWrapTarget = "last"
                                            chScope.launch { channelListState.scrollToItem(channels.lastIndex) }
                                            true
                                        } else false
                                    }
                            }
                            if (idx == channels.lastIndex) {
                                cardModifier = cardModifier
                                    .focusRequester(lastChFocus)
                                    .onPreviewKeyEvent { ev ->
                                        if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_DOWN && channels.size > 1) {
                                            vm.onChannelFocused(channels.first())
                                            chWrapTarget = "first"
                                            chScope.launch { channelListState.scrollToItem(0) }
                                            true
                                        } else false
                                    }
                            }

                            TvFocusCardStateful(
                                onClick = { vm.onChannelClickedInLiveList(ch, isCompact) },
                                onLongClick = { vm.openChannelContextMenu(ch) },
                                onFocused = { vm.onChannelFocused(ch) },
                                selected = isPreviewing || isSelected,
                                modifier = cardModifier
                            ) { focused ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    if (ch.logoUrl.isNotBlank()) {
                                        AsyncImage(
                                            model = ch.logoUrl,
                                            contentDescription = null,
                                            contentScale = ContentScale.Fit,
                                            modifier = Modifier
                                                .size(34.dp)
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(NavyDeep)
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            if (isPreviewing) {
                                                Text("▶", color = RoyalGold, fontSize = 13.sp, fontWeight = FontWeight.Black)
                                            }
                                            TvMarqueeText(
                                                text = ch.name,
                                                isFocused = focused,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                            if (isRec) {
                                                Text("● REC", color = DangerRed, fontSize = 12.sp, fontWeight = FontWeight.Black)
                                            }
                                            if (ch.hasArchive) {
                                                Text("↺", color = TurqBright, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
                                            }
                                            if (isFav) {
                                                Text("★", color = RoyalGold, fontSize = 13.sp)
                                            }
                                        }
                                        val searchEpgHit = if (state.liveSearchQuery.isNotBlank()) state.liveSearchEpgHits[ch.uniqueKey] else null
                                        if (searchEpgHit != null) {
                                            val isHitLive = searchEpgHit.isLiveAt(nowCheck)
                                            val isHitFuture = searchEpgHit.startUtcMs > nowCheck
                                            val badgePrefix = when {
                                                isHitLive -> "● LIVE ${timeFmt.format(Date(searchEpgHit.startUtcMs))}"
                                                isHitFuture -> "🕒 ${dateTimeFmt.format(Date(searchEpgHit.startUtcMs))}"
                                                else -> "↺ ${Loc.t("Aired", lang)} ${dateTimeFmt.format(Date(searchEpgHit.startUtcMs))}"
                                            }
                                            Text(
                                                text = "$badgePrefix · ${searchEpgHit.title}",
                                                color = if (isHitLive) RoyalGoldLight else TurqBright,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (isHitLive) {
                                                LinearProgressIndicator(
                                                    progress = { searchEpgHit.progressAt(nowCheck) },
                                                    color = RoyalGold,
                                                    trackColor = NavyDeep,
                                                    modifier = Modifier.fillMaxWidth().height(3.dp)
                                                )
                                            }
                                        } else if (nowProg != null) {
                                            Text(
                                                text = "${timeFmt.format(Date(nowProg.startUtcMs))} · ${nowProg.title}",
                                                color = TurqBright,
                                                fontSize = 13.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            LinearProgressIndicator(
                                                progress = { nowProg.progressAt(nowCheck) },
                                                color = RoyalGold,
                                                trackColor = NavyDeep,
                                                modifier = Modifier.fillMaxWidth().height(3.dp)
                                            )
                                        } else {
                                            Text(
                                                text = ch.categoryName.ifBlank { Loc.t("No guide data", lang) },
                                                color = TextMuted,
                                                fontSize = 12.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Right Pane: Mini-Preview Slot + D-Pad Focusable & Scrollable Bottom-Right EPG Box
            if (!isCompact) {
                val sel = state.selectedChannel ?: channels.firstOrNull()
                val selEpg = remember(sel?.uniqueKey, state.epgRevision) {
                    sel?.let { vm.epgEngine.resolve(activeServer.profile.epgOffsetMinutes, it) }
                }
                val checkMs = System.currentTimeMillis()
                val curProg = selEpg?.programs?.firstOrNull { it.isLiveAt(checkMs) }
                val upcomingProgs = selEpg?.programs?.filter { it.startUtcMs > checkMs }?.take(3) ?: emptyList()

                val epgScrollState = rememberScrollState()
                val epgScope = rememberCoroutineScope()
                var epgFocused by remember { mutableStateOf(false) }

                LaunchedEffect(sel?.uniqueKey) {
                    epgScrollState.scrollTo(0)
                }

                Column(
                    modifier = Modifier
                        .weight(1.22f)
                        .fillMaxHeight()
                        .background(NavyPanel, RoundedCornerShape(12.dp))
                        .border(1.dp, NavyBorder.copy(alpha = 0.75f), RoundedCornerShape(12.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.Black)
                            .border(1.5.dp, RoyalGold.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                            .onGloballyPositioned { coords ->
                                onPreviewBoundsChanged(coords.boundsInRoot())
                            }
                    )

                    if (sel != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = sel.name,
                                color = Color.White,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            TvActionButton(
                                text = Loc.t("Watch Fullscreen", lang),
                                icon = Icons.Default.Fullscreen,
                                accentColor = RoyalGold,
                                contentColor = NavyDeep,
                                onClick = {
                                    if (state.previewingChannelKey == sel.uniqueKey) vm.setFullscreen(true)
                                    else vm.playChannel(sel, goFullscreen = true)
                                }
                            )
                            TvActionButton(
                                text = "↺",
                                accentColor = if (sel.hasArchive) TurqAccent else NavySurface,
                                onClick = { vm.openCatchupForChannel(sel) }
                            )
                            val isRecSel = recState.isRecording && recState.channelKey == sel.uniqueKey
                            TvActionButton(
                                text = if (isRecSel) "⏹" else "⏺",
                                accentColor = if (isRecSel) DangerRed else Color(0xFFB91C1C),
                                onClick = { vm.toggleRecordChannel(sel) }
                            )
                            TvActionButton(
                                text = if (sel.uniqueKey in state.favorites) "★" else "☆",
                                accentColor = NavySurface,
                                onClick = { vm.toggleFavorite(sel) }
                            )
                        }

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (epgFocused) EpgPanelFocusedBg else EpgPanelBg)
                                .border(
                                    width = if (epgFocused) 2.8.dp else 1.5.dp,
                                    color = if (epgFocused) RoyalGold else RoyalGold.copy(alpha = 0.45f),
                                    shape = RoundedCornerShape(12.dp)
                                )
                                .onFocusChanged { epgFocused = it.isFocused }
                                .focusable()
                                .onPreviewKeyEvent { ev ->
                                    if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                    when (ev.nativeKeyEvent.keyCode) {
                                        KeyEvent.KEYCODE_DPAD_DOWN -> {
                                            if (epgScrollState.value < epgScrollState.maxValue) {
                                                epgScope.launch { epgScrollState.animateScrollBy(140f) }
                                                true
                                            } else false
                                        }
                                        KeyEvent.KEYCODE_DPAD_UP -> {
                                            if (epgScrollState.value > 0) {
                                                epgScope.launch { epgScrollState.animateScrollBy(-140f) }
                                                true
                                            } else false
                                        }
                                        else -> false
                                    }
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp)
                                .verticalScroll(epgScrollState),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (curProg != null) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "● ${Loc.t("Now Airing", lang)}  ${timeFmt.format(Date(curProg.startUtcMs))} – ${timeFmt.format(Date(curProg.endUtcMs))}",
                                        color = TurqBright,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.ExtraBold
                                    )
                                    val rightTag = if (epgScrollState.maxValue > 0) {
                                        if (epgFocused) Loc.t("Scroll ▲▼", lang) else "${curProg.remainingMinutesAt(checkMs)} ${Loc.t("min left", lang)} · ▲▼"
                                    } else {
                                        "${curProg.remainingMinutesAt(checkMs)} ${Loc.t("min left", lang)}"
                                    }
                                    Text(
                                        text = rightTag,
                                        color = RoyalGoldLight,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.ExtraBold
                                    )
                                }

                                Text(
                                    text = curProg.title,
                                    color = Color.White,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.Black,
                                    lineHeight = 25.sp
                                )

                                LinearProgressIndicator(
                                    progress = { curProg.progressAt(checkMs) },
                                    color = RoyalGold,
                                    trackColor = NavyDeep,
                                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp))
                                )

                                if (curProg.description.isNotBlank()) {
                                    Text(
                                        text = curProg.description,
                                        color = Color(0xFFF1F5F9),
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        lineHeight = 21.sp
                                    )
                                }
                            } else {
                                Text(
                                    text = Loc.t("No guide data", lang),
                                    color = TextSecondary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }

                            if (upcomingProgs.isNotEmpty()) {
                                HorizontalDivider(color = NavyBorder)
                                Text(
                                    text = Loc.t("Up Next", lang),
                                    color = RoyalGold,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                                upcomingProgs.forEach { nxt ->
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            text = "${timeFmt.format(Date(nxt.startUtcMs))} – ${timeFmt.format(Date(nxt.endUtcMs))}  ·  ${nxt.title}",
                                            color = Color.White,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        if (nxt.description.isNotBlank()) {
                                            Text(
                                                text = nxt.description,
                                                color = TextSecondary,
                                                fontSize = 13.sp,
                                                lineHeight = 18.sp
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.VesperLiveTvWideWorkspace(
    vm: AppViewModel,
    state: AppUiState,
    activeServer: RuntimeServerState,
    channels: List<ChannelItem>,
    recState: ActiveRecordingState,
    catListState: LazyListState,
    channelListState: LazyListState,
    selectedChannelFocus: FocusRequester,
    onPreviewBoundsChanged: (Rect?) -> Unit
) {
    val lang = state.language
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    var catColumnFocused by remember { mutableStateOf(false) }
    val catWidth by animateDpAsState(targetValue = if (catColumnFocused) 186.dp else 46.dp, label = "liveCatWidth")

    val sel = state.selectedChannel ?: channels.firstOrNull()
    val selEpg = remember(sel?.uniqueKey, state.epgRevision) {
        sel?.let { vm.epgEngine.resolve(activeServer.profile.epgOffsetMinutes, it) }
    }
    val checkMs = System.currentTimeMillis()
    val curProg = selEpg?.programs?.firstOrNull { it.isLiveAt(checkMs) }
    val nextProg = selEpg?.programs?.firstOrNull { it.startUtcMs > checkMs }

    val nowMs = System.currentTimeMillis()
    val windowStartMs = remember(state.inlineEpgOffsetHours, nowMs / 60_000L) {
        val halfHour = 30L * 60_000L
        ((nowMs / halfHour) * halfHour) + state.inlineEpgOffsetHours * 3_600_000L
    }
    val windowDurationMs = 270L * 60_000L // 4.5 hours (9 x 30-min slots)
    val windowEndMs = windowStartMs + windowDurationMs

    // TOP HALF (~43%): 16:9 Live Preview + Clean VesperTV Program Details Card
    Row(
        modifier = Modifier
            .weight(0.43f)
            .fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .weight(0.55f)
                .fillMaxHeight()
                .clip(RoundedCornerShape(14.dp))
                .background(Color.Black)
                .border(1.5.dp, RoyalGold.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                .onGloballyPositioned { coords ->
                    onPreviewBoundsChanged(coords.boundsInRoot())
                }
        )

        Column(
            modifier = Modifier
                .weight(0.45f)
                .fillMaxHeight()
                .background(NavyPanel, RoundedCornerShape(14.dp))
                .border(1.dp, NavyBorder.copy(alpha = 0.75f), RoundedCornerShape(14.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (sel != null) {
                Text(
                    text = curProg?.title ?: sel.name,
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Black,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (curProg != null) {
                            "${sel.name}  ·  ${timeFmt.format(Date(curProg.startUtcMs))}–${timeFmt.format(Date(curProg.endUtcMs))}"
                        } else {
                            sel.name
                        },
                        color = RoyalGoldLight,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (curProg != null) {
                        Text(
                            text = "${curProg.remainingMinutesAt(checkMs)} ${Loc.t("min left", lang)}",
                            color = TurqBright,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                if (curProg != null) {
                    LinearProgressIndicator(
                        progress = { curProg.progressAt(checkMs) },
                        color = DangerRed,
                        trackColor = NavyDeep,
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(3.dp))
                    )
                }
                Text(
                    text = curProg?.description?.takeIf { it.isNotBlank() }
                        ?: nextProg?.let { "${Loc.t("Up Next", lang)}: ${timeFmt.format(Date(it.startUtcMs))} · ${it.title}" }
                        ?: Loc.t("Click OK again for Fullscreen", lang),
                    color = TextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    TvActionButton(
                        text = Loc.t("Watch Fullscreen", lang),
                        icon = Icons.Default.Fullscreen,
                        accentColor = RoyalGold,
                        contentColor = NavyDeep,
                        onClick = {
                            if (state.previewingChannelKey == sel.uniqueKey) vm.setFullscreen(true)
                            else vm.playChannel(sel, goFullscreen = true)
                        }
                    )
                    TvActionButton(
                        text = "↺",
                        accentColor = if (sel.hasArchive) TurqAccent else NavySurface,
                        onClick = { vm.openCatchupForChannel(sel) }
                    )
                    val isRecSel = recState.isRecording && recState.channelKey == sel.uniqueKey
                    TvActionButton(
                        text = if (isRecSel) "⏹" else "⏺",
                        accentColor = if (isRecSel) DangerRed else Color(0xFFB91C1C),
                        onClick = { vm.toggleRecordChannel(sel) }
                    )
                    TvActionButton(
                        text = if (sel.uniqueKey in state.favorites) "★" else "☆",
                        accentColor = NavySurface,
                        onClick = { vm.toggleFavorite(sel) }
                    )
                }
            } else {
                Text(Loc.t("No channels found", lang), color = TextMuted, fontSize = 14.sp)
            }
        }
    }

    // BOTTOM HALF (~57%): Collapsible Categories Column + Wide 4.5-Hour EPG Timeline Grid!
    Row(
        modifier = Modifier
            .weight(0.57f)
            .fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        val visibleLiveCats = activeServer.liveCategories.filter { "${activeServer.profile.id}|${it.id}" !in state.hiddenCategories }
        val totalWideCatRows = 1 + state.customGroups.size + visibleLiveCats.size
        val lastWideCatLazyIdx = (totalWideCatRows - 1).coerceAtLeast(0)
        val wCatScope = rememberCoroutineScope()
        val firstWCatFocus = remember { FocusRequester() }
        val lastWCatFocus = remember { FocusRequester() }
        var wCatWrapTarget by remember { mutableStateOf<String?>(null) }

        LaunchedEffect(wCatWrapTarget, totalWideCatRows) {
            val target = wCatWrapTarget ?: return@LaunchedEffect
            val req = if (target == "first") firstWCatFocus else lastWCatFocus
            repeat(6) {
                delay(35)
                if (runCatching { req.requestFocus(); true }.getOrDefault(false)) {
                    wCatWrapTarget = null
                    return@LaunchedEffect
                }
            }
            wCatWrapTarget = null
        }

        fun wrapWCatUpMod(): Modifier = Modifier
            .focusRequester(firstWCatFocus)
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_UP && totalWideCatRows > 1) {
                    val lastCatId = visibleLiveCats.lastOrNull()?.id
                        ?: state.customGroups.lastOrNull()?.let { "custom:${it.id}" }
                        ?: "*"
                    vm.onCategoryFocused(lastCatId)
                    wCatWrapTarget = "last"
                    wCatScope.launch { catListState.scrollToItem(lastWideCatLazyIdx) }
                    true
                } else false
            }

        fun wrapWCatDownMod(): Modifier = Modifier
            .focusRequester(lastWCatFocus)
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_DOWN && totalWideCatRows > 1) {
                    vm.onCategoryFocused("*")
                    wCatWrapTarget = "first"
                    wCatScope.launch { catListState.scrollToItem(0) }
                    true
                } else false
            }

        LazyColumn(
            state = catListState,
            modifier = Modifier
                .width(catWidth)
                .fillMaxHeight()
                .background(NavyPanel, RoundedCornerShape(12.dp))
                .border(1.dp, NavyBorder.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                .onFocusChanged { catColumnFocused = it.hasFocus }
                .padding(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            item(key = "wcat_all") {
                val isOnly = state.customGroups.isEmpty() && visibleLiveCats.isEmpty()
                TvFocusCardStateful(
                    onClick = { vm.selectCategory("*") },
                    onFocused = { vm.onCategoryFocused("*") },
                    selected = state.selectedCategoryId == "*" && state.liveSearchQuery.isBlank(),
                    modifier = Modifier.fillMaxWidth().then(wrapWCatUpMod()).then(if (isOnly) wrapWCatDownMod() else Modifier)
                ) { focused ->
                    if (!catColumnFocused) {
                        Box(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.GridView, contentDescription = null, tint = RoyalGold, modifier = Modifier.size(16.dp))
                        }
                    } else {
                        TvMarqueeText(
                            text = "${Loc.t("All Categories", lang)} (${activeServer.liveChannels.size})",
                            isFocused = focused,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp)
                        )
                    }
                }
            }
            itemsIndexed(state.customGroups, key = { idx, g -> "wcg_${idx}_${g.id}" }) { idx, grp ->
                val cid = "custom:${grp.id}"
                val isLast = visibleLiveCats.isEmpty() && idx == state.customGroups.lastIndex
                TvFocusCardStateful(
                    onClick = { vm.selectCategory(cid) },
                    onFocused = { vm.onCategoryFocused(cid) },
                    selected = state.selectedCategoryId == cid && state.liveSearchQuery.isBlank(),
                    modifier = Modifier.fillMaxWidth().then(if (isLast) wrapWCatDownMod() else Modifier)
                ) { focused ->
                    if (!catColumnFocused) {
                        Box(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Star, contentDescription = null, tint = RoyalGoldLight, modifier = Modifier.size(16.dp))
                        }
                    } else {
                        TvMarqueeText(
                            text = "★ ${grp.name}",
                            isFocused = focused,
                            color = RoyalGoldLight,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp)
                        )
                    }
                }
            }
            itemsIndexed(visibleLiveCats, key = { idx, c -> "wcat_${idx}_${c.id}" }) { idx, cat ->
                val isLast = idx == visibleLiveCats.lastIndex
                TvFocusCardStateful(
                    onClick = { vm.selectCategory(cat.id) },
                    onFocused = { vm.onCategoryFocused(cat.id) },
                    selected = state.selectedCategoryId == cat.id && state.liveSearchQuery.isBlank(),
                    modifier = Modifier.fillMaxWidth().then(if (isLast) wrapWCatDownMod() else Modifier)
                ) { focused ->
                    if (!catColumnFocused) {
                        Box(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.ViewList, contentDescription = null, tint = TextMuted, modifier = Modifier.size(16.dp))
                        }
                    } else {
                        TvMarqueeText(
                            text = cat.name,
                            isFocused = focused,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp)
                        )
                    }
                }
            }
        }

        // Right: Wide 4.5-Hour EPG Channel Rows
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .background(NavyPanel, RoundedCornerShape(12.dp))
                .border(1.dp, NavyBorder.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(NavyDeep, RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${channels.size} ${Loc.t("Channels", lang)}",
                    color = RoyalGoldLight,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.width(210.dp)
                )
                Row(modifier = Modifier.weight(1f)) {
                    for (slot in 0 until 9) {
                        Text(
                            text = timeFmt.format(Date(windowStartMs + slot * 30L * 60_000L)),
                            color = TextMuted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            if (channels.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (state.liveCategoryLoading) {
                        CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(28.dp))
                    } else {
                        Text(Loc.t("No channels found", lang), color = TextMuted)
                    }
                }
            } else {
                val targetFocusKey = state.selectedChannel?.uniqueKey ?: channels.first().uniqueKey
                val wChScope = rememberCoroutineScope()
                val firstWChFocus = remember { FocusRequester() }
                val lastWChFocus = remember { FocusRequester() }
                var wChWrapTarget by remember { mutableStateOf<String?>(null) }

                LaunchedEffect(wChWrapTarget, channels.size) {
                    val target = wChWrapTarget ?: return@LaunchedEffect
                    val req = if (target == "first") firstWChFocus else lastWChFocus
                    repeat(6) {
                        delay(35)
                        if (runCatching { req.requestFocus(); true }.getOrDefault(false)) {
                            wChWrapTarget = null
                            return@LaunchedEffect
                        }
                    }
                    wChWrapTarget = null
                }

                LazyColumn(
                    state = channelListState,
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    itemsIndexed(channels, key = { idx, ch -> "wch_${idx}_${ch.uniqueKey}" }) { idx, ch ->
                        val isPreviewing = state.previewingChannelKey == ch.uniqueKey
                        val isSelected = state.selectedChannel?.uniqueKey == ch.uniqueKey
                        val epg = remember(ch.uniqueKey, state.epgRevision) {
                            vm.epgEngine.resolve(activeServer.profile.epgOffsetMinutes, ch)
                        }
                        val rowProgs = remember(epg, windowStartMs) {
                            epg.programs.filter { p ->
                                p.endUtcMs > windowStartMs && p.startUtcMs < windowEndMs
                            }.take(8)
                        }

                        var cardMod: Modifier = Modifier.fillMaxWidth()
                        if (ch.uniqueKey == targetFocusKey) {
                            cardMod = cardMod.focusRequester(selectedChannelFocus)
                        }
                        if (idx == 0) {
                            cardMod = cardMod
                                .focusRequester(firstWChFocus)
                                .onPreviewKeyEvent { ev ->
                                    if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_UP && channels.size > 1) {
                                        vm.onChannelFocused(channels.last())
                                        wChWrapTarget = "last"
                                        wChScope.launch { channelListState.scrollToItem(channels.lastIndex) }
                                        true
                                    } else false
                                }
                        }
                        if (idx == channels.lastIndex) {
                            cardMod = cardMod
                                .focusRequester(lastWChFocus)
                                .onPreviewKeyEvent { ev ->
                                    if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_DOWN && channels.size > 1) {
                                        vm.onChannelFocused(channels.first())
                                        wChWrapTarget = "first"
                                        wChScope.launch { channelListState.scrollToItem(0) }
                                        true
                                    } else false
                                }
                        }

                        TvFocusCardStateful(
                            onClick = { vm.onChannelClickedInLiveList(ch, false) },
                            onLongClick = { vm.openChannelContextMenu(ch) },
                            onFocused = { vm.onChannelFocused(ch) },
                            selected = isPreviewing || isSelected,
                            focusedScale = 1.01f,
                            modifier = cardMod
                        ) { focused ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(44.dp)
                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.width(204.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = "${idx + 1}",
                                        color = if (isPreviewing) RoyalGold else TextMuted,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.width(26.dp)
                                    )
                                    if (ch.logoUrl.isNotBlank()) {
                                        AsyncImage(
                                            model = ch.logoUrl,
                                            contentDescription = null,
                                            contentScale = ContentScale.Fit,
                                            modifier = Modifier.size(30.dp).clip(RoundedCornerShape(5.dp)).background(NavyDeep)
                                        )
                                    }
                                    TvMarqueeText(
                                        text = (if (isPreviewing) "▶ " else "") + ch.name,
                                        isFocused = focused,
                                        color = if (isPreviewing || focused) Color.White else TextPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.weight(1f)
                                    )
                                }

                                Row(
                                    modifier = Modifier.weight(1f).fillMaxHeight(),
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (rowProgs.isEmpty()) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .background(NavyDeep.copy(alpha = 0.7f), RoundedCornerShape(6.dp))
                                                .padding(horizontal = 8.dp),
                                            contentAlignment = Alignment.CenterStart
                                        ) {
                                            Text(Loc.t("No guide data", lang), color = TextMuted, fontSize = 12.sp, maxLines = 1)
                                        }
                                    } else {
                                        rowProgs.forEach { prog ->
                                            val sMs = prog.startUtcMs.coerceIn(windowStartMs, windowEndMs)
                                            val eMs = prog.endUtcMs.coerceIn(windowStartMs, windowEndMs)
                                            val weight = ((eMs - sMs).toFloat() / windowDurationMs.toFloat()).coerceAtLeast(0.08f)
                                            val isLive = prog.startUtcMs <= nowMs && prog.endUtcMs > nowMs
                                            Box(
                                                modifier = Modifier
                                                    .weight(weight)
                                                    .fillMaxHeight()
                                                    .background(
                                                        if (isLive) SelectedBg else NavyDeep.copy(alpha = 0.85f),
                                                        RoundedCornerShape(6.dp)
                                                    )
                                                    .border(
                                                        1.dp,
                                                        if (isLive) RoyalGold.copy(alpha = 0.7f) else NavyBorder.copy(alpha = 0.55f),
                                                        RoundedCornerShape(6.dp)
                                                    )
                                                    .padding(horizontal = 6.dp),
                                                contentAlignment = Alignment.CenterStart
                                            ) {
                                                Text(
                                                    text = prog.title,
                                                    color = if (isLive) Color.White else TextSecondary,
                                                    fontSize = 12.sp,
                                                    fontWeight = if (isLive) FontWeight.Bold else FontWeight.Normal,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ==================== 1B. FULL HORIZONTAL EPG GRID WORKSPACE (v2.1) ====================

@Composable
private fun EpgGridWorkspace(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    val connectedServers = state.servers.filter { it.connected }
    val activeServer = connectedServers.firstOrNull { it.profile.id == state.activeServerId } ?: connectedServers.firstOrNull()
    if (activeServer == null) {
        EmptyStatePrompt(Loc.t("Connect a server first", lang), Loc.t("Servers", lang)) { vm.setSection(MainSection.SERVERS) }
        return
    }

    val channels = remember(state.activeServerId, state.selectedCategoryId, activeServer.liveChannels, state.hiddenChannels, state.hiddenCategories, state.customGroups) {
        vm.getDisplayedLiveChannels()
    }
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val dateFmt = remember { SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()) }
    val windowStartMs = System.currentTimeMillis() + state.epgGridOffsetHours * 3_600_000L
    val windowEndMs = windowStartMs + 6L * 3_600_000L

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Timeline navigation header (-2h / Now / +2h)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(NavyPanel, RoundedCornerShape(12.dp))
                .border(1.dp, NavyBorder, RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "${Loc.t("EPG Guide", lang)}  ·  ${dateFmt.format(Date(windowStartMs))} – ${timeFmt.format(Date(windowEndMs))}",
                color = RoyalGoldLight,
                fontSize = 14.sp,
                fontWeight = FontWeight.ExtraBold
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TvActionButton(text = "\u200E-2h", accentColor = NavySurface, onClick = { vm.shiftEpgGridHours(-2) })
                TvActionButton(
                    text = Loc.t("Now", lang),
                    accentColor = if (state.epgGridOffsetHours == 0) RoyalGold else NavySurface,
                    contentColor = if (state.epgGridOffsetHours == 0) NavyDeep else Color.White,
                    onClick = { vm.resetEpgGridNow() }
                )
                TvActionButton(text = "\u200E+2h", accentColor = NavySurface, onClick = { vm.shiftEpgGridHours(+2) })
            }
        }

        // Horizontal EPG Grid rows (Channel on left x Programs horizontally on right)
        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            itemsIndexed(channels, key = { idx, ch -> "grid_${idx}_${ch.uniqueKey}" }) { _, ch ->
                val epg = remember(ch.uniqueKey, state.epgRevision) {
                    vm.epgEngine.resolve(activeServer.profile.epgOffsetMinutes, ch)
                }
                val nowCheck = System.currentTimeMillis()
                val visibleProgs = remember(epg, state.epgGridOffsetHours) {
                    epg.programs.filter { p ->
                        p.endUtcMs > windowStartMs && p.startUtcMs < windowEndMs
                    }.take(8)
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(NavyPanel, RoundedCornerShape(10.dp))
                        .border(1.dp, NavyBorder.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
                        .padding(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Channel cell
                    TvFocusCard(
                        onClick = { vm.playChannel(ch, goFullscreen = true) },
                        onLongClick = { vm.openChannelContextMenu(ch) },
                        modifier = Modifier.width(175.dp)
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                            Text(ch.name, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(if (ch.hasArchive) "↺ ${Loc.t("Archive", lang)}" else ch.categoryName, color = if (ch.hasArchive) TurqBright else TextMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    // Horizontal program blocks
                    if (visibleProgs.isEmpty()) {
                        Text(
                            text = Loc.t("No guide data", lang),
                            color = TextMuted,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        )
                    } else {
                        LazyRow(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            itemsIndexed(visibleProgs, key = { pIdx, p -> "gp_${pIdx}_${p.startUtcMs}" }) { _, prog ->
                                val isLive = prog.isLiveAt(nowCheck)
                                val isPast = prog.endUtcMs <= nowCheck
                                val isFuture = prog.startUtcMs > nowCheck
                                TvFocusCard(
                                    onClick = {
                                        when {
                                            isLive -> vm.playChannel(ch, goFullscreen = true)
                                            isPast && ch.hasArchive -> vm.playCatchupProgram(ch, prog)
                                            isFuture -> vm.openEpgProgramAction(ch, prog)
                                            else -> vm.playChannel(ch, goFullscreen = true)
                                        }
                                    },
                                    selected = isLive,
                                    modifier = Modifier.width(210.dp)
                                ) {
                                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        val tag = when {
                                            isLive -> "● ${Loc.t("LIVE", lang)}"
                                            isPast && ch.hasArchive -> "↺"
                                            isFuture -> "🕒"
                                            else -> ""
                                        }
                                        Text(
                                            text = "$tag ${timeFmt.format(Date(prog.startUtcMs))}–${timeFmt.format(Date(prog.endUtcMs))}",
                                            color = if (isLive) RoyalGoldLight else TurqBright,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.ExtraBold
                                        )
                                        Text(
                                            text = prog.title,
                                            color = Color.White,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ==================== 2. LIVE SPORTS WORKSPACE ====================

@Composable
private fun LiveSportsWorkspace(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }

    val filtered = remember(state.sportsRows, state.sportsQuery, state.sportsOnlyWithEpg) {
        val q = state.sportsQuery.trim().lowercase(Locale.ROOT)
        state.sportsRows.filter { row ->
            if (state.sportsOnlyWithEpg && row.current == null) return@filter false
            if (q.isEmpty()) return@filter true
            row.channel.name.lowercase(Locale.ROOT).contains(q) ||
                (row.current?.title?.lowercase(Locale.ROOT)?.contains(q) == true) ||
                (row.next?.title?.lowercase(Locale.ROOT)?.contains(q) == true)
        }
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedTextField(
                value = state.sportsQuery,
                onValueChange = { vm.setSportsQuery(it) },
                placeholder = { Text(Loc.t("Search sports...", lang), color = TextMuted, fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Default.SportsSoccer, contentDescription = null, tint = SportsOrange) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = RoyalGold,
                    unfocusedBorderColor = NavyBorder,
                    focusedTextColor = Color.White,
                    unfocusedTextColor = TextPrimary
                ),
                modifier = Modifier.weight(1f).height(52.dp)
            )
            TvActionButton(
                text = if (state.sportsOnlyWithEpg) Loc.t("Only with active EPG", lang) else Loc.t("All Sports", lang),
                accentColor = if (state.sportsOnlyWithEpg) SportsOrange else NavySurface,
                contentColor = if (state.sportsOnlyWithEpg) NavyDeep else Color.White,
                onClick = { vm.setSportsOnlyWithEpg(!state.sportsOnlyWithEpg) }
            )
            TvActionButton(
                text = Loc.t("Refresh", lang),
                icon = Icons.Default.Refresh,
                accentColor = NavySurface,
                onClick = { vm.refreshSportsGuide() }
            )
        }

        if (state.sportsLoading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = RoyalGold)
            }
        } else if (filtered.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(Loc.t("No channels found", lang), color = TextMuted)
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(filtered, key = { idx, r -> "${idx}_${r.channel.uniqueKey}" }) { _, row ->
                    TvFocusCardStateful(
                        onClick = { vm.playChannel(row.channel, goFullscreen = true) },
                        onLongClick = { vm.openChannelContextMenu(row.channel) },
                        modifier = Modifier.fillMaxWidth()
                    ) { focused ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = row.channel.countryHint.ifBlank { "⚽" },
                                color = SportsOrange,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 13.sp,
                                modifier = Modifier.width(34.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                TvMarqueeText(
                                    text = row.channel.name,
                                    isFocused = focused,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp
                                )
                                Text(row.serverName, color = TextMuted, fontSize = 12.sp)
                            }
                            Column(modifier = Modifier.weight(1.6f)) {
                                if (row.current != null) {
                                    TvMarqueeText(
                                        text = "● ${row.current.title}",
                                        isFocused = focused,
                                        color = TurqBright,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp
                                    )
                                    Text(
                                        text = "${timeFmt.format(Date(row.current.startUtcMs))} – ${timeFmt.format(Date(row.current.endUtcMs))}",
                                        color = RoyalGoldLight,
                                        fontSize = 12.sp
                                    )
                                } else {
                                    Text(Loc.t("No guide data", lang), color = TextMuted, fontSize = 13.sp)
                                }
                            }
                            Icon(Icons.Default.PlayArrow, contentDescription = null, tint = RoyalGold)
                        }
                    }
                }
            }
        }
    }
}

// ==================== 2B. ARCHIVE (CATCHUP-ENABLED CHANNELS) WORKSPACE (v2.6) ====================

@Composable
private fun ArchiveWorkspace(vm: AppViewModel, state: AppUiState, recState: ActiveRecordingState) {
    val lang = state.language
    val connectedServers = state.servers.filter { it.connected }
    val activeServer = connectedServers.firstOrNull { it.profile.id == state.activeServerId }
        ?: connectedServers.firstOrNull()
    if (activeServer == null) {
        EmptyStatePrompt(Loc.t("Connect a server first", lang), Loc.t("Servers", lang)) { vm.setSection(MainSection.SERVERS) }
        return
    }

    val allArchiveForServer = remember(activeServer.profile.id, activeServer.liveChannels, state.hiddenChannels) {
        activeServer.liveChannels.filter { it.hasArchive && it.uniqueKey !in state.hiddenChannels }
    }
    val archiveCategoryIds = remember(allArchiveForServer) {
        allArchiveForServer.flatMap { ch ->
            if (ch.categoryIds.isNotEmpty()) ch.categoryIds else listOf(ch.categoryId)
        }.filter { it.isNotBlank() }.toSet()
    }
    val archiveCategories = remember(activeServer.liveCategories, archiveCategoryIds) {
        activeServer.liveCategories.filter { it.id in archiveCategoryIds }
    }
    val channels = remember(
        state.activeServerId,
        state.archiveCategoryId,
        state.archiveSearchQuery,
        state.archiveSearchEpgHits,
        activeServer.liveChannels,
        state.hiddenChannels
    ) {
        vm.getArchiveChannels()
    }
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val dateTimeFmt = remember { SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()) }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (connectedServers.size > 1) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(connectedServers, key = { idx, s -> "arcsrv_${idx}_${s.profile.id}" }) { _, srv ->
                        TvActionButton(
                            text = srv.profile.name,
                            accentColor = if (srv.profile.id == activeServer.profile.id) TurqAccent else NavySurface,
                            onClick = { vm.selectActiveServer(srv.profile.id) }
                        )
                    }
                }
            }
            OutlinedTextField(
                value = state.archiveSearchQuery,
                onValueChange = { vm.setArchiveSearch(it) },
                placeholder = { Text(Loc.t("Search archive channels & EPG...", lang), color = TextMuted, fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Default.Replay, contentDescription = null, tint = TurqBright) },
                trailingIcon = if (state.archiveSearchingEpg) {
                    { CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(16.dp), strokeWidth = 2.dp) }
                } else null,
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = RoyalGold,
                    unfocusedBorderColor = NavyBorder,
                    focusedTextColor = Color.White,
                    unfocusedTextColor = TextPrimary
                ),
                modifier = Modifier.weight(1f).height(50.dp)
            )
            if (state.archiveSearchQuery.isNotEmpty()) {
                TvActionButton(
                    text = Loc.t("Clear", lang),
                    icon = Icons.Default.Close,
                    accentColor = NavySurface,
                    onClick = { vm.setArchiveSearch("") }
                )
            }
        }

        if (archiveCategories.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item(key = "arc_cat_all") {
                    TvActionButton(
                        text = "${Loc.t("All Categories", lang)} (${allArchiveForServer.size})",
                        accentColor = if (state.archiveCategoryId == "*") TurqAccent else NavySurface,
                        onClick = { vm.selectArchiveCategory("*") }
                    )
                }
                itemsIndexed(archiveCategories, key = { idx, c -> "arc_cat_${idx}_${c.id}" }) { _, cat ->
                    TvActionButton(
                        text = cat.name,
                        accentColor = if (state.archiveCategoryId == cat.id) TurqAccent else NavySurface,
                        onClick = { vm.selectArchiveCategory(cat.id) }
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (state.archiveScanStatus.isNotBlank()) "↺ ${channels.size} ${Loc.t("Archive Channels", lang)} · ${state.archiveScanStatus}"
                else "↺ ${channels.size} ${Loc.t("Archive Channels", lang)}",
                color = if (state.archiveScanStatus.isNotBlank()) RoyalGoldLight else TurqBright,
                fontSize = 13.sp,
                fontWeight = FontWeight.ExtraBold
            )
            Text(
                text = Loc.t("Click OK to browse past programs · Long-press for options", lang),
                color = TextMuted,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (channels.isEmpty()) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (state.archiveSearchingEpg) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(20.dp), strokeWidth = 2.2.dp)
                        Text(state.archiveScanStatus.ifBlank { Loc.t("Scanning archive EPG", lang) }, color = RoyalGoldLight, fontSize = 14.sp)
                    }
                } else {
                    Text(
                        text = if (state.archiveSearchQuery.isNotBlank()) Loc.t("No matching archive channels or programs", lang)
                        else Loc.t("No archive channels on this server", lang),
                        color = TextMuted,
                        fontSize = 15.sp
                    )
                }
            }
        } else {
            val arcListState = rememberLazyListState()
            val arcScope = rememberCoroutineScope()
            val firstArcFocus = remember { FocusRequester() }
            val lastArcFocus = remember { FocusRequester() }
            var arcWrapTarget by remember { mutableStateOf<String?>(null) }

            LaunchedEffect(arcWrapTarget, channels.size) {
                val target = arcWrapTarget ?: return@LaunchedEffect
                val req = if (target == "first") firstArcFocus else lastArcFocus
                repeat(6) {
                    delay(35)
                    if (runCatching { req.requestFocus(); true }.getOrDefault(false)) {
                        arcWrapTarget = null
                        return@LaunchedEffect
                    }
                }
                arcWrapTarget = null
            }

            LazyColumn(
                state = arcListState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                itemsIndexed(channels, key = { idx, ch -> "arc_${idx}_${ch.uniqueKey}" }) { idx, ch ->
                    val isFav = ch.uniqueKey in state.favorites
                    val isRec = recState.isRecording && recState.channelKey == ch.uniqueKey
                    val epg = remember(ch.uniqueKey, state.epgRevision) {
                        vm.epgEngine.resolve(activeServer.profile.epgOffsetMinutes, ch)
                    }
                    val nowCheck = System.currentTimeMillis()
                    val nowProg = epg.programs.firstOrNull { it.isLiveAt(nowCheck) }
                    val durBadge = if (ch.archiveHours >= 24) "${ch.archiveHours / 24}d" else "${ch.archiveHours}h"

                    var rowMod: Modifier = Modifier.weight(1f)
                    if (idx == 0) {
                        rowMod = rowMod
                            .focusRequester(firstArcFocus)
                            .onPreviewKeyEvent { ev ->
                                if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_UP && channels.size > 1) {
                                    arcWrapTarget = "last"
                                    arcScope.launch { arcListState.scrollToItem(channels.lastIndex) }
                                    true
                                } else false
                            }
                    }
                    if (idx == channels.lastIndex) {
                        rowMod = rowMod
                            .focusRequester(lastArcFocus)
                            .onPreviewKeyEvent { ev ->
                                if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_DOWN && channels.size > 1) {
                                    arcWrapTarget = "first"
                                    arcScope.launch { arcListState.scrollToItem(0) }
                                    true
                                } else false
                            }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TvFocusCardStateful(
                            onClick = { vm.openCatchupForChannel(ch) },
                            onLongClick = { vm.openChannelContextMenu(ch) },
                            modifier = rowMod
                        ) { focused ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = "${idx + 1}",
                                    color = TextMuted,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.width(28.dp)
                                )
                                if (ch.logoUrl.isNotBlank()) {
                                    AsyncImage(
                                        model = ch.logoUrl,
                                        contentDescription = null,
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier.size(34.dp).clip(RoundedCornerShape(6.dp)).background(NavyDeep)
                                    )
                                }
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        TvMarqueeText(
                                            text = ch.name,
                                            isFocused = focused,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        Text(
                                            text = "↺ $durBadge",
                                            color = NavyDeep,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Black,
                                            modifier = Modifier
                                                .background(TurqBright, RoundedCornerShape(5.dp))
                                                .padding(horizontal = 6.dp, vertical = 1.dp)
                                        )
                                        if (isRec) Text("● REC", color = DangerRed, fontSize = 12.sp, fontWeight = FontWeight.Black)
                                        if (isFav) Text("★", color = RoyalGold, fontSize = 13.sp)
                                    }
                                    val epgHit = if (state.archiveSearchQuery.isNotBlank()) state.archiveSearchEpgHits[ch.uniqueKey] else null
                                    if (epgHit != null) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = Loc.t("EPG Match", lang),
                                                color = NavyDeep,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Black,
                                                modifier = Modifier
                                                    .background(RoyalGold, RoundedCornerShape(4.dp))
                                                    .padding(horizontal = 5.dp, vertical = 1.dp)
                                            )
                                            Text(
                                                text = "${dateTimeFmt.format(Date(epgHit.startUtcMs))} · ${epgHit.title}",
                                                color = RoyalGoldLight,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    } else if (nowProg != null) {
                                        Text(
                                            text = "${timeFmt.format(Date(nowProg.startUtcMs))} · ${nowProg.title}",
                                            color = RoyalGoldLight,
                                            fontSize = 13.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    } else if (ch.categoryName.isNotBlank()) {
                                        Text(
                                            text = ch.categoryName,
                                            color = TextMuted,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }

                        TvActionButton(
                            text = Loc.t("Watch Live", lang),
                            icon = Icons.Default.PlayArrow,
                            accentColor = NavySurface,
                            onClick = { vm.playChannel(ch, goFullscreen = true) }
                        )
                    }
                }
            }
        }
    }
}

// ==================== 3. VOD (MOVIES) + FIX #9 LIVE AUTOCOMPLETE SUGGESTIONS ====================

@Composable
private fun VodWorkspace(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    val connectedServers = state.servers.filter { it.connected }
    val activeServer = connectedServers.firstOrNull { it.profile.id == state.activeServerId }
        ?: connectedServers.firstOrNull()
    if (activeServer == null) {
        EmptyStatePrompt(Loc.t("Connect a server first", lang), Loc.t("Servers", lang)) { vm.setSection(MainSection.SERVERS) }
        return
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (connectedServers.size > 1) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(connectedServers, key = { idx, s -> "vodsrv_${idx}_${s.profile.id}" }) { _, srv ->
                        TvActionButton(
                            text = srv.profile.name,
                            accentColor = if (srv.profile.id == activeServer.profile.id) TurqAccent else NavySurface,
                            onClick = { vm.selectActiveServer(srv.profile.id) }
                        )
                    }
                }
            }
            OutlinedTextField(
                value = state.vodSearchQuery,
                onValueChange = { vm.onVodSearchQueryChanged(it) },
                placeholder = { Text(Loc.t("Search movies...", lang), color = TextMuted, fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = RoyalGold, modifier = Modifier.size(18.dp)) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = RoyalGold,
                    unfocusedBorderColor = NavyBorder,
                    focusedTextColor = Color.White,
                    unfocusedTextColor = TextPrimary
                ),
                modifier = Modifier.weight(1f).height(46.dp)
            )
            if (state.vodSearchQuery.isNotEmpty()) {
                TvActionButton(
                    text = Loc.t("Clear", lang),
                    icon = Icons.Default.Close,
                    accentColor = NavySurface,
                    onClick = { vm.onVodSearchQueryChanged("") }
                )
            }
            val vodWlCount = remember(state.watchlist, state.watchProgress) { vm.getUnifiedVodWatchlist().size }
            TvActionButton(
                text = if (vodWlCount > 0) "★ ${Loc.t("Watchlist", lang)} ($vodWlCount)" else "★ ${Loc.t("Watchlist", lang)}",
                accentColor = if (state.vodWatchlistOnly) RoyalGold else NavySurface,
                contentColor = if (state.vodWatchlistOnly) NavyDeep else Color.White,
                onClick = { vm.toggleVodWatchlistMode() }
            )
            TvActionButton(
                text = Loc.t("Search", lang),
                accentColor = RoyalGold,
                contentColor = NavyDeep,
                onClick = { vm.loadVod(state.vodCategoryId, state.vodSearchQuery) }
            )
        }

        if (state.vodSearchQuery.trim().length >= 2 && (state.vodSuggestions.isNotEmpty() || state.vodSearching)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(NavyPanel, RoundedCornerShape(12.dp))
                    .border(1.dp, RoyalGold.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = if (state.vodSearching && state.vodSuggestions.isEmpty()) Loc.t("Searching...", lang)
                        else "${Loc.t("Suggestions", lang)} (${state.vodSuggestions.size})",
                        color = RoyalGoldLight,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    if (state.vodSearching) {
                        CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(12.dp), strokeWidth = 1.8.dp)
                    }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(state.vodSuggestions, key = { idx, m -> "sug_${idx}_${m.uniqueKey}" }) { _, movie ->
                        TvFocusCardStateful(
                            onClick = { vm.openVodDetails(movie) },
                            modifier = Modifier.width(210.dp)
                        ) { focused ->
                            Row(
                                modifier = Modifier.padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                AsyncImage(
                                    model = movie.posterUrl,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(36.dp, 50.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(NavyDeep)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    TvMarqueeText(
                                        text = movie.name,
                                        isFocused = focused,
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    if (movie.rating.isNotBlank()) {
                                        Text("★ ${movie.rating}", color = RoyalGold, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (activeServer.vodCategories.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item(key = "vod_all") {
                    TvActionButton(
                        text = Loc.t("All Categories", lang),
                        accentColor = if (state.vodCategoryId == "*") TurqAccent else NavySurface,
                        onClick = { vm.loadVod("*", "") }
                    )
                }
                itemsIndexed(activeServer.vodCategories, key = { idx, c -> "${idx}_${c.id}" }) { _, cat ->
                    TvActionButton(
                        text = cat.name,
                        accentColor = if (state.vodCategoryId == cat.id) TurqAccent else NavySurface,
                        onClick = { vm.loadVod(cat.id, "") }
                    )
                }
            }
        }

        val continueVod = remember(state.watchProgress) { vm.getContinueWatchingForType("vod") }
        val vodWatchlist = remember(state.watchlist, state.watchProgress, state.vodSearchQuery) {
            vm.getUnifiedVodWatchlist(state.vodSearchQuery)
        }
        val vodWatchlistKeys = remember(state.watchlist) { state.watchlist.asSequence().filter { it.mediaType == "vod" }.map { it.mediaKey }.toSet() }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (state.vodWatchlistOnly) {
                if (vodWatchlist.isEmpty()) {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text("★ ${Loc.t("Your Watchlist is empty", lang)}", color = TextMuted, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        TvActionButton(
                            text = Loc.t("Back to Catalog", lang),
                            accentColor = TurqAccent,
                            onClick = { vm.toggleVodWatchlistMode() }
                        )
                    }
                } else {
                    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "★ ${Loc.t("Watchlist", lang)} (${vodWatchlist.size})",
                                color = RoyalGoldLight,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                            Text(
                                text = Loc.t("Click OK to resume · Long-press for details", lang),
                                color = TextMuted,
                                fontSize = 12.sp
                            )
                        }
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = 148.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            contentPadding = PaddingValues(top = 4.dp, bottom = 18.dp),
                            modifier = Modifier.weight(1f).fillMaxWidth()
                        ) {
                            itemsIndexed(vodWatchlist, key = { idx, wl -> "vwlg_${idx}_${wl.mediaKey}" }) { _, wl ->
                                val prog = state.watchProgress[wl.mediaKey]
                                val hasResume = prog != null && prog.positionMs > 10_000L
                                val cleanYear = formatCleanYear(wl.year)
                                val cleanRating = formatCleanRating(wl.rating)
                                TvFocusCard(
                                    onClick = { vm.openWatchlistVod(wl, forceDetails = false) },
                                    onLongClick = { vm.openWatchlistVod(wl, forceDetails = true) },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(164.dp)
                                                .background(NavyDeep),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (wl.posterUrl.isBlank()) {
                                                Icon(Icons.Default.Movie, contentDescription = null, tint = TextMuted.copy(alpha = 0.45f), modifier = Modifier.size(40.dp))
                                            } else {
                                                AsyncImage(
                                                    model = wl.posterUrl,
                                                    contentDescription = wl.title,
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier.fillMaxSize()
                                                )
                                            }
                                            if (cleanYear.isNotEmpty()) {
                                                Text(
                                                    text = cleanYear,
                                                    color = Color.White,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    modifier = Modifier
                                                        .align(Alignment.TopStart)
                                                        .padding(5.dp)
                                                        .background(Color.Black.copy(alpha = 0.74f), RoundedCornerShape(6.dp))
                                                        .padding(horizontal = 5.dp, vertical = 2.dp)
                                                )
                                            }
                                            Text(
                                                text = if (cleanRating.isNotEmpty()) "★ $cleanRating" else "★",
                                                color = RoyalGoldLight,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.ExtraBold,
                                                modifier = Modifier
                                                    .align(Alignment.TopEnd)
                                                    .padding(5.dp)
                                                    .background(Color.Black.copy(alpha = 0.78f), RoundedCornerShape(6.dp))
                                                    .padding(horizontal = 5.dp, vertical = 2.dp)
                                            )
                                            if (hasResume && prog != null) {
                                                val sec = prog.positionMs / 1000L
                                                val h = sec / 3600L
                                                val m = (sec % 3600L) / 60L
                                                val s = sec % 60L
                                                val clk = if (h > 0L) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
                                                Text(
                                                    text = "▶ $clk",
                                                    color = NavyDeep,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Black,
                                                    modifier = Modifier
                                                        .align(Alignment.BottomStart)
                                                        .padding(start = 5.dp, bottom = 9.dp)
                                                        .background(RoyalGold, RoundedCornerShape(5.dp))
                                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
                                                LinearProgressIndicator(
                                                    progress = { prog.progressFraction },
                                                    color = RoyalGold,
                                                    trackColor = Color.Black.copy(alpha = 0.65f),
                                                    modifier = Modifier
                                                        .align(Alignment.BottomCenter)
                                                        .fillMaxWidth()
                                                        .height(4.dp)
                                                )
                                            }
                                        }
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(44.dp)
                                                .padding(horizontal = 8.dp, vertical = 5.dp),
                                            contentAlignment = Alignment.CenterStart
                                        ) {
                                            Text(
                                                text = wl.title,
                                                color = Color.White,
                                                fontSize = 13.sp,
                                                lineHeight = 15.sp,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else if (state.vodLoading) {
                CircularProgressIndicator(color = RoyalGold, modifier = Modifier.align(Alignment.Center))
            } else if (state.vodItems.isEmpty()) {
                Text(Loc.t("No movies available on this server", lang), color = TextMuted, modifier = Modifier.align(Alignment.Center))
            } else {
                val vodGridState = rememberLazyGridState()
                LaunchedEffect(state.vodCategoryId, state.activeServerId) {
                    vodGridState.scrollToItem(0)
                }
                val nearBottom by remember(state.vodItems.size) {
                    derivedStateOf {
                        val lastIdx = vodGridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                        state.vodItems.isNotEmpty() && lastIdx >= state.vodItems.size - 8
                    }
                }
                LaunchedEffect(nearBottom, state.vodHasMore, state.vodLoadingMore) {
                    if (nearBottom && state.vodHasMore && !state.vodLoadingMore) {
                        vm.loadMoreVod()
                    }
                }
                LazyVerticalGrid(
                    state = vodGridState,
                    columns = GridCells.Adaptive(minSize = 138.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(top = 4.dp, bottom = 18.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    if (state.vodSearchQuery.isBlank() && (continueVod.isNotEmpty() || vodWatchlist.isNotEmpty())) {
                        item(key = "vod_cw_shelf", span = { GridItemSpan(maxLineSpan) }) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                itemsIndexed(continueVod, key = { idx, e -> "cw_${idx}_${e.mediaKey}" }) { _, entry ->
                                    TvFocusCard(
                                        onClick = { vm.resumeFromEntry(entry) },
                                        modifier = Modifier.width(205.dp)
                                    ) {
                                        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text("▶ ${Loc.t("Continue Watching", lang)}", color = RoyalGoldLight, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
                                            Text(entry.title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            LinearProgressIndicator(
                                                progress = { entry.progressFraction },
                                                color = RoyalGold,
                                                trackColor = NavyDeep,
                                                modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(3.dp))
                                            )
                                        }
                                    }
                                }
                                itemsIndexed(vodWatchlist, key = { idx, w -> "wl_${idx}_${w.mediaKey}" }) { _, wl ->
                                    val wlProg = state.watchProgress[wl.mediaKey]
                                    TvFocusCard(
                                        onClick = { vm.openWatchlistVod(wl, forceDetails = false) },
                                        onLongClick = { vm.openWatchlistVod(wl, forceDetails = true) },
                                        modifier = Modifier.width(195.dp)
                                    ) {
                                        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            val tagTxt = if (wlProg != null && wlProg.positionMs > 10_000L) {
                                                val sec = wlProg.positionMs / 1000L
                                                "★ ${Loc.t("Resume", lang)} ${sec / 60L}:%02d".format(sec % 60L)
                                            } else "★ ${Loc.t("Watchlist", lang)}"
                                            Text(tagTxt, color = if (wlProg != null) RoyalGoldLight else TurqBright, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
                                            Text(wl.title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            if (wlProg != null && wlProg.progressFraction > 0f) {
                                                LinearProgressIndicator(
                                                    progress = { wlProg.progressFraction },
                                                    color = RoyalGold,
                                                    trackColor = NavyDeep,
                                                    modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp))
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    itemsIndexed(state.vodItems, key = { idx, m -> "${idx}_${m.uniqueKey}" }) { _, movie ->
                        val selected = state.selectedVod?.uniqueKey == movie.uniqueKey
                        val cleanYear = formatCleanYear(movie.year)
                        val cleanRating = formatCleanRating(movie.rating)
                        val inWl = movie.uniqueKey in vodWatchlistKeys
                        val movProg = state.watchProgress[movie.uniqueKey]
                        TvFocusCard(
                            onClick = { vm.openVodDetails(movie) },
                            onLongClick = { vm.toggleWatchlistVod(movie) },
                            onFocused = { vm.selectVod(movie) },
                            selected = selected,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(158.dp)
                                        .background(NavyDeep),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (movie.posterUrl.isBlank()) {
                                        Icon(Icons.Default.Movie, contentDescription = null, tint = TextMuted.copy(alpha = 0.45f), modifier = Modifier.size(40.dp))
                                    } else {
                                        AsyncImage(
                                            model = movie.posterUrl,
                                            contentDescription = movie.name,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                    if (cleanYear.isNotEmpty()) {
                                        Text(
                                            text = cleanYear,
                                            color = Color.White,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier
                                                .align(Alignment.TopStart)
                                                .padding(5.dp)
                                                .background(Color.Black.copy(alpha = 0.74f), RoundedCornerShape(6.dp))
                                                .padding(horizontal = 5.dp, vertical = 2.dp)
                                        )
                                    }
                                    if (cleanRating.isNotEmpty()) {
                                        Text(
                                            text = "★ $cleanRating",
                                            color = RoyalGoldLight,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(5.dp)
                                                .background(Color.Black.copy(alpha = 0.76f), RoundedCornerShape(6.dp))
                                                .padding(horizontal = 5.dp, vertical = 2.dp)
                                        )
                                    }
                                    if (movie.isSeries) {
                                        Text(
                                            text = Loc.t("Series", lang),
                                            color = Color.White,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            modifier = Modifier
                                                .align(Alignment.BottomStart)
                                                .padding(5.dp)
                                                .background(TurqAccent.copy(alpha = 0.92f), RoundedCornerShape(5.dp))
                                                .padding(horizontal = 5.dp, vertical = 2.dp)
                                        )
                                    }
                                    if (inWl) {
                                        Text(
                                            text = "🔖",
                                            fontSize = 12.sp,
                                            modifier = Modifier
                                                .align(Alignment.BottomEnd)
                                                .padding(5.dp)
                                                .background(Color.Black.copy(alpha = 0.78f), RoundedCornerShape(5.dp))
                                                .padding(horizontal = 4.dp, vertical = 1.dp)
                                        )
                                    }
                                    if (movProg != null && movProg.progressFraction > 0f) {
                                        LinearProgressIndicator(
                                            progress = { movProg.progressFraction },
                                            color = RoyalGold,
                                            trackColor = Color.Black.copy(alpha = 0.65f),
                                            modifier = Modifier
                                                .align(Alignment.BottomCenter)
                                                .fillMaxWidth()
                                                .height(3.dp)
                                        )
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(44.dp)
                                        .padding(horizontal = 8.dp, vertical = 5.dp),
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    Text(
                                        text = movie.name,
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        lineHeight = 15.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                    if (state.vodHasMore || state.vodLoadingMore) {
                        item(key = "vod_load_more", span = { GridItemSpan(maxLineSpan) }) {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                if (state.vodLoadingMore) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(20.dp), strokeWidth = 2.2.dp)
                                        Text(Loc.t("Loading more...", lang), color = RoyalGoldLight, fontSize = 13.sp)
                                    }
                                } else {
                                    TvActionButton(
                                        text = "${Loc.t("Load More", lang)} (${state.vodItems.size}+)",
                                        accentColor = NavySurface,
                                        onClick = { vm.loadMoreVod() }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ==================== 4. SERIES + FIX #9 LIVE AUTOCOMPLETE SUGGESTIONS ====================

@Composable
private fun SeriesWorkspace(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    val connectedServers = state.servers.filter { it.connected }
    val activeServer = connectedServers.firstOrNull { it.profile.id == state.activeServerId }
        ?: connectedServers.firstOrNull()
    if (activeServer == null) {
        EmptyStatePrompt(Loc.t("Connect a server first", lang), Loc.t("Servers", lang)) { vm.setSection(MainSection.SERVERS) }
        return
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (connectedServers.size > 1) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(connectedServers, key = { idx, s -> "sersrv_${idx}_${s.profile.id}" }) { _, srv ->
                        TvActionButton(
                            text = srv.profile.name,
                            accentColor = if (srv.profile.id == activeServer.profile.id) TurqAccent else NavySurface,
                            onClick = { vm.selectActiveServer(srv.profile.id) }
                        )
                    }
                }
            }
            OutlinedTextField(
                value = state.seriesSearchQuery,
                onValueChange = { vm.onSeriesSearchQueryChanged(it) },
                placeholder = { Text(Loc.t("Search series...", lang), color = TextMuted, fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = RoyalGold, modifier = Modifier.size(18.dp)) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = RoyalGold,
                    unfocusedBorderColor = NavyBorder,
                    focusedTextColor = Color.White,
                    unfocusedTextColor = TextPrimary
                ),
                modifier = Modifier.weight(1f).height(46.dp)
            )
            if (state.seriesSearchQuery.isNotEmpty()) {
                TvActionButton(
                    text = Loc.t("Clear", lang),
                    icon = Icons.Default.Close,
                    accentColor = NavySurface,
                    onClick = { vm.onSeriesSearchQueryChanged("") }
                )
            }
            val serWlCount = remember(state.watchlist, state.watchProgress) { vm.getUnifiedSeriesWatchlist().size }
            TvActionButton(
                text = if (serWlCount > 0) "★ ${Loc.t("Watchlist", lang)} ($serWlCount)" else "★ ${Loc.t("Watchlist", lang)}",
                accentColor = if (state.seriesWatchlistOnly) RoyalGold else NavySurface,
                contentColor = if (state.seriesWatchlistOnly) NavyDeep else Color.White,
                onClick = { vm.toggleSeriesWatchlistMode() }
            )
            TvActionButton(
                text = Loc.t("Search", lang),
                accentColor = RoyalGold,
                contentColor = NavyDeep,
                onClick = { vm.loadSeries(state.seriesCategoryId, state.seriesSearchQuery) }
            )
        }

        if (state.seriesSearchQuery.trim().length >= 2 && (state.seriesSuggestions.isNotEmpty() || state.seriesSearching)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(NavyPanel, RoundedCornerShape(12.dp))
                    .border(1.dp, RoyalGold.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = if (state.seriesSearching && state.seriesSuggestions.isEmpty()) Loc.t("Searching...", lang)
                        else "${Loc.t("Suggestions", lang)} (${state.seriesSuggestions.size})",
                        color = RoyalGoldLight,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    if (state.seriesSearching) {
                        CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(12.dp), strokeWidth = 1.8.dp)
                    }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(state.seriesSuggestions, key = { idx, s -> "ssug_${idx}_${s.uniqueKey}" }) { _, series ->
                        TvFocusCardStateful(
                            onClick = { vm.openSeriesDetails(series) },
                            modifier = Modifier.width(210.dp)
                        ) { focused ->
                            Row(
                                modifier = Modifier.padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                AsyncImage(
                                    model = series.posterUrl,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(36.dp, 50.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(NavyDeep)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    TvMarqueeText(
                                        text = series.name,
                                        isFocused = focused,
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    if (series.rating.isNotBlank()) {
                                        Text("★ ${series.rating}", color = RoyalGold, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (activeServer.seriesCategories.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item(key = "series_all") {
                    TvActionButton(
                        text = Loc.t("All Categories", lang),
                        accentColor = if (state.seriesCategoryId == "*") TurqAccent else NavySurface,
                        onClick = { vm.loadSeries("*", "") }
                    )
                }
                itemsIndexed(activeServer.seriesCategories, key = { idx, c -> "${idx}_${c.id}" }) { _, cat ->
                    TvActionButton(
                        text = cat.name,
                        accentColor = if (state.seriesCategoryId == cat.id) TurqAccent else NavySurface,
                        onClick = { vm.loadSeries(cat.id, "") }
                    )
                }
            }
        }

        val seriesWatchlist = remember(state.watchlist, state.watchProgress, state.seriesSearchQuery) {
            vm.getUnifiedSeriesWatchlist(state.seriesSearchQuery)
        }
        val seriesWatchlistKeys = remember(state.watchlist) { state.watchlist.asSequence().filter { it.mediaType == "series" }.map { it.mediaKey }.toSet() }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (state.seriesWatchlistOnly) {
                if (seriesWatchlist.isEmpty()) {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text("★ ${Loc.t("Your Watchlist is empty", lang)}", color = TextMuted, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        TvActionButton(
                            text = Loc.t("Back to Catalog", lang),
                            accentColor = TurqAccent,
                            onClick = { vm.toggleSeriesWatchlistMode() }
                        )
                    }
                } else {
                    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "★ ${Loc.t("Watchlist", lang)} (${seriesWatchlist.size})",
                                color = RoyalGoldLight,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                            Text(
                                text = Loc.t("Click OK to resume · Long-press for details", lang),
                                color = TextMuted,
                                fontSize = 12.sp
                            )
                        }
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = 148.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            contentPadding = PaddingValues(top = 4.dp, bottom = 18.dp),
                            modifier = Modifier.weight(1f).fillMaxWidth()
                        ) {
                            itemsIndexed(seriesWatchlist, key = { idx, wl -> "swlg_${idx}_${wl.mediaKey}" }) { _, wl ->
                                val latest = remember(state.watchProgress, wl.mediaKey) {
                                    vm.getSeriesLatestProgress(wl.serverId, wl.itemId)
                                }
                                val cleanYear = formatCleanYear(wl.year)
                                val cleanRating = formatCleanRating(wl.rating)
                                TvFocusCard(
                                    onClick = { vm.openWatchlistSeries(wl, forceDetails = false) },
                                    onLongClick = { vm.openWatchlistSeries(wl, forceDetails = true) },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(164.dp)
                                                .background(NavyDeep),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (wl.posterUrl.isBlank()) {
                                                Icon(Icons.Default.Tv, contentDescription = null, tint = TextMuted.copy(alpha = 0.45f), modifier = Modifier.size(40.dp))
                                            } else {
                                                AsyncImage(
                                                    model = wl.posterUrl,
                                                    contentDescription = wl.title,
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier.fillMaxSize()
                                                )
                                            }
                                            if (cleanYear.isNotEmpty()) {
                                                Text(
                                                    text = cleanYear,
                                                    color = Color.White,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    modifier = Modifier
                                                        .align(Alignment.TopStart)
                                                        .padding(5.dp)
                                                        .background(Color.Black.copy(alpha = 0.74f), RoundedCornerShape(6.dp))
                                                        .padding(horizontal = 5.dp, vertical = 2.dp)
                                                )
                                            }
                                            Text(
                                                text = if (cleanRating.isNotEmpty()) "★ $cleanRating" else "★",
                                                color = RoyalGoldLight,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.ExtraBold,
                                                modifier = Modifier
                                                    .align(Alignment.TopEnd)
                                                    .padding(5.dp)
                                                    .background(Color.Black.copy(alpha = 0.78f), RoundedCornerShape(6.dp))
                                                    .padding(horizontal = 5.dp, vertical = 2.dp)
                                            )
                                            if (latest != null && latest.positionMs > 10_000L) {
                                                val sec = latest.positionMs / 1000L
                                                val m = sec / 60L
                                                val s = sec % 60L
                                                Text(
                                                    text = "▶ S%02dE%02d · %d:%02d".format(latest.seasonNumber, latest.episodeNumber, m, s),
                                                    color = NavyDeep,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Black,
                                                    modifier = Modifier
                                                        .align(Alignment.BottomStart)
                                                        .padding(start = 5.dp, bottom = 9.dp)
                                                        .background(RoyalGold, RoundedCornerShape(5.dp))
                                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
                                                LinearProgressIndicator(
                                                    progress = { latest.progressFraction },
                                                    color = RoyalGold,
                                                    trackColor = Color.Black.copy(alpha = 0.65f),
                                                    modifier = Modifier
                                                        .align(Alignment.BottomCenter)
                                                        .fillMaxWidth()
                                                        .height(4.dp)
                                                )
                                            }
                                        }
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(44.dp)
                                                .padding(horizontal = 8.dp, vertical = 5.dp),
                                            contentAlignment = Alignment.CenterStart
                                        ) {
                                            Text(
                                                text = wl.title,
                                                color = Color.White,
                                                fontSize = 13.sp,
                                                lineHeight = 15.sp,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else if (state.seriesLoading) {
                CircularProgressIndicator(color = RoyalGold, modifier = Modifier.align(Alignment.Center))
            } else if (state.seriesItems.isEmpty()) {
                Text(Loc.t("No series available on this server", lang), color = TextMuted, modifier = Modifier.align(Alignment.Center))
            } else {
                val seriesGridState = rememberLazyGridState()
                LaunchedEffect(state.seriesCategoryId, state.activeServerId) {
                    seriesGridState.scrollToItem(0)
                }
                val nearBottom by remember(state.seriesItems.size) {
                    derivedStateOf {
                        val lastIdx = seriesGridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                        state.seriesItems.isNotEmpty() && lastIdx >= state.seriesItems.size - 8
                    }
                }
                LaunchedEffect(nearBottom, state.seriesHasMore, state.seriesLoadingMore) {
                    if (nearBottom && state.seriesHasMore && !state.seriesLoadingMore) {
                        vm.loadMoreSeries()
                    }
                }
                LazyVerticalGrid(
                    state = seriesGridState,
                    columns = GridCells.Adaptive(minSize = 138.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(top = 4.dp, bottom = 18.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    if (state.seriesSearchQuery.isBlank() && seriesWatchlist.isNotEmpty()) {
                        item(key = "ser_wl_shelf", span = { GridItemSpan(maxLineSpan) }) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                itemsIndexed(seriesWatchlist, key = { idx, w -> "swl_${idx}_${w.mediaKey}" }) { _, wl ->
                                    val latest = vm.getSeriesLatestProgress(wl.serverId, wl.itemId)
                                    TvFocusCard(
                                        onClick = { vm.openWatchlistSeries(wl, forceDetails = false) },
                                        onLongClick = { vm.openWatchlistSeries(wl, forceDetails = true) },
                                        modifier = Modifier.width(205.dp)
                                    ) {
                                        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            val tagTxt = if (latest != null && latest.positionMs > 10_000L) {
                                                "▶ S%02dE%02d · %d:%02d".format(latest.seasonNumber, latest.episodeNumber, latest.positionMs / 60_000L, (latest.positionMs / 1000L) % 60L)
                                            } else "★ ${Loc.t("Watchlist", lang)}"
                                            Text(tagTxt, color = if (latest != null) RoyalGoldLight else TurqBright, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
                                            Text(wl.title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            if (latest != null && latest.progressFraction > 0f) {
                                                LinearProgressIndicator(
                                                    progress = { latest.progressFraction },
                                                    color = RoyalGold,
                                                    trackColor = NavyDeep,
                                                    modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp))
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    itemsIndexed(state.seriesItems, key = { idx, s -> "${idx}_${s.uniqueKey}" }) { _, series ->
                        val selected = state.selectedSeries?.uniqueKey == series.uniqueKey
                        val cleanYear = formatCleanYear(series.year)
                        val cleanRating = formatCleanRating(series.rating)
                        val inWl = series.uniqueKey in seriesWatchlistKeys
                        val serProg = remember(state.watchProgress, series.uniqueKey) {
                            vm.getSeriesLatestProgress(series.serverId, series.id)
                        }
                        TvFocusCard(
                            onClick = { vm.openSeriesDetails(series) },
                            onLongClick = { vm.toggleWatchlistSeries(series) },
                            selected = selected,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(158.dp)
                                        .background(NavyDeep),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (series.posterUrl.isBlank()) {
                                        Icon(Icons.Default.Tv, contentDescription = null, tint = TextMuted.copy(alpha = 0.45f), modifier = Modifier.size(40.dp))
                                    } else {
                                        AsyncImage(
                                            model = series.posterUrl,
                                            contentDescription = series.name,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                    if (cleanYear.isNotEmpty()) {
                                        Text(
                                            text = cleanYear,
                                            color = Color.White,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier
                                                .align(Alignment.TopStart)
                                                .padding(5.dp)
                                                .background(Color.Black.copy(alpha = 0.74f), RoundedCornerShape(6.dp))
                                                .padding(horizontal = 5.dp, vertical = 2.dp)
                                        )
                                    }
                                    if (cleanRating.isNotEmpty()) {
                                        Text(
                                            text = "★ $cleanRating",
                                            color = RoyalGoldLight,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(5.dp)
                                                .background(Color.Black.copy(alpha = 0.76f), RoundedCornerShape(6.dp))
                                                .padding(horizontal = 5.dp, vertical = 2.dp)
                                        )
                                    }
                                    if (inWl) {
                                        Text(
                                            text = "🔖",
                                            fontSize = 12.sp,
                                            modifier = Modifier
                                                .align(Alignment.BottomEnd)
                                                .padding(5.dp)
                                                .background(Color.Black.copy(alpha = 0.78f), RoundedCornerShape(5.dp))
                                                .padding(horizontal = 4.dp, vertical = 1.dp)
                                        )
                                    }
                                    if (serProg != null && serProg.progressFraction > 0f) {
                                        LinearProgressIndicator(
                                            progress = { serProg.progressFraction },
                                            color = RoyalGold,
                                            trackColor = Color.Black.copy(alpha = 0.65f),
                                            modifier = Modifier
                                                .align(Alignment.BottomCenter)
                                                .fillMaxWidth()
                                                .height(3.dp)
                                        )
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(44.dp)
                                        .padding(horizontal = 8.dp, vertical = 5.dp),
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    Text(
                                        text = series.name,
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        lineHeight = 15.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                    if (state.seriesHasMore || state.seriesLoadingMore) {
                        item(key = "series_load_more", span = { GridItemSpan(maxLineSpan) }) {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                if (state.seriesLoadingMore) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(20.dp), strokeWidth = 2.2.dp)
                                        Text(Loc.t("Loading more...", lang), color = RoyalGoldLight, fontSize = 13.sp)
                                    }
                                } else {
                                    TvActionButton(
                                        text = "${Loc.t("Load More", lang)} (${state.seriesItems.size}+)",
                                        accentColor = NavySurface,
                                        onClick = { vm.loadMoreSeries() }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ==================== 5. RADIO WORKSPACE (FIX #4) ====================

@Composable
private fun RadioWorkspace(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    val activeServer = state.servers.firstOrNull { it.profile.id == state.activeServerId && it.connected }
        ?: state.servers.firstOrNull { it.connected }
    if (activeServer == null) {
        EmptyStatePrompt(Loc.t("Connect a server first", lang), Loc.t("Servers", lang)) { vm.setSection(MainSection.SERVERS) }
        return
    }

    val stations = remember(state.activeServerId, state.selectedRadioCategoryId, state.radioSearchQuery, activeServer.radioChannels) {
        vm.getDisplayedRadioStations()
    }
    val pState by vm.player.state.collectAsState()

    if (activeServer.radioChannels.isEmpty()) {
        EmptyStatePrompt(Loc.t("No radio stations found", lang), Loc.t("Live TV", lang)) {
            vm.setSection(MainSection.LIVE_TV)
        }
        return
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = state.radioSearchQuery,
                onValueChange = { vm.setRadioSearch(it) },
                placeholder = { Text(Loc.t("Search radio...", lang), color = TextMuted, fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Default.Radio, contentDescription = null, tint = TurqBright) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = RoyalGold,
                    unfocusedBorderColor = NavyBorder,
                    focusedTextColor = Color.White,
                    unfocusedTextColor = TextPrimary
                ),
                modifier = Modifier.weight(1f).height(52.dp)
            )
            if (state.radioSearchQuery.isNotEmpty()) {
                TvActionButton(
                    text = Loc.t("Clear", lang),
                    icon = Icons.Default.Close,
                    accentColor = NavySurface,
                    onClick = { vm.setRadioSearch("") }
                )
            }
        }

        Row(modifier = Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // Left: Radio Country/Category Column (instant focus-switch!)
            LazyColumn(
                modifier = Modifier
                    .width(200.dp)
                    .fillMaxHeight()
                    .background(NavyPanel, RoundedCornerShape(12.dp))
                    .border(1.dp, NavyBorder.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                item(key = "rad_all") {
                    TvFocusCardStateful(
                        onClick = { vm.selectRadioCategory("*") },
                        onFocused = { vm.selectRadioCategory("*") },
                        selected = state.selectedRadioCategoryId == "*",
                        modifier = Modifier.fillMaxWidth()
                    ) { focused ->
                        TvMarqueeText(
                            text = "${Loc.t("All Stations", lang)} (${activeServer.radioChannels.size})",
                            isFocused = focused,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
                        )
                    }
                }
                itemsIndexed(activeServer.radioCategories, key = { idx, c -> "${idx}_${c.id}" }) { _, cat ->
                    TvFocusCardStateful(
                        onClick = { vm.selectRadioCategory(cat.id) },
                        onFocused = { vm.selectRadioCategory(cat.id) },
                        selected = state.selectedRadioCategoryId == cat.id,
                        modifier = Modifier.fillMaxWidth()
                    ) { focused ->
                        TvMarqueeText(
                            text = cat.name,
                            isFocused = focused,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
                        )
                    }
                }
            }

            // Middle: Stations list
            Column(
                modifier = Modifier
                    .weight(1.2f)
                    .fillMaxHeight()
                    .background(NavyPanel, RoundedCornerShape(12.dp))
                    .border(1.dp, NavyBorder.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "${stations.size} ${Loc.t("Radio Stations", lang)}",
                    color = RoyalGoldLight,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 6.dp)
                )
                LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(stations, key = { idx, st -> "${idx}_${st.uniqueKey}" }) { _, station ->
                        val isPlaying = state.playingRadioStation?.uniqueKey == station.uniqueKey
                        val isFav = station.uniqueKey in state.favorites
                        TvFocusCardStateful(
                            onClick = { vm.playRadioStation(station) },
                            selected = isPlaying,
                            modifier = Modifier.fillMaxWidth()
                        ) { focused ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = if (isPlaying) Icons.Default.GraphicEq else Icons.Default.Radio,
                                    contentDescription = null,
                                    tint = if (isPlaying) RoyalGold else TurqBright,
                                    modifier = Modifier.size(22.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    TvMarqueeText(
                                        text = station.name,
                                        isFocused = focused,
                                        color = Color.White,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(station.categoryName, color = TextMuted, fontSize = 12.sp)
                                }
                                if (isFav) Text("★", color = RoyalGold, fontSize = 14.sp)
                            }
                        }
                    }
                }
            }

            // Right: Radio Now Playing Card
            val playing = state.playingRadioStation
            Column(
                modifier = Modifier
                    .weight(0.95f)
                    .fillMaxHeight()
                    .background(NavyPanel, RoundedCornerShape(12.dp))
                    .border(1.5.dp, RoyalGold.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(116.dp)
                        .clip(CircleShape)
                        .background(NavySurface)
                        .border(2.dp, if (playing != null) RoyalGold else NavyBorder, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    if (!playing?.logoUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = playing?.logoUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.size(84.dp)
                        )
                    } else {
                        Icon(
                            imageVector = if (playing != null) Icons.Default.GraphicEq else Icons.Default.Radio,
                            contentDescription = null,
                            tint = if (playing != null) RoyalGold else TextMuted,
                            modifier = Modifier.size(54.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
                if (playing != null) {
                    Text(
                        text = when {
                            pState.errorMessage != null -> Loc.t(pState.errorMessage ?: "", lang)
                            pState.isReconnecting -> Loc.t("Reconnecting...", lang)
                            pState.isBuffering -> Loc.t("Loading...", lang)
                            else -> "● ${Loc.t("Now Playing", lang)}"
                        },
                        color = TurqBright,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = playing.name,
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Black,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = playing.categoryName,
                        color = RoyalGoldLight,
                        fontSize = 13.sp
                    )
                    Spacer(modifier = Modifier.height(18.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TvActionButton(
                            text = Loc.t("Stop", lang),
                            icon = Icons.Default.Stop,
                            accentColor = DangerRed,
                            onClick = { vm.stopRadio() }
                        )
                        TvActionButton(
                            text = if (playing.uniqueKey in state.favorites) "★" else "☆",
                            accentColor = NavySurface,
                            onClick = { vm.toggleFavorite(playing) }
                        )
                    }
                } else {
                    Text(
                        text = Loc.t("Radio", lang),
                        color = TextSecondary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

// ==================== 6. FAVORITES WORKSPACE ====================

@Composable
private fun FavoritesWorkspace(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    val favChannels = remember(state.favorites, state.servers) { vm.getFavoriteChannels() }

    if (favChannels.isEmpty()) {
        EmptyStatePrompt(Loc.t("No favorites yet", lang), Loc.t("Live TV", lang)) {
            vm.setSection(MainSection.LIVE_TV)
        }
        return
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 230.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        itemsIndexed(favChannels, key = { idx, ch -> "${idx}_${ch.uniqueKey}" }) { _, ch ->
            TvFocusCardStateful(
                onClick = {
                    if (ch.isRadio) {
                        vm.setSection(MainSection.RADIO)
                        vm.playRadioStation(ch)
                    } else {
                        vm.playChannel(ch, goFullscreen = true)
                    }
                },
                onLongClick = { if (!ch.isRadio) vm.openChannelContextMenu(ch) },
                modifier = Modifier.fillMaxWidth()
            ) { focused ->
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(if (ch.isRadio) "📻" else "★", color = RoyalGold, fontSize = 18.sp)
                    Column(modifier = Modifier.weight(1f)) {
                        TvMarqueeText(
                            text = ch.name,
                            isFocused = focused,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        Text(ch.categoryName, color = TextMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Icon(Icons.Default.PlayArrow, contentDescription = null, tint = TurqBright)
                }
            }
        }
    }
}


// ==================== 6B. HISTORY / RECENT CHANNELS WORKSPACE (v2.0) ====================

@Composable
private fun HistoryWorkspace(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    val recentChannels = remember(state.recentChannelKeys, state.servers) { vm.getRecentChannels() }

    if (recentChannels.isEmpty()) {
        EmptyStatePrompt(Loc.t("No recent channels", lang), Loc.t("Live TV", lang)) {
            vm.setSection(MainSection.LIVE_TV)
        }
        return
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "${Loc.t("Recent Channels", lang)} (${recentChannels.size})",
                color = RoyalGoldLight,
                fontSize = 16.sp,
                fontWeight = FontWeight.ExtraBold
            )
            if (state.previousChannelKey != null) {
                TvActionButton(
                    text = Loc.t("Previous Channel", lang),
                    icon = Icons.Default.History,
                    accentColor = TurqAccent,
                    onClick = { vm.switchToPreviousChannel() }
                )
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 230.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f)
        ) {
            itemsIndexed(recentChannels, key = { idx, ch -> "hist_${idx}_${ch.uniqueKey}" }) { _, ch ->
                TvFocusCardStateful(
                    onClick = { vm.playChannel(ch, goFullscreen = true) },
                    onLongClick = { vm.openChannelContextMenu(ch) },
                    modifier = Modifier.fillMaxWidth()
                ) { focused ->
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(Icons.Default.History, contentDescription = null, tint = RoyalGold, modifier = Modifier.size(20.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            TvMarqueeText(
                                text = ch.name,
                                isFocused = focused,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp
                            )
                            Text(ch.categoryName, color = TextMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Icon(Icons.Default.PlayArrow, contentDescription = null, tint = TurqBright)
                    }
                }
            }
        }
    }
}

// ==================== 7. RECORDINGS WORKSPACE ====================

@Composable
private fun RecordingsWorkspace(
    vm: AppViewModel,
    recState: ActiveRecordingState,
    files: List<RecordingFileItem>,
    lang: String
) {
    val dateFmt = remember { SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()) }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (recState.isRecording) {
            val mb = String.format(Locale.US, "%.1f MB", recState.bytesWritten / (1024.0 * 1024.0))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(DangerRed.copy(alpha = 0.25f), RoundedCornerShape(14.dp))
                    .border(1.5.dp, DangerRed, RoundedCornerShape(14.dp))
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text("● ${Loc.t("Recording...", lang)}", color = Color(0xFFFECACA), fontWeight = FontWeight.Black, fontSize = 14.sp)
                    Text("${recState.channelName}  ·  $mb", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
                TvActionButton(
                    text = Loc.t("Stop Recording", lang),
                    icon = Icons.Default.Stop,
                    accentColor = DangerRed,
                    onClick = { vm.stopRecording() }
                )
            }
        }

        if (!recState.isRecording && !recState.error.isNullOrBlank()) {
            Text(
                text = "⚠ ${recState.channelName}: ${Loc.t(recState.error.orEmpty(), lang)}",
                color = Color(0xFFFCA5A5),
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(DangerRed.copy(alpha = 0.22f), RoundedCornerShape(10.dp))
                    .border(1.dp, DangerRed.copy(alpha = 0.7f), RoundedCornerShape(10.dp))
                    .padding(12.dp)
            )
        }

        val schedList = vm.ui.collectAsState().value.scheduledRecordings
        val remList = vm.ui.collectAsState().value.reminders
        if (schedList.isNotEmpty() || remList.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(schedList, key = { idx, s -> "sch_${idx}_${s.id}" }) { _, s ->
                    TvActionButton(
                        text = if (s.problem.isEmpty()) "⏺ ${s.programTitle.take(18)} (${dateFmt.format(Date(s.startUtcMs))}) ✕"
                        else "⚠ ${s.programTitle.take(18)} (${dateFmt.format(Date(s.startUtcMs))}): ${Loc.t(s.problem, lang)} ✕",
                        accentColor = if (s.problem.isEmpty()) DangerRed.copy(alpha = 0.75f) else NavySurface,
                        onClick = { vm.cancelScheduledRecording(s.id) }
                    )
                }
                itemsIndexed(remList, key = { idx, r -> "rem_${idx}_${r.id}" }) { _, r ->
                    TvActionButton(
                        text = "🔔 ${r.programTitle.take(18)} (${dateFmt.format(Date(r.startUtcMs))}) ✕",
                        accentColor = TurqAccent,
                        onClick = { vm.cancelReminder(r.id) }
                    )
                }
            }
        }

        if (files.isEmpty()) {
            EmptyStatePrompt(Loc.t("No recordings yet", lang), Loc.t("Live TV", lang)) {
                vm.setSection(MainSection.LIVE_TV)
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                itemsIndexed(files, key = { idx, item -> "${idx}_${item.filePath}" }) { _, item ->
                    val mb = String.format(Locale.US, "%.1f MB", item.sizeBytes / (1024.0 * 1024.0))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(NavyPanel, RoundedCornerShape(14.dp))
                            .border(1.dp, NavyBorder.copy(alpha = 0.8f), RoundedCornerShape(14.dp))
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(Icons.Default.Movie, contentDescription = null, tint = RoyalGold, modifier = Modifier.size(28.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.channelName, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            Text("${dateFmt.format(Date(item.lastModifiedMs))}  ·  $mb", color = TextMuted, fontSize = 13.sp)
                        }
                        TvActionButton(
                            text = Loc.t("Play Recording", lang),
                            icon = Icons.Default.PlayArrow,
                            accentColor = RoyalGold,
                            contentColor = NavyDeep,
                            onClick = { vm.playRecording(item) }
                        )
                        TvActionButton(
                            text = Loc.t("Delete", lang),
                            icon = Icons.Default.Delete,
                            accentColor = DangerRed.copy(alpha = 0.8f),
                            onClick = { vm.askToDeleteRecording(item) }
                        )
                    }
                }
            }
        }
    }
}

// ==================== 8. SERVERS MANAGER WORKSPACE ====================

@Composable
private fun ServersWorkspace(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TvActionButton(
                text = Loc.t("Add Server", lang),
                icon = Icons.Default.Add,
                accentColor = RoyalGold,
                contentColor = NavyDeep,
                onClick = { vm.openAddServer() }
            )
            TvActionButton(
                text = Loc.t("Add via Phone QR", lang),
                icon = Icons.Default.QrCode2,
                accentColor = NavySurface,
                onClick = { vm.openQrPairingDialog() }
            )
            if (state.servers.isNotEmpty()) {
                TvActionButton(
                    text = Loc.t("Connect All", lang),
                    icon = Icons.Default.Link,
                    accentColor = TurqAccent,
                    onClick = { vm.connectAllServers() }
                )
            }
        }

        if (state.servers.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(Loc.t("No servers configured", lang), color = TextSecondary, fontSize = 15.sp)
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                itemsIndexed(state.servers, key = { idx, st -> "${idx}_${st.profile.id}" }) { _, st ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(NavyPanel, RoundedCornerShape(14.dp))
                            .border(
                                1.4.dp,
                                if (st.connected) TurqBright.copy(alpha = 0.85f) else NavyBorder,
                                RoundedCornerShape(14.dp)
                            )
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = st.profile.name,
                                    color = Color.White,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                                Text(
                                    text = "${st.profile.type.name}  ·  ${Loc.t(st.statusText, lang)}" +
                                        if (st.expiryText.isNotBlank()) "  ·  ${Loc.t("Expires", lang)}: ${st.expiryText}" else "",
                                    color = if (st.connected) TurqBright else TextSecondary,
                                    fontSize = 13.sp
                                )
                            }
                            if (st.busy) {
                                val pct = (st.connectProgress.coerceIn(0.05f, 1.0f) * 100).toInt()
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text("$pct%", color = RoyalGoldLight, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
                                    CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp)
                                }
                            }
                        }
                        if (st.busy) {
                            LinearProgressIndicator(
                                progress = { st.connectProgress.coerceIn(0.05f, 1.0f) },
                                color = RoyalGold,
                                trackColor = NavyDeep,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(4.dp))
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!st.connected) {
                                TvActionButton(
                                    text = Loc.t("Connect", lang),
                                    icon = Icons.Default.Link,
                                    accentColor = TurqAccent,
                                    enabled = !st.busy,
                                    onClick = { vm.connectServer(st.profile.id, autoOpenLastChannel = true) }
                                )
                            } else {
                                TvActionButton(
                                    text = Loc.t("Disconnect", lang),
                                    icon = Icons.Default.LinkOff,
                                    accentColor = NavySurface,
                                    onClick = { vm.disconnectServer(st.profile.id) }
                                )
                            }
                            TvActionButton(
                                text = Loc.t("Edit", lang),
                                icon = Icons.Default.Edit,
                                accentColor = NavySurface,
                                onClick = { vm.openEditServer(st.profile) }
                            )
                            TvActionButton(
                                text = Loc.t("Delete", lang),
                                icon = Icons.Default.Delete,
                                accentColor = DangerRed.copy(alpha = 0.8f),
                                onClick = { vm.askToDeleteServer(st.profile) }
                            )
                        }
                    }
                }
            }
        }
    }
}

// ==================== 9. SETTINGS, EPG SYNC & APK AUTO-UPDATER ====================

@Composable
private fun SettingsWorkspace(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SettingsCard(title = Loc.t("Themes", lang)) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(AppThemePreset.entries, key = { idx, p -> "${idx}_${p.id}" }) { _, preset ->
                    val isSel = preset.id.equals(state.themeId, ignoreCase = true)
                    TvActionButton(
                        text = preset.displayTitle(lang),
                        icon = Icons.Default.Palette,
                        accentColor = if (isSel) RoyalGold else NavySurface,
                        contentColor = if (isSel) NavyDeep else Color.White,
                        onClick = { vm.setTheme(preset.id) }
                    )
                }
            }
        }

        SettingsCard(title = Loc.t("Language", lang)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvActionButton(
                    text = "English",
                    icon = Icons.Default.Language,
                    accentColor = if (lang == "en") RoyalGold else NavySurface,
                    contentColor = if (lang == "en") NavyDeep else Color.White,
                    onClick = { vm.setLanguage("en") }
                )
                TvActionButton(
                    text = "עברית",
                    icon = Icons.Default.Language,
                    accentColor = if (lang == "he") RoyalGold else NavySurface,
                    contentColor = if (lang == "he") NavyDeep else Color.White,
                    onClick = { vm.setLanguage("he") }
                )
            }
        }

        SettingsCard(title = Loc.t("Text Size", lang)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(false to "Normal", true to "Large").forEach { (large, name) ->
                    val chosen = state.appSettings.largeText == large
                    TvActionButton(
                        text = Loc.t(name, lang),
                        accentColor = if (chosen) RoyalGold else NavySurface,
                        contentColor = if (chosen) NavyDeep else Color.White,
                        onClick = { vm.updatePlayerSettings { it.copy(largeText = large) } }
                    )
                }
            }
        }

        // Sleep Timer Card (v2.0)
        SettingsCard(
            title = Loc.t("Sleep Timer", lang) + if (state.sleepTimerRemainingMin > 0) " · ${state.sleepTimerRemainingMin} ${Loc.t("min", lang)}" else ""
        ) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val options = listOf(0, 15, 30, 45, 60, 90, 120)
                itemsIndexed(options, key = { _, m -> "st_$m" }) { _, mins ->
                    val isSel = (mins == 0 && state.sleepTimerRemainingMin == 0) ||
                        (mins > 0 && state.sleepTimerRemainingMin in (mins - 5)..mins)
                    TvActionButton(
                        text = if (mins == 0) Loc.t("Off", lang) else "$mins ${Loc.t("min", lang)}",
                        accentColor = if (isSel) RoyalGold else NavySurface,
                        contentColor = if (isSel) NavyDeep else Color.White,
                        onClick = { vm.setSleepTimerMinutes(mins) }
                    )
                }
            }
        }

        // Advanced Player Settings Card (v2.0: AFR, Buffer, Decoder, Tunneling, Passthrough, Audio Offset, Global UA)
        SettingsCard(title = Loc.t("Player Settings", lang)) {
            val s = state.appSettings
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${Loc.t("Buffer Size", lang)}:", color = TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                listOf("small" to Loc.t("Small", lang), "medium" to Loc.t("Medium", lang), "large" to Loc.t("Large", lang)).forEach { (id, lbl) ->
                    TvActionButton(
                        text = lbl,
                        accentColor = if (s.bufferSize == id) TurqAccent else NavySurface,
                        onClick = { vm.updatePlayerSettings { it.copy(bufferSize = id) } }
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${Loc.t("Decoder", lang)}:", color = TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                listOf("hardware" to Loc.t("Hardware", lang), "software" to Loc.t("Software", lang)).forEach { (id, lbl) ->
                    TvActionButton(
                        text = lbl,
                        accentColor = if (s.decoderMode == id) TurqAccent else NavySurface,
                        onClick = { vm.updatePlayerSettings { it.copy(decoderMode = id) } }
                    )
                }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item(key = "ps_afr") {
                    TvActionButton(
                        text = (if (s.enableAfr) "✓ " else "") + Loc.t("Auto Frame Rate (AFR)", lang),
                        accentColor = if (s.enableAfr) TurqAccent else NavySurface,
                        onClick = { vm.updatePlayerSettings { it.copy(enableAfr = !it.enableAfr) } }
                    )
                }
                item(key = "ps_tun") {
                    TvActionButton(
                        text = (if (s.enableTunneling) "✓ " else "") + Loc.t("Tunneling", lang),
                        accentColor = if (s.enableTunneling) TurqAccent else NavySurface,
                        onClick = { vm.updatePlayerSettings { it.copy(enableTunneling = !it.enableTunneling) } }
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${Loc.t("Audio Offset", lang)}: ${s.audioOffsetMs} ms", color = TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                TvActionButton(text = "-50ms", accentColor = NavySurface, onClick = { vm.updatePlayerSettings { it.copy(audioOffsetMs = (it.audioOffsetMs - 50).coerceAtLeast(-2000)) } })
                TvActionButton(text = "0ms", accentColor = NavySurface, onClick = { vm.updatePlayerSettings { it.copy(audioOffsetMs = 0) } })
                TvActionButton(text = "+50ms", accentColor = NavySurface, onClick = { vm.updatePlayerSettings { it.copy(audioOffsetMs = (it.audioOffsetMs + 50).coerceAtMost(2000)) } })
            }
        }

        // Parental Controls Card (v2.0)
        SettingsCard(title = Loc.t("Parental Controls", lang)) {
            val s = state.appSettings
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TvActionButton(
                    text = if (s.parentalPin.isEmpty()) Loc.t("Set PIN", lang) else "${Loc.t("Set PIN", lang)} (✓)",
                    icon = Icons.Default.Lock,
                    accentColor = if (s.parentalPin.isNotEmpty()) TurqAccent else NavySurface,
                    onClick = { vm.openSetPinDialog() }
                )
                if (s.parentalPin.isNotEmpty()) {
                    TvActionButton(
                        text = (if (s.parentalLockVod) "✓ " else "") + Loc.t("Lock VOD & Series", lang),
                        accentColor = if (s.parentalLockVod) RoyalGold else NavySurface,
                        contentColor = if (s.parentalLockVod) NavyDeep else Color.White,
                        onClick = { vm.toggleLockVod() }
                    )
                    TvActionButton(
                        text = (if (s.parentalLockSettings) "✓ " else "") + Loc.t("Lock Settings", lang),
                        accentColor = if (s.parentalLockSettings) RoyalGold else NavySurface,
                        contentColor = if (s.parentalLockSettings) NavyDeep else Color.White,
                        onClick = { vm.toggleLockSettings() }
                    )
                    if (state.parentalUnlocked) {
                        TvActionButton(
                            text = Loc.t("Lock Now", lang),
                            accentColor = TurqAccent,
                            onClick = { vm.lockNow() }
                        )
                    }
                    TvActionButton(
                        text = Loc.t("Clear PIN", lang),
                        accentColor = DangerRed.copy(alpha = 0.8f),
                        onClick = { vm.clearParentalPin() }
                    )
                }
            }
            Text(
                Loc.t("Single channels are locked from the long-press menu, and groups in Manage Groups", lang),
                color = TextMuted,
                fontSize = 13.sp
            )
        }

        // Backup & Restore Card (v2.0)
        SettingsCard(title = Loc.t("Backup & Restore", lang)) {
            val backupState by vm.backup.state.collectAsState()
            if (backupState.message.isNotBlank()) {
                Text(
                    "${Loc.t(backupState.message, lang)} ${backupState.detail}".trim(),
                    color = RoyalGoldLight,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvActionButton(
                    text = Loc.t("Create Backup", lang),
                    icon = Icons.Default.Backup,
                    accentColor = RoyalGold,
                    contentColor = NavyDeep,
                    onClick = { vm.backup.startCreate() }
                )
                TvActionButton(
                    text = Loc.t("Restore Backup", lang),
                    icon = Icons.Default.Restore,
                    accentColor = TurqAccent,
                    onClick = { vm.backup.startRestore() }
                )
            }
        }

        // System, Boot, Remote Mapping & Recording Folder Card (v2.1)
        SettingsCard(title = Loc.t("Remote Control Mapping", lang)) {
            val s = state.appSettings
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TvActionButton(
                    text = (if (s.autoStartOnBoot) "✓ " else "") + Loc.t("Auto-start on Boot", lang),
                    accentColor = if (s.autoStartOnBoot) TurqAccent else NavySurface,
                    onClick = { vm.toggleAutoStartOnBoot() }
                )
                if (s.autoStartOnBoot && !vm.canStartOnBoot()) {
                    TvActionButton(
                        text = Loc.t("Needs approval in the TV settings", lang),
                        accentColor = DangerRed.copy(alpha = 0.8f),
                        onClick = { vm.askToStartOnBoot() }
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${Loc.t("Right Button (Fullscreen)", lang)}:", color = TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                listOf(
                    "previous_channel" to Loc.t("Previous Channel", lang),
                    "epg_info" to Loc.t("EPG Info Banner", lang),
                    "pip" to Loc.t("PiP", lang)
                ).forEach { (id, lbl) ->
                    TvActionButton(
                        text = lbl,
                        accentColor = if (s.remoteRightAction == id) RoyalGold else NavySurface,
                        contentColor = if (s.remoteRightAction == id) NavyDeep else Color.White,
                        onClick = { vm.updatePlayerSettings { it.copy(remoteRightAction = id) } }
                    )
                }
            }
            var recPathInput by remember(s.recordingFolderPath) { mutableStateOf(s.recordingFolderPath) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = recPathInput,
                    onValueChange = { recPathInput = it },
                    placeholder = { Text(Loc.t("Default Storage", lang) + " (/storage/...)", color = TextMuted, fontSize = 13.sp) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = RoyalGold,
                        unfocusedBorderColor = NavyBorder,
                        focusedTextColor = Color.White,
                        unfocusedTextColor = TextPrimary
                    ),
                    modifier = Modifier.weight(1f).height(50.dp)
                )
                TvActionButton(
                    text = Loc.t("Save", lang),
                    accentColor = TurqAccent,
                    onClick = { vm.setRecordingFolderPath(recPathInput) }
                )
            }
        }

        SettingsCard(title = Loc.t("EPG Sync", lang)) {
            Text(state.epgStatus, color = TurqBright, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TvActionButton(
                    text = Loc.t("Sync EPG Now", lang),
                    icon = Icons.Default.Sync,
                    accentColor = TurqAccent,
                    onClick = { vm.syncEpg(force = true) }
                )
                val activeSrv = state.servers.firstOrNull { it.profile.id == state.activeServerId }
                if (activeSrv != null) {
                    Text("${Loc.t("EPG Offset", lang)}: ${activeSrv.profile.epgOffsetMinutes}m", color = TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    TvActionButton(text = "-30m", accentColor = NavySurface, onClick = { vm.adjustServerEpgOffset(activeSrv.profile.id, -30) })
                    TvActionButton(text = "+30m", accentColor = NavySurface, onClick = { vm.adjustServerEpgOffset(activeSrv.profile.id, +30) })
                }
            }
            var customXmlUrl by remember { mutableStateOf("") }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = customXmlUrl,
                    onValueChange = { customXmlUrl = it },
                    placeholder = { Text(Loc.t("Add Custom XMLTV URL", lang), color = TextMuted, fontSize = 13.sp) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = RoyalGold,
                        unfocusedBorderColor = NavyBorder,
                        focusedTextColor = Color.White,
                        unfocusedTextColor = TextPrimary
                    ),
                    modifier = Modifier.weight(1f).height(50.dp)
                )
                TvActionButton(
                    text = Loc.t("Add", lang),
                    accentColor = RoyalGold,
                    contentColor = NavyDeep,
                    enabled = customXmlUrl.trim().startsWith("http", ignoreCase = true),
                    onClick = {
                        vm.addCustomXmltvUrl(customXmlUrl)
                        customXmlUrl = ""
                    }
                )
            }
            state.appSettings.customXmltvUrls.forEach { url ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        url,
                        color = TextSecondary,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    TvActionButton(
                        text = Loc.t("Remove", lang),
                        accentColor = NavySurface,
                        onClick = { vm.removeCustomXmltvUrl(url) }
                    )
                }
            }
        }

        SettingsCard(title = "${Loc.t("Check for Updates", lang)} · v${BuildConfig.VERSION_NAME}") {
            if (state.updateMessage.isNotBlank()) {
                Text(state.updateMessage, color = RoyalGoldLight, fontSize = 13.sp)
            }
            if (state.updateDownloadPct != null) {
                LinearProgressIndicator(
                    progress = { (state.updateDownloadPct / 100f).coerceIn(0f, 1f) },
                    color = RoyalGold,
                    trackColor = NavyDeep,
                    modifier = Modifier.fillMaxWidth().height(8.dp)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvActionButton(
                    text = if (state.updateChecking) Loc.t("Checking for updates...", lang) else Loc.t("Check for Updates", lang),
                    icon = Icons.Default.SystemUpdate,
                    accentColor = NavySurface,
                    enabled = !state.updateChecking && state.updateDownloadPct == null,
                    onClick = { vm.checkForUpdates(silent = false) }
                )
                if (state.updateInfo?.hasUpdate == true) {
                    TvActionButton(
                        text = "${Loc.t("Download & Install APK", lang)} (v${state.updateInfo.version})",
                        icon = Icons.Default.CheckCircle,
                        accentColor = RoyalGold,
                        contentColor = NavyDeep,
                        enabled = state.updateDownloadPct == null,
                        onClick = { vm.downloadAndInstallApkUpdate() }
                    )
                }
            }
        }

        SettingsCard(title = Loc.t("Android TV Remote", lang)) {
            Text(Loc.t("Arrows move, OK selects, a long press on OK opens recording and archive. In full screen Up and Down change the channel, the arrow to the side of the list opens the channels, and Back closes. In a movie Left and Right move 15 seconds.", lang), color = TextSecondary, fontSize = 13.sp, lineHeight = 20.sp)
        }
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(NavyPanel, RoundedCornerShape(14.dp))
            .border(1.dp, NavyBorder.copy(alpha = 0.85f), RoundedCornerShape(14.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
        content()
    }
}

@Composable
private fun EmptyStatePrompt(message: String, buttonText: String, onClick: () -> Unit) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(message, color = TextSecondary, fontSize = 15.sp)
            TvActionButton(
                text = buttonText,
                accentColor = RoyalGold,
                contentColor = NavyDeep,
                onClick = onClick
            )
        }
    }
}
