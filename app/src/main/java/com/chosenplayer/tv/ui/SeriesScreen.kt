package com.chosenplayer.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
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
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.ui.components.TvActionButton
import com.chosenplayer.tv.ui.components.TvFocusCard
import com.chosenplayer.tv.ui.components.TvFocusCardStateful
import com.chosenplayer.tv.ui.components.TvMarqueeText
import com.chosenplayer.tv.ui.theme.*

// ==================== 4. SERIES + FIX #9 LIVE AUTOCOMPLETE SUGGESTIONS ====================

@Composable
internal fun SeriesWorkspace(vm: AppViewModel, state: AppUiState) {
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
                modifier = Modifier.weight(1f).leaveWithArrows(state.seriesSearchQuery)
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
                modifier = Modifier.focusSpot("watchlist", fallback = activeServer.seriesCategories.isEmpty()),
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
                        modifier = Modifier.focusSpot("all", fallback = true),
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
                            modifier = Modifier.focusSpot("empty", start = true),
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
                            itemsIndexed(seriesWatchlist, key = { idx, wl -> "swlg_${idx}_${wl.mediaKey}" }) { idx, wl ->
                                val latest = remember(state.watchProgress, wl.mediaKey) {
                                    vm.getSeriesLatestProgress(wl.serverId, wl.itemId)
                                }
                                val cleanYear = formatCleanYear(wl.year)
                                val cleanRating = formatCleanRating(wl.rating)
                                TvFocusCard(
                                    onClick = { vm.openWatchlistSeries(wl, forceDetails = false) },
                                    onLongClick = { vm.openWatchlistSeries(wl, forceDetails = true) },
                                    modifier = Modifier.fillMaxWidth().focusSpot("w_${wl.mediaKey}", start = idx == 0)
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
                OnRealChange("${state.seriesCategoryId}|${state.activeServerId}") {
                    seriesGridState.scrollToItem(0)
                }
                val hasShelf = state.seriesSearchQuery.isBlank() && seriesWatchlist.isNotEmpty()
                RevealLast(
                    indexOf = { key -> state.seriesItems.indexOfFirst { "i_${it.uniqueKey}" == key }.let { if (it >= 0 && hasShelf) it + 1 else it } },
                    scrollTo = { seriesGridState.scrollToItem(it) }
                )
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
                    if (hasShelf) {
                        item(key = "ser_wl_shelf", span = { GridItemSpan(maxLineSpan) }) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                itemsIndexed(seriesWatchlist, key = { idx, w -> "swl_${idx}_${w.mediaKey}" }) { _, wl ->
                                    val latest = vm.getSeriesLatestProgress(wl.serverId, wl.itemId)
                                    TvFocusCard(
                                        onClick = { vm.openWatchlistSeries(wl, forceDetails = false) },
                                        onLongClick = { vm.openWatchlistSeries(wl, forceDetails = true) },
                                        modifier = Modifier.width(205.dp).focusSpot("sh_${wl.mediaKey}")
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
                    itemsIndexed(state.seriesItems, key = { idx, s -> "${idx}_${s.uniqueKey}" }) { idx, series ->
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
                            modifier = Modifier.fillMaxWidth().focusSpot("i_${series.uniqueKey}", start = idx == 0)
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
