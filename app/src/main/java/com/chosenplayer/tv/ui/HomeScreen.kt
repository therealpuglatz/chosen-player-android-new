package com.chosenplayer.tv.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.chosenplayer.tv.*
import com.chosenplayer.tv.R
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.ui.components.TvActionButton
import com.chosenplayer.tv.ui.components.TvFocusCard
import com.chosenplayer.tv.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ==================== 0A. CINEMATIC HOME HUB WORKSPACE (v2.2) ====================

@Composable
internal fun HomeWorkspace(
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
                                modifier = Modifier.focusSpot("resume", start = true),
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
                                modifier = Modifier.focusSpot("connect", start = true),
                                onClick = { vm.connectAllServers() }
                            )
                        }
                        TvActionButton(
                            text = Loc.t("Add via Phone QR", lang),
                            icon = Icons.Default.QrCode2,
                            accentColor = NavySurface,
                            modifier = Modifier.focusSpot("qr", start = state.servers.isEmpty()),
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
                                modifier = Modifier.width(228.dp).focusSpot("cw_${entry.mediaKey}")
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
                                modifier = Modifier.width(235.dp).focusSpot("rec_${ch.uniqueKey}")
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
                                modifier = Modifier.width(235.dp).focusSpot("fav_${ch.uniqueKey}")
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
                                modifier = Modifier.width(210.dp).focusSpot("wl_${wl.mediaKey}")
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
