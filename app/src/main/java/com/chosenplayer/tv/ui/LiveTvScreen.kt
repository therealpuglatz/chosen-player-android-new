package com.chosenplayer.tv.ui

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.chosenplayer.tv.*
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.player.ActiveRecordingState
import com.chosenplayer.tv.ui.components.TvActionButton
import com.chosenplayer.tv.ui.components.TvFocusCardStateful
import com.chosenplayer.tv.ui.components.TvMarqueeText
import com.chosenplayer.tv.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ==================== 1. LIVE TV WORKSPACE (FIX #2 INSTANT CATEGORY FOCUS + FIX #5 MARQUEE) ====================

@Composable
internal fun LiveTvWorkspace(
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
    val channels = remember(state.activeServerId, state.selectedCategoryId, state.liveSearchQuery, state.liveSearchEpgHits, activeServer.liveChannels, state.hiddenChannels, state.hiddenCategories, state.customGroups, state.favorites) {
        vm.getDisplayedLiveChannels()
    }
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val dateTimeFmt = remember { SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()) }

    val screenFocus = LocalScreenFocus.current

    // Coming in, and coming back from the full screen: at the channel that is chosen
    LaunchedEffect(state.fullscreenExitNonce, state.liveWideEpgMode) {
        val chosen = channels.firstOrNull { it.uniqueKey == state.selectedChannel?.uniqueKey } ?: channels.firstOrNull()
        if (chosen != null) {
            channelListState.scrollToItem(channels.indexOf(chosen))
            screenFocus?.jumpTo("ch_${chosen.uniqueKey}")
        }
    }

    OnRealChange("${state.categorySwitchNonce}") { channelListState.scrollToItem(0) }

    val wide = !isCompact && state.liveWideEpgMode
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!wide || connectedServers.size > 1 || state.liveSearchQuery.isNotEmpty()) Row(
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
            if (!isCompact && !wide) {
                TvActionButton(
                    text = Loc.t("4.5h EPG", lang),
                    icon = Icons.Default.GridView,
                    accentColor = NavySurface,
                    onClick = { vm.toggleLiveWideEpgMode() }
                )
            }
        }

        if (wide) {
            VesperLiveTvWideWorkspace(
                vm = vm,
                state = state,
                activeServer = activeServer,
                channels = channels,
                recState = recState,
                catListState = catListState,
                channelListState = channelListState,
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
                val totalCatRows = 3 + state.customGroups.size + visibleLiveCats.size
                val shownCount = remember(activeServer.liveChannels, state.hiddenChannels, state.hiddenCategories) { state.shownLiveChannels(activeServer).size }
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
                        .enterFromSideAt { screenFocus?.requester("cat_${state.selectedCategoryId}") }
                        .focusGroup()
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
                        TvFocusCardStateful(
                            onClick = { vm.selectCategory("*") },
                            onFocused = { vm.onCategoryFocused("*") },
                            selected = state.selectedCategoryId == "*" && state.liveSearchQuery.isBlank(),
                            modifier = Modifier.fillMaxWidth().focusSpot("cat_*")
                        ) { focused ->
                            TvMarqueeText(
                                text = "${Loc.t("All Categories", lang)} ($shownCount)",
                                isFocused = focused,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
                            )
                        }
                    }
                    item(key = "cat_fav") {
                        val isLastCat = state.customGroups.isEmpty() && visibleLiveCats.isEmpty()
                        FavoritesCategoryCard(vm, state, Modifier.focusSpot("cat_$FAVORITES_CATEGORY", fallback = channels.isEmpty()).then(if (isLastCat) wrapCatDownMod() else Modifier))
                    }
                    itemsIndexed(state.customGroups, key = { idx, g -> "cg_${idx}_${g.id}" }) { idx, grp ->
                        val cid = "custom:${grp.id}"
                        val isLastCat = visibleLiveCats.isEmpty() && idx == state.customGroups.lastIndex
                        TvFocusCardStateful(
                            onClick = { vm.selectCategory(cid) },
                            onFocused = { vm.onCategoryFocused(cid) },
                            selected = state.selectedCategoryId == cid && state.liveSearchQuery.isBlank(),
                            modifier = Modifier.fillMaxWidth().focusSpot("cat_$cid").then(if (isLastCat) wrapCatDownMod() else Modifier)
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
                            modifier = Modifier.fillMaxWidth().focusSpot("cat_${cat.id}").then(if (isLastCat) wrapCatDownMod() else Modifier)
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
                        modifier = Modifier.padding(start = 12.dp),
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
                            Text(noChannelsText(state), color = TextMuted)
                        }
                    }
                } else {
                    val targetFocusKey = (channels.firstOrNull { it.uniqueKey == state.selectedChannel?.uniqueKey } ?: channels.first()).uniqueKey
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
                                .focusSpot("ch_${ch.uniqueKey}", start = ch.uniqueKey == targetFocusKey)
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
    onPreviewBoundsChanged: (Rect?) -> Unit
) {
    val lang = state.language
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val screenFocus = LocalScreenFocus.current
    val actionsFocus = remember { FocusRequester() }
    val hebrew = LocalLayoutDirection.current == LayoutDirection.Rtl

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

    // Above: the small picture and what is on
    Row(
        modifier = Modifier
            .weight(0.37f)
            .fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .aspectRatio(16f / 9f, matchHeightConstraintsFirst = true)
                .clip(RoundedCornerShape(14.dp))
                .background(Color.Black)
                .border(1.5.dp, RoyalGold.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                .onGloballyPositioned { coords ->
                    onPreviewBoundsChanged(coords.boundsInRoot())
                }
        )

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .background(NavyPanel, RoundedCornerShape(14.dp))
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
                            "${isolated(sel.name)}  ·  ${timeFmt.format(Date(curProg.startUtcMs))}–${timeFmt.format(Date(curProg.endUtcMs))}"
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
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusProperties { down = screenFocus?.requester("ch_${sel.uniqueKey}") ?: FocusRequester.Default }
                        .focusGroup()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    TvActionButton(
                        text = Loc.t("Watch Fullscreen", lang),
                        icon = Icons.Default.Fullscreen,
                        accentColor = RoyalGold,
                        contentColor = NavyDeep,
                        modifier = Modifier.focusRequester(actionsFocus),
                        onClick = {
                            if (state.previewingChannelKey == sel.uniqueKey) vm.setFullscreen(true)
                            else vm.playChannel(sel, goFullscreen = true)
                        }
                    )
                    if (sel.hasArchive) {
                        TvActionButton(
                            text = "",
                            icon = Icons.Default.Replay,
                            description = Loc.t("Archive", lang),
                            accentColor = NavySurface,
                            onClick = { vm.openCatchupForChannel(sel) }
                        )
                    }
                    val isRecSel = recState.isRecording && recState.channelKey == sel.uniqueKey
                    TvActionButton(
                        text = "",
                        icon = if (isRecSel) Icons.Default.Stop else Icons.Default.FiberManualRecord,
                        description = Loc.t(if (isRecSel) "Stop Recording" else "Record Now", lang),
                        accentColor = if (isRecSel) DangerRed else NavySurface,
                        contentColor = if (isRecSel) Color.White else Color(0xFFFF6B6B),
                        onClick = { vm.toggleRecordChannel(sel) }
                    )
                    val isFavSel = sel.uniqueKey in state.favorites
                    TvActionButton(
                        text = "",
                        icon = if (isFavSel) Icons.Default.Star else Icons.Default.StarBorder,
                        description = Loc.t("Favorites", lang),
                        accentColor = NavySurface,
                        contentColor = if (isFavSel) RoyalGold else Color.White,
                        onClick = { vm.toggleFavorite(sel) }
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    TvActionButton(text = "‹", accentColor = NavySurface, onClick = { vm.shiftInlineEpgHours(-1) })
                    TvActionButton(text = Loc.t("Now", lang), accentColor = NavySurface, onClick = { vm.resetInlineEpgHours() })
                    TvActionButton(text = "›", accentColor = NavySurface, onClick = { vm.shiftInlineEpgHours(1) })
                    TvActionButton(
                        text = "",
                        icon = Icons.Default.ViewList,
                        description = Loc.t("Classic View", lang),
                        accentColor = NavySurface,
                        onClick = { vm.toggleLiveWideEpgMode() }
                    )
                }
            } else {
                Text(Loc.t("No channels found", lang), color = TextMuted, fontSize = 14.sp)
            }
        }
    }

    // Below: the categories and the channels with their programs by the hour
    Row(
        modifier = Modifier
            .weight(0.63f)
            .fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        val visibleLiveCats = activeServer.liveCategories.filter { "${activeServer.profile.id}|${it.id}" !in state.hiddenCategories }
        val totalWideCatRows = 2 + state.customGroups.size + visibleLiveCats.size
        val shownCount = remember(activeServer.liveChannels, state.hiddenChannels, state.hiddenCategories) { state.shownLiveChannels(activeServer).size }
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
                        ?: FAVORITES_CATEGORY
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
                .enterFromSideAt { screenFocus?.requester("cat_${state.selectedCategoryId}") }
                .focusGroup()
                .width(168.dp)
                .fillMaxHeight()
                .background(NavyPanel, RoundedCornerShape(12.dp))
                .border(1.dp, NavyBorder.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                .padding(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            item(key = "wcat_all") {
                TvFocusCardStateful(
                    onClick = { vm.selectCategory("*") },
                    onFocused = { vm.onCategoryFocused("*") },
                    selected = state.selectedCategoryId == "*" && state.liveSearchQuery.isBlank(),
                    modifier = Modifier.fillMaxWidth().focusSpot("cat_*").then(wrapWCatUpMod())
                ) { focused ->
                    TvMarqueeText(
                        text = "${Loc.t("All Categories", lang)} ($shownCount)",
                        isFocused = focused,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp)
                    )
                }
            }
            item(key = "wcat_fav") {
                val isLast = state.customGroups.isEmpty() && visibleLiveCats.isEmpty()
                FavoritesCategoryCard(vm, state, Modifier.focusSpot("cat_$FAVORITES_CATEGORY", fallback = channels.isEmpty()).then(if (isLast) wrapWCatDownMod() else Modifier))
            }
            itemsIndexed(state.customGroups, key = { idx, g -> "wcg_${idx}_${g.id}" }) { idx, grp ->
                val cid = "custom:${grp.id}"
                val isLast = visibleLiveCats.isEmpty() && idx == state.customGroups.lastIndex
                TvFocusCardStateful(
                    onClick = { vm.selectCategory(cid) },
                    onFocused = { vm.onCategoryFocused(cid) },
                    selected = state.selectedCategoryId == cid && state.liveSearchQuery.isBlank(),
                    modifier = Modifier.fillMaxWidth().focusSpot("cat_$cid").then(if (isLast) wrapWCatDownMod() else Modifier)
                ) { focused ->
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
            itemsIndexed(visibleLiveCats, key = { idx, c -> "wcat_${idx}_${c.id}" }) { idx, cat ->
                val isLast = idx == visibleLiveCats.lastIndex
                TvFocusCardStateful(
                    onClick = { vm.selectCategory(cat.id) },
                    onFocused = { vm.onCategoryFocused(cat.id) },
                    selected = state.selectedCategoryId == cat.id && state.liveSearchQuery.isBlank(),
                    modifier = Modifier.fillMaxWidth().focusSpot("cat_${cat.id}").then(if (isLast) wrapWCatDownMod() else Modifier)
                ) { focused ->
                    TvMarqueeText(
                        text = cat.name,
                        isFocused = focused,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp)
                    )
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
                        Text(noChannelsText(state), color = TextMuted)
                    }
                }
            } else {
                val targetFocusKey = (channels.firstOrNull { it.uniqueKey == state.selectedChannel?.uniqueKey } ?: channels.first()).uniqueKey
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

                        // The arrow away from the categories leads to the buttons above
                        var cardMod: Modifier = Modifier.fillMaxWidth()
                            .focusProperties { if (hebrew) left = actionsFocus else right = actionsFocus }
                            .focusSpot("ch_${ch.uniqueKey}", start = ch.uniqueKey == targetFocusKey)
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
                                    .height(41.dp)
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
                                    ChannelLogo(ch.logoUrl, 30.dp)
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

/** The favorites, right below all the channels. */
@Composable
internal fun FavoritesCategoryCard(vm: AppViewModel, state: AppUiState, modifier: Modifier, onChosen: () -> Unit = {}) {
    val count = remember(state.favorites, state.servers) { vm.getFavoriteChannels().size }
    TvFocusCardStateful(
        onClick = {
            vm.selectCategory(FAVORITES_CATEGORY)
            onChosen()
        },
        onFocused = { vm.onCategoryFocused(FAVORITES_CATEGORY) },
        selected = state.selectedCategoryId == FAVORITES_CATEGORY && state.liveSearchQuery.isBlank(),
        modifier = modifier.fillMaxWidth()
    ) { focused ->
        TvMarqueeText(
            text = "★ ${Loc.t("Favorites", state.language)} ($count)",
            isFocused = focused,
            color = RoyalGoldLight,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
        )
    }
}

internal fun noChannelsText(state: AppUiState): String =
    if (state.selectedCategoryId == FAVORITES_CATEGORY && state.liveSearchQuery.isBlank()) Loc.t("No favorites yet. A long press on OK at a channel adds it", state.language)
    else Loc.t("No channels found", state.language)
