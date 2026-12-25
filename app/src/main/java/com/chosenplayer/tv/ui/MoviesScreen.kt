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

// ==================== 3. VOD (MOVIES) + FIX #9 LIVE AUTOCOMPLETE SUGGESTIONS ====================

@Composable
internal fun VodWorkspace(vm: AppViewModel, state: AppUiState) {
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
                modifier = Modifier.weight(1f).leaveWithArrows(state.vodSearchQuery)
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
                modifier = Modifier.focusSpot("watchlist", fallback = activeServer.vodCategories.isEmpty()),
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
                        modifier = Modifier.focusSpot("all", fallback = true),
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
                            modifier = Modifier.focusSpot("empty", start = true),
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
                            itemsIndexed(vodWatchlist, key = { idx, wl -> "vwlg_${idx}_${wl.mediaKey}" }) { idx, wl ->
                                val prog = state.watchProgress[wl.mediaKey]
                                val hasResume = prog != null && prog.positionMs > 10_000L
                                val cleanYear = formatCleanYear(wl.year)
                                val cleanRating = formatCleanRating(wl.rating)
                                TvFocusCard(
                                    onClick = { vm.openWatchlistVod(wl, forceDetails = false) },
                                    onLongClick = { vm.openWatchlistVod(wl, forceDetails = true) },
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
                OnRealChange("${state.vodCategoryId}|${state.activeServerId}") {
                    vodGridState.scrollToItem(0)
                }
                val hasShelf = state.vodSearchQuery.isBlank() && (continueVod.isNotEmpty() || vodWatchlist.isNotEmpty())
                RevealLast(
                    indexOf = { key -> state.vodItems.indexOfFirst { "i_${it.uniqueKey}" == key }.let { if (it >= 0 && hasShelf) it + 1 else it } },
                    scrollTo = { vodGridState.scrollToItem(it) }
                )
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
                    if (hasShelf) {
                        item(key = "vod_cw_shelf", span = { GridItemSpan(maxLineSpan) }) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                itemsIndexed(continueVod, key = { idx, e -> "cw_${idx}_${e.mediaKey}" }) { _, entry ->
                                    TvFocusCard(
                                        onClick = { vm.resumeFromEntry(entry) },
                                        modifier = Modifier.width(205.dp).focusSpot("cw_${entry.mediaKey}")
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
                                        modifier = Modifier.width(195.dp).focusSpot("sh_${wl.mediaKey}")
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
                    itemsIndexed(state.vodItems, key = { idx, m -> "${idx}_${m.uniqueKey}" }) { idx, movie ->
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
                            modifier = Modifier.fillMaxWidth().focusSpot("i_${movie.uniqueKey}", start = idx == 0)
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
