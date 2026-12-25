package com.chosenplayer.tv.ui

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.chosenplayer.tv.*
import com.chosenplayer.tv.i18n.Loc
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

// ==================== 2B. ARCHIVE (CATCHUP-ENABLED CHANNELS) WORKSPACE (v2.6) ====================

@Composable
internal fun ArchiveWorkspace(vm: AppViewModel, state: AppUiState, recState: ActiveRecordingState) {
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
    if (allArchiveForServer.isEmpty() && connectedServers.size == 1) {
        EmptyStatePrompt(Loc.t("No archive channels on this server", lang), Loc.t("Live TV", lang)) { vm.setSection(MainSection.LIVE_TV) }
        return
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
                modifier = Modifier.weight(1f)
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
                        modifier = Modifier.focusSpot("all", fallback = true),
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
                    val durBadge = if (ch.archiveHours >= 24) "${ch.archiveHours / 24} ${Loc.t("days", lang)}" else "${ch.archiveHours} ${Loc.t("hours", lang)}"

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
                            modifier = rowMod.focusSpot("arc_${ch.uniqueKey}", start = idx == 0)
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
                            modifier = Modifier.focusSpot("arcl_${ch.uniqueKey}"),
                            onClick = { vm.playChannel(ch, goFullscreen = true) }
                        )
                    }
                }
            }
        }
    }
}
