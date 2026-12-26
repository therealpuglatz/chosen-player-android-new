package com.chosenplayer.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.chosenplayer.tv.*
import com.chosenplayer.tv.epg.SearchQuery
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.player.ActiveRecordingState
import com.chosenplayer.tv.ui.components.TvActionButton
import com.chosenplayer.tv.ui.components.TvFocusCardStateful
import com.chosenplayer.tv.ui.components.TvMarqueeText
import com.chosenplayer.tv.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ==================== 0. DEDICATED SEARCH WORKSPACE (CHANNELS + EPG, LIKE LIVE SPORTS) ====================

@Composable
internal fun SearchWorkspace(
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
    val query = remember(state.liveSearchQuery) { SearchQuery(state.liveSearchQuery) }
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
                modifier = Modifier.weight(1f).leaveWithArrows(state.liveSearchQuery).focusSpot("field", start = true)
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
                else "${results.size} ${Loc.t("Channels", lang)}" + when {
                    state.liveSearchingEpg -> " · ${Loc.t("Searching channels & EPG", lang)}"
                    vm.epgEngine.totalIndexedChannels == 0 && state.appSettings.autoSyncEpg -> " · ${Loc.t("The guide is still loading, more results may come", lang)}"
                    else -> ""
                },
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
                itemsIndexed(results, key = { _, ch -> ch.uniqueKey }) { _, ch ->
                    val isFav = ch.uniqueKey in state.favorites
                    val isRec = recState.isRecording && recState.channelKey == ch.uniqueKey
                    val nowCheck = System.currentTimeMillis()
                    val epgHit = state.liveSearchEpgHits[ch.uniqueKey]?.takeIf { query.inProgram(it) }
                    val nowProg = if (epgHit != null) null else remember(ch.uniqueKey, state.epgRevision, state.clockMinute) {
                        vm.epgEngine.resolve(activeServer.profile.epgOffsetMinutes, ch).programs.firstOrNull { it.isLiveAt(nowCheck) }
                    }
                    val isOver = epgHit != null && epgHit.endUtcMs <= nowCheck

                    TvFocusCardStateful(
                        // What is already over is watched from the archive
                        onClick = { if (isOver) vm.openCatchupForChannel(ch) else vm.playChannel(ch, goFullscreen = true) },
                        onLongClick = { vm.openChannelContextMenu(ch) },
                        modifier = Modifier.fillMaxWidth().focusSpot("r_${ch.uniqueKey}")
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
                                        isHitLive -> "● ${Loc.t("LIVE", lang)} ${timeFmt.format(Date(epgHit.startUtcMs))}–${timeFmt.format(Date(epgHit.endUtcMs))}"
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

                            Icon(if (isOver) Icons.Default.Replay else Icons.Default.PlayArrow, contentDescription = null, tint = RoyalGold)
                        }
                    }
                }
            }
        }
    }
}
