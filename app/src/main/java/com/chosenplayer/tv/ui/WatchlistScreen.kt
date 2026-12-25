package com.chosenplayer.tv.ui

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.chosenplayer.tv.*
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.model.WatchProgressEntry
import com.chosenplayer.tv.model.WatchlistEntry
import com.chosenplayer.tv.ui.components.AppDialog
import com.chosenplayer.tv.ui.components.TvActionButton
import com.chosenplayer.tv.ui.components.TvFocusCard
import com.chosenplayer.tv.ui.theme.*
import kotlinx.coroutines.delay

private fun episodeCode(p: WatchProgressEntry) = "S%02dE%02d".format(p.seasonNumber, p.episodeNumber)

/** The watch list, the same one in the movies and in the series. */
@Composable
internal fun WatchlistGrid(vm: AppViewModel, state: AppUiState, query: String, onBackToCatalog: () -> Unit) {
    val lang = state.language
    val items = remember(state.watchlist, state.watchProgress, query) { vm.getWatchlist(query) }
    MarkNeighborOfRemoved(items.map { "w_${it.mediaKey}" })
    if (items.isEmpty()) {
        val text = if (query.isBlank()) "Your Watchlist is empty" else "Nothing in the Watchlist matches the search"
        EmptyStatePrompt("★ ${Loc.t(text, lang)}", Loc.t("Back to Catalog", lang), onBackToCatalog)
        return
    }
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("★ ${Loc.t("Watchlist", lang)} (${items.size})", color = RoyalGoldLight, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
            Text(Loc.t("OK to continue · Hold OK for more options and to remove", lang), color = TextMuted, fontSize = 12.sp)
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 148.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(top = 4.dp, bottom = 18.dp),
            modifier = Modifier.weight(1f).fillMaxWidth()
        ) {
            itemsIndexed(items, key = { idx, wl -> "wlg_${idx}_${wl.mediaKey}" }) { idx, wl ->
                WatchlistCard(
                    entry = wl,
                    progress = vm.watchProgressOf(wl)?.takeIf { it.positionMs > 10_000L },
                    modifier = Modifier.fillMaxWidth().focusSpot("w_${wl.mediaKey}", start = idx == 0),
                    onLongClick = { vm.openWatchMenu(wl) },
                    onClick = { if (wl.mediaType == "series") vm.openWatchlistSeries(wl) else vm.openWatchlistVod(wl) }
                )
            }
        }
    }
}

@Composable
private fun WatchlistCard(
    entry: WatchlistEntry,
    progress: WatchProgressEntry?,
    modifier: Modifier,
    onLongClick: () -> Unit,
    onClick: () -> Unit
) {
    val year = formatCleanYear(entry.year)
    val rating = formatCleanRating(entry.rating)
    TvFocusCard(onClick = onClick, onLongClick = onLongClick, modifier = modifier) {
        Column {
            Box(modifier = Modifier.fillMaxWidth().height(164.dp).background(NavyDeep), contentAlignment = Alignment.Center) {
                Icon(
                    if (entry.mediaType == "series") Icons.Default.Tv else Icons.Default.Movie,
                    contentDescription = null,
                    tint = TextMuted.copy(alpha = 0.45f),
                    modifier = Modifier.size(40.dp)
                )
                if (entry.posterUrl.isNotBlank()) {
                    AsyncImage(model = entry.posterUrl, contentDescription = entry.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
                if (year.isNotEmpty()) PosterNote(year, Color.White, Modifier.align(Alignment.TopStart))
                PosterNote(if (rating.isNotEmpty()) "★ $rating" else "★", RoyalGoldLight, Modifier.align(Alignment.TopEnd))
                if (progress != null) {
                    val finished = progress.isFinishedEpisode
                    val place = listOfNotNull(
                        if (progress.mediaType == "episode") episodeCode(progress) else null,
                        if (finished) null else formatDurationMs(progress.positionMs)
                    ).joinToString(" · ")
                    Text(
                        text = (if (finished) "✓ " else "▶ ") + place,
                        color = NavyDeep,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Black,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 5.dp, bottom = 9.dp)
                            .background(if (finished) TurqBright else RoyalGold, RoundedCornerShape(5.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                    LinearProgressIndicator(
                        progress = { if (finished) 1f else progress.progressFraction },
                        color = if (finished) TurqBright else RoyalGold,
                        trackColor = Color.Black.copy(alpha = 0.65f),
                        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp)
                    )
                }
            }
            Box(modifier = Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 8.dp, vertical = 5.dp), contentAlignment = Alignment.CenterStart) {
                Text(
                    text = entry.title,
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

@Composable
private fun PosterNote(text: String, color: Color, modifier: Modifier) {
    Text(
        text = text,
        color = color,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        modifier = modifier
            .padding(5.dp)
            .background(Color.Black.copy(alpha = 0.76f), RoundedCornerShape(6.dp))
            .padding(horizontal = 5.dp, vertical = 2.dp)
    )
}

/** Opens with a long press, and also with a short one when the episode was already watched to its end. */
@Composable
internal fun WatchMenuDialog(vm: AppViewModel, menu: WatchMenu, lang: String) {
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(120)
        runCatching { firstFocus.requestFocus() }
    }
    // The OK that opened this window may still be held, and must not press a button here
    var newPress by remember { mutableStateOf(false) }

    val progress = menu.progress
    val finished = progress?.isFinishedEpisode == true
    val code = progress?.takeIf { it.mediaType == "episode" }?.let { episodeCode(it) }.orEmpty()

    AppDialog(onDismissRequest = { vm.closeWatchMenu() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Row(
            modifier = Modifier
                .width(620.dp)
                .background(NavyPanel, RoundedCornerShape(18.dp))
                .border(2.dp, RoyalGold.copy(alpha = 0.85f), RoundedCornerShape(18.dp))
                .onPreviewKeyEvent { ev ->
                    val key = ev.nativeKeyEvent.keyCode
                    if (key != KeyEvent.KEYCODE_DPAD_CENTER && key != KeyEvent.KEYCODE_ENTER && key != KeyEvent.KEYCODE_NUMPAD_ENTER) return@onPreviewKeyEvent false
                    if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0) newPress = true
                    !newPress || (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount > 0)
                }
                .padding(20.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Box(
                modifier = Modifier.size(130.dp, 186.dp).background(NavyDeep, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (menu.series != null) Icons.Default.Tv else Icons.Default.Movie,
                    contentDescription = null,
                    tint = TextMuted.copy(alpha = 0.45f),
                    modifier = Modifier.size(40.dp)
                )
                if (menu.posterUrl.isNotBlank()) {
                    AsyncImage(model = menu.posterUrl, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text(menu.title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (code.isNotEmpty()) {
                    Text(
                        text = (if (finished) "✓ ${Loc.t("Watched", lang)}: " else "") + isolated(progress?.subtitle.orEmpty()),
                        color = RoyalGoldLight,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (!menu.online) Text(Loc.t("Connect a server first", lang), color = TextSecondary, fontSize = 13.sp)

                val choices = buildList<Triple<String, ImageVector, () -> Unit>> {
                    if (menu.online) {
                        val next = menu.nextEpisode
                        val nextChoice = when {
                            next != null -> Loc.t("Next episode", lang) + " · " +
                                isolated("S%02dE%02d".format(next.seasonNumber, next.episodeNumber) + if (next.title.isBlank()) "" else " · ${next.title}")
                            menu.lookingForNext -> Loc.t(menu.nextNote, lang)
                            else -> null
                        }?.let { Triple(it, Icons.Default.SkipNext, { vm.playNextEpisode() }) }
                        if (finished && nextChoice != null) add(nextChoice)
                        if (menu.movie != null || progress != null) {
                            if (!finished && progress != null) {
                                add(Triple("${Loc.t("Resume", lang)} (${formatDurationMs(progress.positionMs)})", Icons.Default.PlayArrow, { vm.playFromMenu(fromStart = false) }))
                                if (nextChoice != null) add(nextChoice)
                            }
                            val again = if (finished) "Watch again" else if (progress != null) "Start Over" else "Play Movie"
                            add(Triple(Loc.t(again, lang), Icons.Default.Replay, { vm.playFromMenu(fromStart = true) }))
                        }
                        add(
                            Triple(
                                Loc.t(if (menu.series != null) "All episodes" else "Movie Details", lang),
                                if (menu.series != null) Icons.Default.VideoLibrary else Icons.Default.Info,
                                { vm.openDetailsFromMenu() }
                            )
                        )
                    }
                    add(
                        Triple(
                            Loc.t(if (menu.fromHome) "Remove from Continue Watching" else "Remove from Watchlist", lang),
                            Icons.Default.Delete,
                            { vm.removeFromMenu() }
                        )
                    )
                }
                val noNext = menu.nextNote.takeIf { it.isNotEmpty() && !menu.lookingForNext }
                if (noNext != null) Text(Loc.t(noNext, lang), color = TextSecondary, fontSize = 13.sp)
                choices.forEachIndexed { index, (text, icon, action) ->
                    TvActionButton(
                        text = text,
                        icon = icon,
                        accentColor = if (index == 0 && choices.size > 1) TurqAccent else NavySurface,
                        modifier = Modifier.fillMaxWidth().then(if (index == 0) Modifier.focusRequester(firstFocus) else Modifier),
                        onClick = action
                    )
                }
            }
        }
    }
}
