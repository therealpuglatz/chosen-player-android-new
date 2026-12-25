package com.chosenplayer.tv.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chosenplayer.tv.*
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.ui.components.TvActionButton
import com.chosenplayer.tv.ui.components.TvFocusCardStateful
import com.chosenplayer.tv.ui.components.TvMarqueeText
import com.chosenplayer.tv.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
                modifier = Modifier.weight(1f).leaveWithArrows(state.sportsQuery)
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
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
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
                            ChannelLogo(row.channel.logoUrl, 40.dp, Icons.Default.SportsSoccer)
                            Column(modifier = Modifier.weight(1f)) {
                                TvMarqueeText(
                                    text = row.channel.name,
                                    isFocused = focused,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp
                                )
                                Text(listOf(row.channel.countryHint, row.serverName).filter { it.isNotBlank() }.joinToString("  ·  "), color = TextMuted, fontSize = 12.sp)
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
