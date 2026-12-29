package com.chosenplayer.tv.ui

import android.graphics.Color as AndroidColor
import android.view.KeyEvent
import android.view.LayoutInflater
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.chosenplayer.tv.*
import com.chosenplayer.tv.R
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.model.ChannelItem
import com.chosenplayer.tv.player.ActiveRecordingState
import com.chosenplayer.tv.player.ChosenExoPlayer
import com.chosenplayer.tv.ui.components.TvActionButton
import com.chosenplayer.tv.ui.components.TvFocusCardStateful
import com.chosenplayer.tv.ui.components.TvMarqueeText
import com.chosenplayer.tv.ui.theme.*
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class FullscreenDrawerMode {
    NONE,
    CHANNELS,
    CATEGORIES_AND_CHANNELS
}

@OptIn(UnstableApi::class)
@Composable
fun ExoPlayerSurface(
    chosenPlayer: ChosenExoPlayer,
    resizeMode: Int,
    modifier: Modifier = Modifier
) {
    AndroidView(
        factory = { ctx ->
            val inflated = LayoutInflater.from(ctx).inflate(R.layout.chosen_player_view, null) as PlayerView
            inflated.apply {
                player = chosenPlayer.exoPlayer
                useController = false
                keepScreenOn = true
                subtitleView?.setStyle(
                    CaptionStyleCompat(
                        AndroidColor.WHITE,
                        AndroidColor.argb(185, 0, 0, 0),
                        AndroidColor.TRANSPARENT,
                        CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                        AndroidColor.BLACK,
                        null
                    )
                )
            }
        },
        update = { view ->
            if (view.player !== chosenPlayer.exoPlayer) view.player = chosenPlayer.exoPlayer
            if (view.resizeMode != resizeMode) view.resizeMode = resizeMode
        },
        modifier = modifier
    )
}

@Composable
private fun TvInteractiveSeekBar(
    chosenPlayer: ChosenExoPlayer,
    lang: String,
    focusRequester: FocusRequester,
    onSeekDelta: (Long) -> Unit,
    onInteract: () -> Unit
) {
    val prog by chosenPlayer.progress.collectAsState()
    val positionMs = prog.positionMs
    val durationMs = prog.durationMs
    var isFocused by remember { mutableStateOf(false) }
    val frac = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
    val stepMs = if (durationMs > 30 * 60_000L) 30_000L else 15_000L

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (isFocused) NavySurface.copy(alpha = 0.95f) else NavyPanel.copy(alpha = 0.65f))
            .border(
                width = if (isFocused) 2.5.dp else 1.dp,
                color = if (isFocused) RoyalGold else NavyBorder.copy(alpha = 0.7f),
                shape = RoundedCornerShape(12.dp)
            )
            .focusRequester(focusRequester)
            .onFocusChanged { isFocused = it.isFocused }
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (ev.nativeKeyEvent.keyCode) {
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        onSeekDelta(stepMs)
                        onInteract()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        onSeekDelta(-stepMs)
                        onInteract()
                        true
                    }
                    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                        onSeekDelta(60_000L)
                        onInteract()
                        true
                    }
                    KeyEvent.KEYCODE_MEDIA_REWIND -> {
                        onSeekDelta(-60_000L)
                        onInteract()
                        true
                    }
                    else -> false
                }
            }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = formatDurationMs(positionMs),
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = if (isFocused) "◄  ${Loc.t("Use Left/Right to seek", lang)}  ►" else "",
                color = RoyalGoldLight,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = if (durationMs > 0L) formatDurationMs(durationMs) else "--:--",
                color = TextSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(18.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            val totalW = maxWidth
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isFocused) 8.dp else 6.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(NavyDeep)
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(frac.coerceAtLeast(0.005f))
                    .height(if (isFocused) 8.dp else 6.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (isFocused) RoyalGold else TurqBright)
            )
            val thumbSize = if (isFocused) 18.dp else 12.dp
            val thumbOffset = ((totalW - thumbSize) * frac).coerceAtLeast(0.dp)
            Box(
                modifier = Modifier
                    .offset(x = thumbOffset)
                    .size(thumbSize)
                    .clip(CircleShape)
                    .background(Color.White)
                    .border(2.dp, if (isFocused) RoyalGold else TurqAccent, CircleShape)
            )
        }
    }
}

@Composable
fun FullscreenControlsOverlay(
    vm: AppViewModel,
    appState: AppUiState,
    chosenPlayer: ChosenExoPlayer,
    recordingState: ActiveRecordingState,
    lang: String,
    onExitFullscreen: () -> Unit,
    onZapChannel: (Int) -> Unit,
    onOpenSubtitles: () -> Unit
) {
    val pState by chosenPlayer.state.collectAsState()
    var showInfoBanner by remember { mutableStateOf(true) }
    var infoBannerNonce by remember { mutableIntStateOf(0) }
    var showVodOsd by remember { mutableStateOf(false) }
    var vodOsdNonce by remember { mutableIntStateOf(0) }
    var showTracksDialog by remember { mutableStateOf(false) }
    var showTiming by remember { mutableStateOf(false) }
    var dialDigits by remember { mutableStateOf("") }

    LaunchedEffect(dialDigits) {
        if (dialDigits.isNotEmpty()) {
            delay(1500)
            val num = dialDigits.toIntOrNull()
            dialDigits = ""
            if (num != null && num > 0) {
                vm.jumpToChannelNumber(num)
            }
        }
    }
    var drawerMode by remember { mutableStateOf(FullscreenDrawerMode.NONE) }

    val rootFocus = remember { FocusRequester() }
    val seekBarFocus = remember { FocusRequester() }
    val vodPauseFocus = remember { FocusRequester() }
    val drawerChannelFocus = remember { FocusRequester() }
    val drawerCategoryFocus = remember { FocusRequester() }

    val drawerChanListState = rememberLazyListState()
    val drawerCatListState = rememberLazyListState()
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }

    val activeServer = appState.servers.firstOrNull { it.profile.id == appState.activeServerId && it.connected }
        ?: appState.servers.firstOrNull { it.connected }
    val playingChannel = appState.playingChannel
    val drawerChannels = remember(appState.activeServerId, appState.selectedCategoryId, appState.liveSearchQuery, activeServer?.liveChannels, appState.hiddenChannels, appState.hiddenCategories, appState.customGroups, appState.favorites) {
        vm.getDisplayedLiveChannels()
    }

    // Programmed buttons of the remote
    LaunchedEffect(Unit) {
        vm.playerCommands.collect { command ->
            when (command) {
                PlayerCommand.CHANNELS -> if (pState.isLive) {
                    showInfoBanner = false
                    drawerMode = if (drawerMode == FullscreenDrawerMode.NONE) FullscreenDrawerMode.CHANNELS else FullscreenDrawerMode.NONE
                }
                PlayerCommand.CHANNELS_AGAIN -> if (pState.isLive) {
                    showInfoBanner = false
                    // Another list: it has to be marked again from its beginning
                    if (drawerMode != FullscreenDrawerMode.NONE) {
                        drawerMode = FullscreenDrawerMode.NONE
                        delay(100)
                    }
                    drawerMode = FullscreenDrawerMode.CHANNELS
                }
                PlayerCommand.INFO -> if (pState.isLive) {
                    showInfoBanner = true; infoBannerNonce++
                } else if (!showTiming) {
                    showVodOsd = true; vodOsdNonce++
                }
                PlayerCommand.TRACKS -> showTracksDialog = true
            }
        }
    }
    var okHeld by remember { mutableStateOf(false) }

    // Trigger Live Info Banner whenever user zaps or switches channel in fullscreen (Fix #8)
    LaunchedEffect(appState.zapNonce, playingChannel?.uniqueKey) {
        if (pState.isLive && drawerMode == FullscreenDrawerMode.NONE) {
            showInfoBanner = true
            infoBannerNonce++
        }
    }

    // Auto-hide Live TV Info Banner after 4.5s
    LaunchedEffect(infoBannerNonce, showInfoBanner, drawerMode) {
        if (showInfoBanner && drawerMode == FullscreenDrawerMode.NONE) {
            delay(4500)
            showInfoBanner = false
        }
    }

    // The buttons would take the OK key that tries again
    LaunchedEffect(pState.errorMessage) {
        if (pState.errorMessage != null) {
            showVodOsd = false
            showTiming = false
        }
    }

    val hasSubtitles = !pState.isLive && pState.subtitleTracks.any { it.selected }
    LaunchedEffect(hasSubtitles) {
        if (!hasSubtitles) showTiming = false
    }

    // Auto-hide VOD/Series OSD after 6.5s
    LaunchedEffect(vodOsdNonce, showVodOsd, showTracksDialog) {
        if (showVodOsd && !showTracksDialog) {
            delay(6500)
            showVodOsd = false
        }
    }

    // Focus orchestration:
    // - Live TV with drawer closed -> focus root (clean video, D-Pad Left opens channel drawer, Up/Down zaps)
    // - Live TV with drawer open -> focus active channel or active category
    // - VOD / Series with OSD open -> focus PAUSE button first (Fix #10: 1st OK shows OSD on Pause, 2nd OK pauses!)
    LaunchedEffect(pState.isLive, drawerMode, showVodOsd, showTracksDialog, showTiming) {
        if (showTracksDialog || showTiming) return@LaunchedEffect
        delay(55)
        if (pState.isLive) {
            when (drawerMode) {
                FullscreenDrawerMode.NONE -> {
                    runCatching { rootFocus.requestFocus() }
                }
                FullscreenDrawerMode.CHANNELS -> {
                    val idx = playingChannel?.let { sel ->
                        drawerChannels.indexOfFirst { it.uniqueKey == sel.uniqueKey }
                    }?.takeIf { it >= 0 } ?: 0
                    if (drawerChannels.isNotEmpty()) drawerChanListState.scrollToItem(idx)
                    delay(45)
                    runCatching { drawerChannelFocus.requestFocus() }
                }
                FullscreenDrawerMode.CATEGORIES_AND_CHANNELS -> {
                    val cats = activeServer?.let { appState.shownLiveCategories(it) } ?: emptyList()
                    // All the channels and the favorites come before the categories of the server
                    val catIdx = when (appState.selectedCategoryId) {
                        "*" -> 0
                        FAVORITES_CATEGORY -> 1
                        else -> cats.indexOfFirst { it.id == appState.selectedCategoryId }.let { if (it >= 0) it + 2 else 0 }
                    }
                    drawerCatListState.scrollToItem(catIdx)
                    delay(45)
                    runCatching { drawerCategoryFocus.requestFocus() }
                }
            }
        } else {
            if (showVodOsd) {
                // Fix #10: Focus lands on Pause/Play button FIRST (NOT seek bar!)
                runCatching { vodPauseFocus.requestFocus() }
            } else {
                runCatching { rootFocus.requestFocus() }
            }
        }
    }

    // The channels open on the right side in Hebrew, so the arrow that opens them is the right one
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val towardsDrawer = if (isRtl) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
    val awayFromDrawer = if (isRtl) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT

    val rootFocusable = (pState.isLive && drawerMode == FullscreenDrawerMode.NONE && !showTracksDialog) ||
        (!pState.isLive && !showVodOsd && !showTracksDialog && !showTiming)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .focusRequester(rootFocus)
            .focusable(enabled = rootFocusable)
            .onPreviewKeyEvent { ev ->
                val kc = ev.nativeKeyEvent.keyCode
                if (ev.type != KeyEventType.KeyDown) {
                    // Only now, so that the release of OK does not press something in what opens
                    val held = okHeld && (kc == KeyEvent.KEYCODE_DPAD_CENTER || kc == KeyEvent.KEYCODE_ENTER)
                    if (held) {
                        okHeld = false
                        vm.runRemoteAction(RemoteAction.of(appState.appSettings.remoteHoldOkAction) ?: RemoteAction.CHANNEL_MENU)
                    }
                    return@onPreviewKeyEvent held
                }
                val isRetryKey = kc == KeyEvent.KEYCODE_DPAD_CENTER || kc == KeyEvent.KEYCODE_ENTER ||
                    kc == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || kc == KeyEvent.KEYCODE_MEDIA_PLAY

                if (isRetryKey && rootFocusable && pState.errorMessage != null) {
                    vm.retryPlayback()
                    true
                } else if (showTiming) {
                    when (kc) {
                        KeyEvent.KEYCODE_BACK -> { showTiming = false; true }
                        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { chosenPlayer.togglePlayPause(); true }
                        else -> false
                    }
                } else if (pState.isLive) {
                    // ==================== LIVE TV FULLSCREEN REMOTE CONTROL ====================
                    when (kc) {
                        KeyEvent.KEYCODE_BACK -> {
                            when {
                                showTracksDialog -> { showTracksDialog = false; true }
                                drawerMode == FullscreenDrawerMode.CATEGORIES_AND_CHANNELS -> { drawerMode = FullscreenDrawerMode.CHANNELS; true }
                                drawerMode == FullscreenDrawerMode.CHANNELS -> { drawerMode = FullscreenDrawerMode.NONE; true }
                                else -> { onExitFullscreen(); true }
                            }
                        }
                        towardsDrawer -> {
                            when (drawerMode) {
                                FullscreenDrawerMode.NONE -> {
                                    showInfoBanner = false
                                    drawerMode = FullscreenDrawerMode.CHANNELS
                                    true
                                }
                                FullscreenDrawerMode.CHANNELS -> {
                                    drawerMode = FullscreenDrawerMode.CATEGORIES_AND_CHANNELS
                                    true
                                }
                                FullscreenDrawerMode.CATEGORIES_AND_CHANNELS -> true
                            }
                        }
                        awayFromDrawer -> {
                            when (drawerMode) {
                                FullscreenDrawerMode.CATEGORIES_AND_CHANNELS -> {
                                    drawerMode = FullscreenDrawerMode.CHANNELS
                                    true
                                }
                                FullscreenDrawerMode.CHANNELS -> {
                                    drawerMode = FullscreenDrawerMode.NONE
                                    true
                                }
                                FullscreenDrawerMode.NONE -> {
                                    vm.runRemoteAction(RemoteAction.of(appState.appSettings.remoteRightAction) ?: RemoteAction.PREVIOUS_CHANNEL)
                                    true
                                }
                            }
                        }
                        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> {
                            if (drawerMode == FullscreenDrawerMode.NONE) {
                                onZapChannel(+1)
                                showInfoBanner = true; infoBannerNonce++
                                true
                            } else false
                        }
                        KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                            if (drawerMode == FullscreenDrawerMode.NONE) {
                                onZapChannel(-1)
                                showInfoBanner = true; infoBannerNonce++
                                true
                            } else false
                        }
                        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> {
                            if (drawerMode == FullscreenDrawerMode.NONE) {
                                val d = (ev.nativeKeyEvent.keyCode - KeyEvent.KEYCODE_0).toString()
                                if (dialDigits.length < 4) dialDigits += d
                                true
                            } else false
                        }
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                            if (drawerMode == FullscreenDrawerMode.NONE && ev.nativeKeyEvent.repeatCount > 0) {
                                okHeld = true
                                true
                            } else if (drawerMode == FullscreenDrawerMode.NONE) {
                                okHeld = false
                                showInfoBanner = !showInfoBanner
                                if (showInfoBanner) infoBannerNonce++
                                true
                            } else false
                        }
                        KeyEvent.KEYCODE_MENU -> {
                            playingChannel?.let { vm.openChannelContextMenu(it) }
                            true
                        }
                        else -> false
                    }
                } else {
                    // ==================== VOD / SERIES / CATCHUP FULLSCREEN REMOTE CONTROL ====================
                    when (kc) {
                        KeyEvent.KEYCODE_BACK -> {
                            when {
                                showTracksDialog -> { showTracksDialog = false; true }
                                showVodOsd -> { showVodOsd = false; true }
                                else -> { onExitFullscreen(); true }
                            }
                        }
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                            if (!showVodOsd) {
                                // 1st press OK -> reveal bottom bar focused on Pause (Fix #10)
                                showVodOsd = true
                                vodOsdNonce++
                                true
                            } else {
                                vodOsdNonce++
                                false
                            }
                        }
                        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                            chosenPlayer.togglePlayPause()
                            showVodOsd = true; vodOsdNonce++
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            if (!showVodOsd) {
                                chosenPlayer.seekBy(15_000L)
                                showVodOsd = true; vodOsdNonce++
                                true
                            } else {
                                vodOsdNonce++
                                false
                            }
                        }
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            if (!showVodOsd) {
                                chosenPlayer.seekBy(-15_000L)
                                showVodOsd = true; vodOsdNonce++
                                true
                            } else {
                                vodOsdNonce++
                                false
                            }
                        }
                        else -> {
                            vodOsdNonce++
                            false
                        }
                    }
                }
            }
    ) {
        // Top right in every language: the clock beside the buttons of a movie, and what is being recorded
        Column(
            modifier = Modifier.align(AbsoluteAlignment.TopRight).padding(20.dp),
            horizontalAlignment = AbsoluteAlignment.Right,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
        if (!pState.isLive && showVodOsd) {
            Text(
                text = remember(appState.clockMinute) { timeFmt.format(Date()) },
                color = Color.White,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .background(NavyDeep.copy(alpha = 0.82f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 16.dp, vertical = 7.dp)
            )
        }
        if (recordingState.isRecording) {
            val mb = String.format(Locale.US, "%.1f MB", recordingState.bytesWritten / (1024.0 * 1024.0))
            Row(
                modifier = Modifier
                    .background(DangerRed.copy(alpha = 0.92f), RoundedCornerShape(999.dp))
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("● REC", color = Color.White, fontWeight = FontWeight.Black, fontSize = 13.sp)
                Text("${recordingState.channelName} ($mb)", color = Color.White, fontSize = 13.sp)
            }
        }
        }

        val note = playerNote(pState, appState.playingAccount, lang)

        if (pState.isBuffering) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(54.dp))
                if (note != null) {
                    Text(
                        text = note,
                        color = Color.White,
                        fontSize = 18.sp,
                        textAlign = TextAlign.Center,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .background(NavyPanel.copy(alpha = 0.92f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 18.dp, vertical = 8.dp)
                    )
                }
            }
        }

        if (!pState.errorMessage.isNullOrBlank()) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(NavyPanel.copy(alpha = 0.96f), RoundedCornerShape(14.dp))
                    .border(1.5.dp, DangerRed, RoundedCornerShape(14.dp))
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = note.orEmpty(),
                    color = Color(0xFFFECACA),
                    fontSize = 15.sp,
                    textAlign = TextAlign.Center,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = Loc.t("Press OK to try again", lang),
                    color = Color.White,
                    fontSize = 15.sp
                )
                Text(
                    text = Loc.t("Still not working? Send a report from Settings, Updates & Help", lang),
                    color = TextMuted,
                    fontSize = 12.sp
                )
            }
        }

        // ==================== FIX #1: LIVE TV INTERACTIVE SIDE OVERLAY DRAWER ====================
        if (pState.isLive && drawerMode != FullscreenDrawerMode.NONE && activeServer != null) {
            Row(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxHeight()
                    .background(
                        Brush.horizontalGradient(
                            listOf(NavyDeep.copy(alpha = 0.96f), NavyDeep.copy(alpha = 0.90f), Color.Transparent)
                        )
                    )
                    .padding(start = 16.dp, top = 18.dp, bottom = 18.dp, end = 28.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Far-Left Column: Categories (appears on 2nd LEFT press!)
                if (drawerMode == FullscreenDrawerMode.CATEGORIES_AND_CHANNELS) {
                    Column(
                        modifier = Modifier
                            .width(220.dp)
                            .fillMaxHeight()
                            .background(NavyPanel.copy(alpha = 0.94f), RoundedCornerShape(14.dp))
                            .border(1.5.dp, RoyalGold.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = Loc.t("Categories", lang),
                            color = RoyalGoldLight,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.ExtraBold,
                            modifier = Modifier.padding(horizontal = 6.dp)
                        )
                        Text(
                            text = Loc.t("► Back to Channels", lang),
                            color = TurqBright,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 6.dp)
                        )
                        LazyColumn(
                            state = drawerCatListState,
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            item(key = "dcat_all") {
                                val isSel = appState.selectedCategoryId == "*"
                                TvFocusCardStateful(
                                    onClick = {
                                        vm.selectCategory("*")
                                        drawerMode = FullscreenDrawerMode.CHANNELS
                                    },
                                    onFocused = { vm.onCategoryFocused("*") },
                                    selected = isSel,
                                    modifier = if (isSel) Modifier.fillMaxWidth().focusRequester(drawerCategoryFocus) else Modifier.fillMaxWidth()
                                ) { focused ->
                                    TvMarqueeText(
                                        text = "${Loc.t("All Categories", lang)} (${appState.shownLiveChannels(activeServer).size})",
                                        isFocused = focused,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
                                    )
                                }
                            }
                            item(key = "dcat_fav") {
                                val isSel = appState.selectedCategoryId == FAVORITES_CATEGORY
                                FavoritesCategoryCard(vm, appState, if (isSel) Modifier.focusRequester(drawerCategoryFocus) else Modifier) {
                                    drawerMode = FullscreenDrawerMode.CHANNELS
                                }
                            }
                            itemsIndexed(appState.shownLiveCategories(activeServer), key = { idx, c -> "${idx}_${c.id}" }) { _, cat ->
                                val isSel = appState.selectedCategoryId == cat.id
                                TvFocusCardStateful(
                                    onClick = {
                                        vm.selectCategory(cat.id)
                                        drawerMode = FullscreenDrawerMode.CHANNELS
                                    },
                                    onFocused = { vm.onCategoryFocused(cat.id) },
                                    selected = isSel,
                                    modifier = if (isSel) Modifier.fillMaxWidth().focusRequester(drawerCategoryFocus) else Modifier.fillMaxWidth()
                                ) { focused ->
                                    TvMarqueeText(
                                        text = cat.name,
                                        isFocused = focused,
                                        fontSize = 13.sp,
                                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // Channels Column (appears on 1st LEFT press!)
                val currentCatName = if (appState.selectedCategoryId == "*") {
                    Loc.t("All Categories", lang)
                } else if (appState.selectedCategoryId == FAVORITES_CATEGORY) {
                    "★ ${Loc.t("Favorites", lang)}"
                } else {
                    activeServer.liveCategories.firstOrNull { it.id == appState.selectedCategoryId }?.name ?: Loc.t("Channels", lang)
                }

                Column(
                    modifier = Modifier
                        .width(340.dp)
                        .fillMaxHeight()
                        .background(NavyPanel.copy(alpha = 0.92f), RoundedCornerShape(14.dp))
                        .border(1.5.dp, TurqBright.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "$currentCatName (${drawerChannels.size})",
                        color = RoyalGoldLight,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 6.dp)
                    )
                    Text(
                        text = Loc.t("◄ Categories · OK Play · ► Close", lang),
                        color = TurqBright,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 6.dp)
                    )

                    val focusChKey = (drawerChannels.firstOrNull { it.uniqueKey == playingChannel?.uniqueKey } ?: drawerChannels.firstOrNull())?.uniqueKey
                    LazyColumn(
                        state = drawerChanListState,
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        itemsIndexed(drawerChannels, key = { idx, ch -> "${idx}_${ch.uniqueKey}" }) { _, ch ->
                            val isPlayingThis = playingChannel?.uniqueKey == ch.uniqueKey
                            val epg = remember(ch.uniqueKey, appState.epgRevision) {
                                vm.epgEngine.resolve(activeServer.profile.epgOffsetMinutes, ch)
                            }
                            val nowCheck = System.currentTimeMillis()
                            val nowProg = epg.programs.firstOrNull { it.isLiveAt(nowCheck) }

                            val mod = if (ch.uniqueKey == focusChKey) {
                                Modifier.fillMaxWidth().focusRequester(drawerChannelFocus)
                            } else Modifier.fillMaxWidth()

                            TvFocusCardStateful(
                                onClick = {
                                    vm.playChannel(ch, goFullscreen = true)
                                    drawerMode = FullscreenDrawerMode.NONE
                                },
                                onLongClick = { vm.openChannelContextMenu(ch) },
                                selected = isPlayingThis,
                                modifier = mod
                            ) { focused ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (ch.logoUrl.isNotBlank()) {
                                        AsyncImage(
                                            model = ch.logoUrl,
                                            contentDescription = null,
                                            contentScale = ContentScale.Fit,
                                            modifier = Modifier
                                                .size(32.dp)
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(NavyDeep)
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            if (isPlayingThis) {
                                                Text("▶", color = RoyalGold, fontSize = 12.sp, fontWeight = FontWeight.Black)
                                            }
                                            TvMarqueeText(
                                                text = ch.name,
                                                isFocused = focused,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                            if (ch.hasArchive) {
                                                Text("↺", color = TurqBright, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
                                            }
                                        }
                                        if (nowProg != null) {
                                            Text(
                                                text = "${timeFmt.format(Date(nowProg.startUtcMs))} · ${nowProg.title}",
                                                color = TurqBright,
                                                fontSize = 12.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            LinearProgressIndicator(
                                                progress = { nowProg.progressAt(nowCheck) },
                                                color = RoyalGold,
                                                trackColor = NavyDeep,
                                                modifier = Modifier.fillMaxWidth().height(3.dp)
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

        // ==================== FIX #6 & #8: CLEAN LIVE TV ZAP INFO BANNER (NO BOTTOM BUTTON BAR!) ====================
        if (pState.isLive && showInfoBanner && drawerMode == FullscreenDrawerMode.NONE) {
            val ch: ChannelItem? = playingChannel
            val srvOffset = activeServer?.profile?.epgOffsetMinutes ?: 0
            val epg = remember(ch?.uniqueKey, appState.epgRevision) {
                ch?.let { vm.epgEngine.resolve(srvOffset, it) }
            }
            val checkMs = System.currentTimeMillis()
            val curProg = epg?.programs?.firstOrNull { it.isLiveAt(checkMs) }
            val nextProg = epg?.programs?.firstOrNull { it.startUtcMs > checkMs }

            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, NavyDeep.copy(alpha = 0.88f), NavyDeep.copy(alpha = 0.96f))
                        )
                    )
                    .padding(horizontal = 32.dp, vertical = 20.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.72f), RoundedCornerShape(16.dp))
                        .border(1.dp, RoyalGold.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    if (!ch?.logoUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = ch?.logoUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .size(58.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(NavyDeep)
                                .padding(4.dp)
                        )
                    }

                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = ch?.name ?: pState.title,
                                color = Color.White,
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Black,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val q = pState.quality
                                if (q.resolutionBadge.isNotEmpty()) {
                                    Text(
                                        text = q.resolutionBadge,
                                        color = NavyDeep,
                                        fontWeight = FontWeight.Black,
                                        fontSize = 12.sp,
                                        modifier = Modifier
                                            .background(RoyalGold, RoundedCornerShape(6.dp))
                                            .padding(horizontal = 7.dp, vertical = 2.dp)
                                    )
                                }
                                if (q.fpsBadge.isNotEmpty()) {
                                    Text(
                                        text = q.fpsBadge,
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        modifier = Modifier
                                            .background(NavySurface, RoundedCornerShape(6.dp))
                                            .padding(horizontal = 7.dp, vertical = 2.dp)
                                    )
                                }
                                if (q.audioBadge.isNotEmpty()) {
                                    Text(
                                        text = q.audioBadge,
                                        color = TurqBright,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        modifier = Modifier
                                            .background(NavySurface, RoundedCornerShape(6.dp))
                                            .padding(horizontal = 7.dp, vertical = 2.dp)
                                    )
                                }
                                if (appState.sleepTimerRemainingMin > 0) {
                                    Text(
                                        text = "🌙 ${appState.sleepTimerRemainingMin}m",
                                        color = RoyalGoldLight,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        modifier = Modifier
                                            .background(NavySurface, RoundedCornerShape(6.dp))
                                            .padding(horizontal = 7.dp, vertical = 2.dp)
                                    )
                                }
                                Text(
                                    text = timeFmt.format(Date()),
                                    color = Color.White,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 13.sp
                                )
                                Text(
                                    text = "● ${Loc.t("LIVE", lang)}",
                                    color = Color(0xFFFCA5A5),
                                    fontWeight = FontWeight.Black,
                                    fontSize = 13.sp,
                                    modifier = Modifier
                                        .background(DangerRed.copy(alpha = 0.28f), RoundedCornerShape(999.dp))
                                        .padding(horizontal = 10.dp, vertical = 3.dp)
                                )
                            }
                        }

                        if (curProg != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${timeFmt.format(Date(curProg.startUtcMs))}–${timeFmt.format(Date(curProg.endUtcMs))}   ${curProg.title}",
                                    color = TurqBright,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = "${curProg.remainingMinutesAt(checkMs)} ${Loc.t("min left", lang)}",
                                    color = RoyalGoldLight,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            LinearProgressIndicator(
                                progress = { curProg.progressAt(checkMs) },
                                color = RoyalGold,
                                trackColor = NavyDeep,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(RoundedCornerShape(4.dp))
                            )
                            if (nextProg != null) {
                                Text(
                                    text = "${Loc.t("Up Next", lang)}: ${timeFmt.format(Date(nextProg.startUtcMs))} · ${nextProg.title}",
                                    color = TextMuted,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        } else if (!ch?.categoryName.isNullOrBlank()) {
                            Text(
                                text = ch?.categoryName ?: "",
                                color = RoyalGoldLight,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        // ==================== FIX #10: VOD / SERIES / CATCHUP OSD (FOCUSED ON PAUSE FIRST!) ====================
        if (!pState.isLive && showVodOsd) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, NavyDeep.copy(alpha = 0.93f), NavyDeep)
                        )
                    )
                    .padding(horizontal = 28.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column {
                    Text(
                        text = pState.title,
                        color = Color.White,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (pState.subtitle.isNotBlank()) {
                        Text(
                            text = pState.subtitle,
                            color = RoyalGoldLight,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Time runs from left to right in every language, like the arrows that move it
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                // Interactive Seek Bar above the button row (press UP from Pause to scrub!)
                TvInteractiveSeekBar(
                    chosenPlayer = chosenPlayer,
                    lang = lang,
                    focusRequester = seekBarFocus,
                    onSeekDelta = { delta -> chosenPlayer.seekBy(delta) },
                    onInteract = { vodOsdNonce++ }
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TvActionButton(
                        text = Loc.t("Back", lang),
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        accentColor = NavySurface,
                        onClick = onExitFullscreen
                    )
                    // Default initial focus when pressing OK on VOD/Series -> 2nd OK immediately pauses!
                    TvActionButton(
                        text = if (pState.isPlaying) "⏸ ${Loc.t("Pause", lang)}" else "▶ ${Loc.t("Play", lang)}",
                        accentColor = TurqAccent,
                        modifier = Modifier.focusRequester(vodPauseFocus),
                        onClick = { chosenPlayer.togglePlayPause(); vodOsdNonce++ }
                    )
                    TvActionButton(
                        text = "-1m",
                        accentColor = NavySurface,
                        onClick = { chosenPlayer.seekBy(-60_000L); vodOsdNonce++ }
                    )
                    TvActionButton(
                        text = "-15s",
                        accentColor = NavySurface,
                        onClick = { chosenPlayer.seekBy(-15_000L); vodOsdNonce++ }
                    )
                    TvActionButton(
                        text = "+15s",
                        accentColor = NavySurface,
                        onClick = { chosenPlayer.seekBy(15_000L); vodOsdNonce++ }
                    )
                    TvActionButton(
                        text = "+1m",
                        accentColor = NavySurface,
                        onClick = { chosenPlayer.seekBy(60_000L); vodOsdNonce++ }
                    )
                    TvActionButton(
                        text = Loc.t("Subtitles", lang),
                        icon = Icons.Default.Subtitles,
                        accentColor = NavySurface,
                        onClick = { onOpenSubtitles(); vodOsdNonce++ }
                    )
                    if (hasSubtitles) TvActionButton(
                        text = Loc.t("Subtitle Timing", lang),
                        icon = Icons.Default.Timer,
                        accentColor = if (pState.subtitleDelayMs != 0L) TurqAccent else NavySurface,
                        onClick = { showVodOsd = false; showTiming = true }
                    )
                    TvActionButton(
                        text = Loc.t("Audio & Video", lang),
                        icon = Icons.Default.Tune,
                        accentColor = NavySurface,
                        onClick = { showTracksDialog = true }
                    )
                    TvActionButton(
                        text = Loc.t("PiP", lang),
                        icon = Icons.Default.PictureInPictureAlt,
                        accentColor = NavySurface,
                        onClick = { vm.requestPipMode() }
                    )
                    TvActionButton(
                        text = Loc.t("External Player", lang),
                        icon = Icons.Default.OpenInNew,
                        accentColor = NavySurface,
                        onClick = { vm.openCurrentInExternalPlayer() }
                    )
                }
                }
            }
        }

        if (dialDigits.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(28.dp)
                    .background(NavyDeep.copy(alpha = 0.92f), RoundedCornerShape(14.dp))
                    .border(2.dp, RoyalGold, RoundedCornerShape(14.dp))
                    .padding(horizontal = 24.dp, vertical = 12.dp)
            ) {
                Text(
                    text = dialDigits,
                    color = RoyalGoldLight,
                    fontSize = 34.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 3.sp
                )
            }
        }

        if (showTiming) {
            SubtitleTimingBar(
                delayMs = pState.subtitleDelayMs,
                lang = lang,
                onChange = { chosenPlayer.setSubtitleDelay(it) },
                onDone = { showTiming = false },
                modifier = Modifier.align(Alignment.TopCenter)
            )
        }

        if (showTracksDialog) {
            TracksSelectionDialog(
                chosenPlayer = chosenPlayer,
                lang = lang,
                onDismiss = { showTracksDialog = false }
            )
        }
    }
}

fun formatDurationMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}
