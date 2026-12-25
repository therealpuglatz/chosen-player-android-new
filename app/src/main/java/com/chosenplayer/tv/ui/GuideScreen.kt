package com.chosenplayer.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chosenplayer.tv.*
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.ui.components.TvActionButton
import com.chosenplayer.tv.ui.components.TvFocusCard
import com.chosenplayer.tv.ui.components.TvFocusCardStateful
import com.chosenplayer.tv.ui.components.TvMarqueeText
import com.chosenplayer.tv.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ==================== 1B. FULL HORIZONTAL EPG GRID WORKSPACE (v2.1) ====================

@Composable
internal fun EpgGridWorkspace(vm: AppViewModel, state: AppUiState) {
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
            itemsIndexed(channels, key = { idx, ch -> "grid_${idx}_${ch.uniqueKey}" }) { idx, ch ->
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
                        modifier = Modifier.width(175.dp).focusSpot("ch_${ch.uniqueKey}", start = idx == 0)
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
                                    modifier = Modifier.width(210.dp).focusSpot("p_${ch.uniqueKey}_${prog.startUtcMs}")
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
internal fun LiveSportsWorkspace(vm: AppViewModel, state: AppUiState) {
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
                modifier = Modifier.weight(1f)
            )
            TvActionButton(
                text = if (state.sportsOnlyWithEpg) Loc.t("Only with active EPG", lang) else Loc.t("All Sports", lang),
                accentColor = if (state.sportsOnlyWithEpg) SportsOrange else NavySurface,
                contentColor = if (state.sportsOnlyWithEpg) NavyDeep else Color.White,
                modifier = Modifier.focusSpot("filter", fallback = true),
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
                itemsIndexed(filtered, key = { idx, r -> "${idx}_${r.channel.uniqueKey}" }) { idx, row ->
                    TvFocusCardStateful(
                        onClick = { vm.playChannel(row.channel, goFullscreen = true) },
                        onLongClick = { vm.openChannelContextMenu(row.channel) },
                        modifier = Modifier.fillMaxWidth().focusSpot("s_${row.channel.uniqueKey}", start = idx == 0)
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
