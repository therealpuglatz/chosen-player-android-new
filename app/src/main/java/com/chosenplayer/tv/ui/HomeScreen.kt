package com.chosenplayer.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.chosenplayer.tv.*
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.ui.components.TvActionButton
import com.chosenplayer.tv.ui.components.TvFocusCard
import com.chosenplayer.tv.ui.theme.*

// ==================== 0A. HOME ====================

@Composable
internal fun HomeWorkspace(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    val online = state.servers.any { it.connected }
    val channelsByKey = remember(state.servers) {
        state.servers.filter { it.connected }.flatMap { it.liveChannels }.associateBy { it.uniqueKey }
    }
    val continueItems = remember(state.watchProgress) {
        state.watchProgress.values
            .filter { it.positionMs > 15_000L && it.progressFraction < 0.90f }
            .sortedByDescending { it.updatedAtMs }
            .take(12)
    }
    MarkNeighborOfRemoved(continueItems.map { "cw_${it.mediaKey}" })
    MarkNeighborOfRemoved(state.watchlist.take(14).map { "wl_${it.mediaKey}" })
    val favorites = remember(state.favorites, channelsByKey) { state.favorites.mapNotNull { channelsByKey[it] }.take(14) }
    val recent = remember(state.recentChannelKeys, channelsByKey) { state.recentChannelKeys.mapNotNull { channelsByKey[it] }.take(14) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(vertical = 4.dp)
    ) {
        item(key = "home_actions") {
            if (online) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 5.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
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
                        accentColor = NavySurface,
                        onClick = { vm.setSection(MainSection.LIVE_TV) }
                    )
                    TvActionButton(
                        text = Loc.t("EPG Guide", lang),
                        icon = Icons.Default.CalendarMonth,
                        accentColor = NavySurface,
                        onClick = { vm.setSection(MainSection.EPG_GRID) }
                    )
                }
            } else {
                HomeWithoutServer(vm, state)
            }
        }

        if (continueItems.isNotEmpty()) {
            item(key = "home_cw") {
                HomeShelf(Icons.Default.PlayArrow, Loc.t("Continue Watching", lang), Loc.t("Hold OK for more options and to remove", lang)) {
                    itemsIndexed(continueItems, key = { idx, e -> "hcw_${idx}_${e.mediaKey}" }) { _, entry ->
                        PosterCard(
                            posterUrl = entry.posterUrl,
                            title = entry.title,
                            note = if (entry.mediaType == "episode") entry.subtitle else "",
                            isSeries = entry.mediaType == "episode",
                            progress = entry.progressFraction,
                            modifier = Modifier.focusSpot("cw_${entry.mediaKey}"),
                            onLongClick = { vm.openContinueMenu(entry) },
                            onClick = { vm.resumeFromEntry(entry) }
                        )
                    }
                }
            }
        }

        listOf(
            Triple("fav", favorites, Icons.Default.Star to "Favorite Channels"),
            Triple("rec", recent, Icons.Default.History to "Recent Channels")
        ).forEach { (id, channels, header) ->
            if (channels.isNotEmpty()) {
                item(key = "home_$id") {
                    HomeShelf(header.first, Loc.t(header.second, lang)) {
                        itemsIndexed(channels, key = { idx, ch -> "h${id}_${idx}_${ch.uniqueKey}" }) { _, ch ->
                            ChannelCard(
                                vm = vm,
                                state = state,
                                channel = ch,
                                modifier = Modifier.width(236.dp).focusSpot("${id}_${ch.uniqueKey}"),
                                onClick = {
                                    vm.setSection(MainSection.LIVE_TV)
                                    vm.playChannel(ch, goFullscreen = false)
                                }
                            )
                        }
                    }
                }
            }
        }

        if (state.watchlist.isNotEmpty()) {
            item(key = "home_watchlist") {
                HomeShelf(Icons.Default.Bookmark, Loc.t("Watchlist", lang), Loc.t("Hold OK for more options and to remove", lang)) {
                    itemsIndexed(state.watchlist.take(14), key = { idx, w -> "hwl_${idx}_${w.mediaKey}" }) { _, wl ->
                        PosterCard(
                            posterUrl = wl.posterUrl,
                            title = wl.title,
                            note = "",
                            isSeries = wl.mediaType == "series",
                            progress = null,
                            modifier = Modifier.focusSpot("wl_${wl.mediaKey}"),
                            onLongClick = { vm.openWatchMenu(wl) },
                            onClick = { if (wl.mediaType == "series") vm.openWatchlistSeries(wl) else vm.openWatchlistVod(wl) }
                        )
                    }
                }
            }
        }
    }
}

/** The way in for a new user, and what is going on while the server connects. */
@Composable
private fun HomeWithoutServer(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    val busy = state.servers.firstOrNull { it.busy }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(NavyPanel, RoundedCornerShape(16.dp))
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = if (busy != null) "${isolated(busy.profile.name)}  ·  ${Loc.t(busy.statusText.ifBlank { "Connecting..." }, lang)}"
            else Loc.t("Connect a server to populate your library", lang),
            color = Color.White,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold
        )
        if (busy != null) {
            LinearProgressIndicator(
                progress = { busy.connectProgress.coerceIn(0.05f, 1f) },
                color = RoyalGold,
                trackColor = NavyDeep,
                modifier = Modifier.fillMaxWidth().height(6.dp)
            )
        }
        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (state.servers.isNotEmpty()) {
                TvActionButton(
                    text = Loc.t("Connect All", lang),
                    icon = Icons.Default.Link,
                    accentColor = RoyalGold,
                    contentColor = NavyDeep,
                    modifier = Modifier.focusSpot("connect", start = true),
                    onClick = { vm.connectAllServers() }
                )
            }
            val first = state.servers.isEmpty()
            TvActionButton(
                text = Loc.t("Add via Phone QR", lang),
                icon = Icons.Default.QrCode2,
                accentColor = if (first) RoyalGold else NavySurface,
                contentColor = if (first) NavyDeep else Color.White,
                modifier = Modifier.focusSpot("qr", start = first),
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

@Composable
private fun HomeShelf(icon: ImageVector, title: String, hint: String = "", content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Icon(icon, contentDescription = null, tint = RoyalGold, modifier = Modifier.size(19.dp))
            Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
            if (hint.isNotEmpty()) Text(hint, color = TextMuted, fontSize = 12.sp, maxLines = 1, modifier = Modifier.padding(start = 8.dp))
        }
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(horizontal = 4.dp),
            content = content
        )
    }
}

@Composable
private fun PosterCard(
    posterUrl: String,
    title: String,
    note: String,
    isSeries: Boolean,
    progress: Float?,
    modifier: Modifier,
    onLongClick: () -> Unit,
    onClick: () -> Unit
) {
    TvFocusCard(onClick = onClick, onLongClick = onLongClick, modifier = modifier.width(118.dp)) {
        Column {
            Box(modifier = Modifier.fillMaxWidth().height(150.dp).background(NavyDeep), contentAlignment = Alignment.Center) {
                Icon(
                    if (isSeries) Icons.Default.Tv else Icons.Default.Movie,
                    contentDescription = null,
                    tint = TextMuted.copy(alpha = 0.45f),
                    modifier = Modifier.size(36.dp)
                )
                if (posterUrl.isNotBlank()) {
                    AsyncImage(model = posterUrl, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
                if (progress != null) {
                    LinearProgressIndicator(
                        progress = { progress },
                        color = RoyalGold,
                        trackColor = Color.Black.copy(alpha = 0.65f),
                        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(5.dp)
                    )
                }
            }
            Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                Text(title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                // Always there, so all the cards of a row are equally high
                Text(note, color = TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
