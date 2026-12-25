package com.chosenplayer.tv.ui

import android.os.SystemClock
import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import coil.compose.AsyncImage
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.pairing.QrCodeGenerator
import com.chosenplayer.tv.player.ChosenExoPlayer
import com.chosenplayer.tv.storage.SecretStore
import com.chosenplayer.tv.ui.components.TvActionButton
import com.chosenplayer.tv.ui.components.TvFocusCard
import com.chosenplayer.tv.ui.theme.*
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ChannelActionsDialog(
    channel: ChannelItem,
    isFavorite: Boolean,
    isRecordingThisChannel: Boolean,
    isRecordingAny: Boolean,
    isLocked: Boolean,
    customGroups: List<CustomGroup>,
    lang: String,
    onPlayFullscreen: () -> Unit,
    onOpenCatchup: () -> Unit,
    onToggleRecord: () -> Unit,
    onToggleFavorite: () -> Unit,
    onOpenExternal: () -> Unit,
    onAssignEpg: () -> Unit,
    onHideChannel: () -> Unit,
    onToggleLock: () -> Unit,
    onToggleCustomGroup: (String) -> Unit,
    onDismiss: () -> Unit
) {
    // Fix #2: Completely swallow residual repeats AND the KeyUp release from the long-press OK
    // that opened this dialog, no matter how long the user holds OK before releasing!
    val openedAt = remember { SystemClock.elapsedRealtime() }
    var sawFreshKeyDown by remember { mutableStateOf(false) }

    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(120)
        runCatching { firstFocus.requestFocus() }
    }

    Dialog(
        onDismissRequest = {
            if (SystemClock.elapsedRealtime() - openedAt >= 350L) onDismiss()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 360.dp, max = 520.dp)
                .background(NavyPanel, RoundedCornerShape(18.dp))
                .border(2.dp, RoyalGold.copy(alpha = 0.85f), RoundedCornerShape(18.dp))
                .onPreviewKeyEvent { ev ->
                    val kc = ev.nativeKeyEvent.keyCode
                    val isSelectKey = kc == KeyEvent.KEYCODE_DPAD_CENTER ||
                        kc == KeyEvent.KEYCODE_ENTER ||
                        kc == KeyEvent.KEYCODE_NUMPAD_ENTER
                    if (!isSelectKey) return@onPreviewKeyEvent false

                    when (ev.type) {
                        KeyEventType.KeyDown -> {
                            if (ev.nativeKeyEvent.repeatCount > 0) {
                                // Still holding from the original long-press -> swallow!
                                true
                            } else {
                                // Genuine brand-new press after lifting thumb -> arm clicks!
                                sawFreshKeyDown = true
                                false
                            }
                        }
                        KeyEventType.KeyUp -> {
                            if (!sawFreshKeyDown) {
                                // Release of the long-press OK that opened the dialog -> SWALLOW!
                                true
                            } else {
                                false
                            }
                        }
                        else -> false
                    }
                }
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = Loc.t("Channel Options", lang),
                color = RoyalGoldLight,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = channel.name,
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (channel.hasArchive) {
                Text(
                    text = "↺ ${Loc.t("Archive supported", lang)}",
                    color = TurqBright,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            HorizontalDivider(color = NavyBorder)

            TvFocusCard(
                onClick = onOpenCatchup,
                containerColor = if (channel.hasArchive) SelectedBg else NavySurface,
                modifier = Modifier.fillMaxWidth().focusRequester(firstFocus)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.History, contentDescription = null, tint = TurqBright)
                    Text(
                        text = "↺ ${Loc.t("Catchup Archive", lang)}",
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                }
            }

            TvFocusCard(
                onClick = onToggleRecord,
                containerColor = if (isRecordingThisChannel) DangerRed.copy(alpha = 0.85f) else Color(0xFF6B242B),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = if (isRecordingThisChannel) Icons.Default.Stop else Icons.Default.FiberManualRecord,
                        contentDescription = null,
                        tint = if (isRecordingThisChannel) Color.White else Color(0xFFFCA5A5)
                    )
                    Text(
                        text = if (isRecordingThisChannel) Loc.t("Stop Recording", lang)
                        else if (isRecordingAny) "${Loc.t("Record Now", lang)} ${Loc.t("(instead of the current recording)", lang)}"
                        else Loc.t("Record Now", lang),
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                }
            }

            TvFocusCard(
                onClick = onPlayFullscreen,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, tint = RoyalGold)
                    Text(Loc.t("Watch Fullscreen", lang), fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
            }

            TvFocusCard(
                onClick = onToggleFavorite,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.Star, contentDescription = null, tint = RoyalGold)
                    Text(
                        text = if (isFavorite) Loc.t("Remove Favorite", lang) else Loc.t("Add to Favorites", lang),
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                }
            }

            TvFocusCard(
                onClick = onAssignEpg,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.CalendarMonth, contentDescription = null, tint = RoyalGold)
                    Text(Loc.t("Assign EPG", lang), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
            }

            TvFocusCard(
                onClick = onOpenExternal,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.OpenInNew, contentDescription = null, tint = TurqBright)
                    Text(Loc.t("Open in External Player", lang), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
            }

            if (customGroups.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(customGroups, key = { idx, g -> "${idx}_${g.id}" }) { _, grp ->
                        val inGrp = channel.uniqueKey in grp.channelKeys
                        TvActionButton(
                            text = (if (inGrp) "✓ " else "+ ") + grp.name,
                            accentColor = if (inGrp) TurqAccent else NavySurface,
                            onClick = { onToggleCustomGroup(grp.id) }
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                TvActionButton(
                    text = Loc.t("Hide Channel", lang),
                    icon = Icons.Default.VisibilityOff,
                    accentColor = DangerRed.copy(alpha = 0.75f),
                    onClick = onHideChannel
                )
                TvActionButton(
                    text = Loc.t(if (isLocked) "Unlock Channel" else "Lock Channel", lang),
                    icon = if (isLocked) Icons.Default.LockOpen else Icons.Default.Lock,
                    accentColor = if (isLocked) RoyalGold else NavySurface,
                    contentColor = if (isLocked) NavyDeep else Color.White,
                    onClick = onToggleLock
                )
                TvActionButton(
                    text = Loc.t("Close", lang),
                    accentColor = NavySurface,
                    onClick = onDismiss
                )
            }
        }
    }
}

@Composable
fun VodDetailsDialog(
    movie: VodItem,
    imdb: ImdbMeta?,
    loadingImdb: Boolean,
    resumePositionMs: Long,
    inWatchlist: Boolean,
    lang: String,
    onPlay: () -> Unit,
    onPlayFromStart: () -> Unit,
    onToggleWatchlist: () -> Unit,
    onOpenExternal: () -> Unit,
    onSubtitles: () -> Unit,
    onDismiss: () -> Unit
) {
    val playFocus = remember { FocusRequester() }
    LaunchedEffect(movie.uniqueKey) {
        delay(80)
        runCatching { playFocus.requestFocus() }
    }

    val title = imdb?.title?.ifBlank { movie.name } ?: movie.name
    val poster = imdb?.posterUrl?.ifBlank { movie.posterUrl } ?: movie.posterUrl
    val year = imdb?.year?.ifBlank { movie.year } ?: movie.year
    val rating = imdb?.rating?.ifBlank { movie.rating } ?: movie.rating
    val genres = imdb?.genres?.ifBlank { movie.categoryName } ?: movie.categoryName
    val cast = imdb?.cast ?: ""
    val plot = imdb?.plot?.ifBlank { movie.description } ?: movie.description

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Row(
            modifier = Modifier
                .widthIn(min = 520.dp, max = 820.dp)
                .heightIn(min = 340.dp, max = 520.dp)
                .background(NavyPanel, RoundedCornerShape(20.dp))
                .border(2.dp, RoyalGold.copy(alpha = 0.8f), RoundedCornerShape(20.dp))
                .padding(22.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            AsyncImage(
                model = poster,
                contentDescription = title,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .width(210.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(14.dp))
                    .background(NavyDeep)
                    .border(1.dp, NavyBorder, RoundedCornerShape(14.dp))
            )

            Column(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = Loc.t("Movie Details", lang),
                    color = TurqBright,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Text(
                    text = title,
                    color = Color.White,
                    fontSize = 23.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                val metaLine = listOfNotNull(
                    year.takeIf { it.isNotBlank() },
                    rating.takeIf { it.isNotBlank() }?.let { "★ $it IMDb" },
                    genres.takeIf { it.isNotBlank() }
                ).joinToString("   ·   ")

                if (metaLine.isNotBlank()) {
                    Text(metaLine, color = RoyalGoldLight, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }

                if (loadingImdb) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(Loc.t("Loading IMDb info...", lang), color = TextMuted, fontSize = 13.sp)
                    }
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(NavySurface.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                        .padding(14.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = plot.ifBlank { Loc.t("No synopsis available", lang) },
                        color = Color.White,
                        fontSize = 15.sp,
                        lineHeight = 22.sp
                    )
                    if (cast.isNotBlank()) {
                        HorizontalDivider(color = NavyBorder)
                        Text(
                            text = "${Loc.t("Cast", lang)}: $cast",
                            color = TextSecondary,
                            fontSize = 13.sp,
                            lineHeight = 19.sp
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val resumeBadge = if (resumePositionMs > 10_000L) {
                        val sec = resumePositionMs / 1000L
                        val h = sec / 3600L
                        val m = (sec % 3600L) / 60L
                        val s = sec % 60L
                        if (h > 0L) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
                    } else ""
                    TvActionButton(
                        text = if (resumeBadge.isNotEmpty()) "${Loc.t("Resume", lang)} ($resumeBadge)" else Loc.t("Play Movie", lang),
                        icon = Icons.Default.PlayArrow,
                        accentColor = RoyalGold,
                        contentColor = NavyDeep,
                        modifier = Modifier.focusRequester(playFocus),
                        onClick = onPlay
                    )
                    if (resumePositionMs > 10_000L) {
                        TvActionButton(
                            text = Loc.t("Start Over", lang),
                            accentColor = NavySurface,
                            onClick = onPlayFromStart
                        )
                    }
                    TvActionButton(
                        text = if (inWatchlist) "✓ ${Loc.t("In Watchlist", lang)}" else "+ ${Loc.t("Watchlist", lang)}",
                        accentColor = if (inWatchlist) TurqAccent else NavySurface,
                        onClick = onToggleWatchlist
                    )
                    TvActionButton(
                        text = Loc.t("Subtitles", lang),
                        icon = Icons.Default.Subtitles,
                        accentColor = NavySurface,
                        onClick = onSubtitles
                    )
                    TvActionButton(
                        text = Loc.t("External Player", lang),
                        icon = Icons.Default.OpenInNew,
                        accentColor = NavySurface,
                        onClick = onOpenExternal
                    )
                    TvActionButton(
                        text = Loc.t("Back", lang),
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        accentColor = NavySurface,
                        onClick = onDismiss
                    )
                }
            }
        }
    }
}

// Fix #4: Dedicated Series Details Modal — Pick Season -> Browse & Pick Episode (Never auto-plays on season click!)
@Composable
fun SeriesDetailsDialog(
    series: SeriesItem,
    imdb: ImdbMeta?,
    loadingImdb: Boolean,
    seasonsLoading: Boolean,
    episodesLoading: Boolean,
    seasons: List<SeasonItem>,
    selectedSeason: SeasonItem?,
    episodes: List<EpisodeItem>,
    watchedEpisodes: Set<String>,
    watchProgress: Map<String, WatchProgressEntry> = emptyMap(),
    latestProgress: WatchProgressEntry? = null,
    inWatchlist: Boolean,
    lang: String,
    onSelectSeason: (SeasonItem) -> Unit,
    onPlayEpisode: (EpisodeItem) -> Unit,
    onPlayEpisodeFromStart: (EpisodeItem) -> Unit = onPlayEpisode,
    onResumeLatest: (() -> Unit)? = null,
    onToggleWatchlist: () -> Unit,
    onSearchEpisodeSubtitles: (EpisodeItem) -> Unit,
    onDismiss: () -> Unit
) {
    val firstSeasonFocus = remember { FocusRequester() }
    LaunchedEffect(seasons.size) {
        if (seasons.isNotEmpty()) {
            delay(80)
            runCatching { firstSeasonFocus.requestFocus() }
        }
    }

    val title = imdb?.title?.ifBlank { series.name } ?: series.name
    val poster = imdb?.posterUrl?.ifBlank { series.posterUrl } ?: series.posterUrl
    val year = imdb?.year?.ifBlank { series.year } ?: series.year
    val rating = imdb?.rating?.ifBlank { series.rating } ?: series.rating
    val plot = imdb?.plot?.ifBlank { series.description } ?: series.description

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 560.dp, max = 880.dp)
                .heightIn(min = 420.dp, max = 600.dp)
                .background(NavyPanel, RoundedCornerShape(20.dp))
                .border(2.dp, RoyalGold.copy(alpha = 0.85f), RoundedCornerShape(20.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Top Header: Poster + IMDb Info + Back button
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.Top
            ) {
                AsyncImage(
                    model = poster,
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .width(105.dp)
                        .height(145.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(NavyDeep)
                        .border(1.dp, NavyBorder, RoundedCornerShape(12.dp))
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = Loc.t("Series Details", lang),
                            color = TurqBright,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (latestProgress != null && onResumeLatest != null && latestProgress.positionMs > 10_000L) {
                                val sec = latestProgress.positionMs / 1000L
                                val h = sec / 3600L
                                val m = (sec % 3600L) / 60L
                                val s = sec % 60L
                                val clk = if (h > 0L) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
                                TvActionButton(
                                    text = "${Loc.t("Resume", lang)} S%02dE%02d ($clk)".format(latestProgress.seasonNumber, latestProgress.episodeNumber),
                                    icon = Icons.Default.PlayArrow,
                                    accentColor = RoyalGold,
                                    contentColor = NavyDeep,
                                    onClick = onResumeLatest
                                )
                            }
                            TvActionButton(
                                text = if (inWatchlist) "✓ ${Loc.t("In Watchlist", lang)}" else "+ ${Loc.t("Watchlist", lang)}",
                                accentColor = if (inWatchlist) TurqAccent else NavySurface,
                                onClick = onToggleWatchlist
                            )
                            TvActionButton(
                                text = Loc.t("Back", lang),
                                icon = Icons.AutoMirrored.Filled.ArrowBack,
                                accentColor = NavySurface,
                                onClick = onDismiss
                            )
                        }
                    }
                    Text(
                        text = title,
                        color = Color.White,
                        fontSize = 21.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    val meta = listOfNotNull(
                        year.takeIf { it.isNotBlank() },
                        rating.takeIf { it.isNotBlank() }?.let { "★ $it IMDb" }
                    ).joinToString("   ·   ")
                    if (meta.isNotBlank()) {
                        Text(meta, color = RoyalGoldLight, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                    if (plot.isNotBlank() && !plot.trim().equals("N/A", ignoreCase = true)) {
                        Text(plot, color = TextSecondary, fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    } else if (loadingImdb) {
                        Text(Loc.t("Loading IMDb info...", lang), color = TextMuted, fontSize = 12.sp)
                    }
                }
            }

            HorizontalDivider(color = NavyBorder)

            // Step 1: Season Selector Row
            if (seasonsLoading) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text(Loc.t("Loading seasons...", lang), color = TextSecondary, fontSize = 14.sp)
                }
            } else if (seasons.isNotEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = Loc.t("Seasons", lang),
                        color = RoyalGold,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        itemsIndexed(seasons, key = { idx, s -> "${idx}_${s.id}_${s.seasonNumber}" }) { idx, season ->
                            val isSel = selectedSeason?.id == season.id && selectedSeason.seasonNumber == season.seasonNumber
                            TvActionButton(
                                text = season.name,
                                accentColor = if (isSel) RoyalGold else NavySurface,
                                contentColor = if (isSel) NavyDeep else Color.White,
                                modifier = if (idx == 0) Modifier.focusRequester(firstSeasonFocus) else Modifier,
                                onClick = { onSelectSeason(season) }
                            )
                        }
                    }
                }
            }

            // Step 2: Episodes List for Selected Season
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (episodesLoading) {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(color = RoyalGold)
                        Text(Loc.t("Loading episodes...", lang), color = TextSecondary, fontSize = 13.sp)
                    }
                } else if (episodes.isEmpty()) {
                    Text(
                        text = if (seasonsLoading) "" else Loc.t("No episodes found", lang),
                        color = TextMuted,
                        fontSize = 14.sp,
                        modifier = Modifier.align(Alignment.Center)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        itemsIndexed(episodes, key = { idx, ep -> "${idx}_${ep.id}_${ep.seasonNumber}_${ep.episodeNumber}" }) { _, ep ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val epKey = "${ep.serverId}|ep|${ep.seriesId.ifBlank { series.id }}|${ep.seasonNumber}|${ep.episodeNumber}"
                                val altKey = "${ep.serverId}|ep|${series.id}|${ep.seasonNumber}|${ep.episodeNumber}"
                                val isWatched = epKey in watchedEpisodes || altKey in watchedEpisodes
                                val epProg = watchProgress[epKey] ?: watchProgress[altKey]
                                val hasResume = epProg != null && epProg.positionMs > 10_000L
                                TvFocusCard(
                                    onClick = { onPlayEpisode(ep) },
                                    onLongClick = if (hasResume) { { onPlayEpisodeFromStart(ep) } } else null,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Column(
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                                        ) {
                                            Text(
                                                text = (if (isWatched) "✓ " else if (hasResume) "▶ " else "") + "S${ep.seasonNumber} E${ep.episodeNumber}",
                                                color = if (isWatched) TurqBright else RoyalGold,
                                                fontWeight = FontWeight.Black,
                                                fontSize = 13.sp
                                            )
                                            Text(
                                                text = ep.title,
                                                color = Color.White,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                            if (hasResume && epProg != null) {
                                                val sec = epProg.positionMs / 1000L
                                                val m = sec / 60L
                                                val s = sec % 60L
                                                Text(
                                                    text = "%d:%02d".format(m, s),
                                                    color = RoyalGoldLight,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.ExtraBold
                                                )
                                            }
                                            Icon(Icons.Default.PlayArrow, contentDescription = null, tint = TurqBright, modifier = Modifier.size(20.dp))
                                        }
                                        if (hasResume && epProg != null && epProg.progressFraction > 0f) {
                                            LinearProgressIndicator(
                                                progress = { epProg.progressFraction },
                                                color = RoyalGold,
                                                trackColor = NavyDeep,
                                                modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp))
                                            )
                                        }
                                    }
                                }
                                TvActionButton(
                                    text = "💬 ${Loc.t("Subtitles", lang)}",
                                    accentColor = NavySurface,
                                    onClick = { onSearchEpisodeSubtitles(ep) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
fun TracksSelectionDialog(
    chosenPlayer: ChosenExoPlayer,
    lang: String,
    onDismiss: () -> Unit
) {
    val pState by chosenPlayer.state.collectAsState()
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(50)
        runCatching { firstFocus.requestFocus() }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 340.dp, max = 560.dp)
                .heightIn(max = 520.dp)
                .background(NavyPanel, RoundedCornerShape(18.dp))
                .border(1.5.dp, RoyalGold.copy(alpha = 0.75f), RoundedCornerShape(18.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = Loc.t("Audio & Video", lang),
                    color = RoyalGoldLight,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                TvActionButton(
                    text = Loc.t("Close", lang),
                    icon = Icons.Default.Close,
                    accentColor = NavySurface,
                    onClick = onDismiss
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(Loc.t("Aspect Ratio", lang), color = TurqBright, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val modes = listOf(
                        AspectRatioFrameLayout.RESIZE_MODE_FIT to Loc.t("Fit", lang),
                        AspectRatioFrameLayout.RESIZE_MODE_FILL to Loc.t("Stretch", lang),
                        AspectRatioFrameLayout.RESIZE_MODE_ZOOM to Loc.t("Zoom", lang)
                    )
                    modes.forEachIndexed { idx, (mode, label) ->
                        TvActionButton(
                            text = label,
                            accentColor = if (pState.resizeMode == mode) TurqAccent else NavySurface,
                            modifier = if (idx == 0) Modifier.focusRequester(firstFocus) else Modifier,
                            onClick = { chosenPlayer.setResizeMode(mode) }
                        )
                    }
                }

                Text(Loc.t("Audio Track", lang), color = TurqBright, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                if (pState.audioTracks.isEmpty()) {
                    Text("—", color = TextMuted, fontSize = 13.sp)
                } else {
                    pState.audioTracks.forEach { tr ->
                        TvFocusCard(
                            onClick = { chosenPlayer.selectAudioTrack(tr) },
                            selected = tr.selected,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = (if (tr.selected) "✓ " else "") + tr.label,
                                fontSize = 13.sp,
                                fontWeight = if (tr.selected) FontWeight.Bold else FontWeight.Normal,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                            )
                        }
                    }
                }

                Text(Loc.t("Subtitle Track", lang), color = TurqBright, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                TvFocusCard(
                    onClick = { chosenPlayer.selectSubtitleTrack(null) },
                    selected = pState.subtitleTracks.none { it.selected },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = Loc.t("No Subtitles", lang),
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                    )
                }
                pState.subtitleTracks.forEach { tr ->
                    TvFocusCard(
                        onClick = { chosenPlayer.selectSubtitleTrack(tr) },
                        selected = tr.selected,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = (if (tr.selected) "✓ " else "") + tr.label,
                            fontSize = 13.sp,
                            fontWeight = if (tr.selected) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ServerEditorDialog(
    existing: ServerProfile?,
    lang: String,
    onDismiss: () -> Unit,
    onSave: (
        existingId: String?,
        name: String,
        type: SourceType,
        url: String,
        username: String,
        passwordPlain: String,
        macPlain: String,
        customEpgUrl: String,
        customUserAgent: String
    ) -> Unit
) {
    var name by remember(existing) { mutableStateOf(existing?.name ?: "") }
    var type by remember(existing) { mutableStateOf(existing?.type ?: SourceType.XTREAM) }
    var url by remember(existing) { mutableStateOf(existing?.url ?: "") }
    var username by remember(existing) { mutableStateOf(existing?.username ?: "") }
    var password by remember(existing) {
        mutableStateOf(if (existing != null) SecretStore.unprotect(existing.protectedPassword) else "")
    }
    var mac by remember(existing) {
        mutableStateOf(if (existing != null) SecretStore.unprotect(existing.protectedMac) else "00:1A:79:")
    }
    var customEpg by remember(existing) { mutableStateOf(existing?.customEpgUrl ?: "") }
    var customUa by remember(existing) { mutableStateOf(existing?.customUserAgent ?: "") }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = RoyalGold,
        unfocusedBorderColor = NavyBorder,
        focusedTextColor = Color.White,
        unfocusedTextColor = TextPrimary,
        focusedLabelColor = RoyalGoldLight,
        unfocusedLabelColor = TextMuted,
        cursorColor = RoyalGold
    )
    val noAutoCorrect = KeyboardOptions(autoCorrectEnabled = false)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 380.dp, max = 620.dp)
                .heightIn(max = 620.dp)
                .background(NavyPanel, RoundedCornerShape(18.dp))
                .border(1.8.dp, RoyalGold.copy(alpha = 0.75f), RoundedCornerShape(18.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = if (existing == null) Loc.t("Add Server", lang) else Loc.t("Edit Server", lang),
                color = RoyalGoldLight,
                fontSize = 19.sp,
                fontWeight = FontWeight.ExtraBold
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    SourceType.XTREAM to "Xtream Codes",
                    SourceType.STALKER to "Stalker / MAG",
                    SourceType.M3U to "M3U URL"
                ).forEach { (st, lbl) ->
                    TvActionButton(
                        text = lbl,
                        accentColor = if (type == st) TurqAccent else NavySurface,
                        onClick = { type = st }
                    )
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(Loc.t("Server Name", lang)) },
                    singleLine = true,
                    keyboardOptions = noAutoCorrect,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text(Loc.t("Portal / Server URL", lang)) },
                    placeholder = {
                        Text(
                            when (type) {
                                SourceType.STALKER -> "http://portal.example.com:8080/c/"
                                SourceType.XTREAM -> "http://server.example.com:8080"
                                SourceType.M3U -> "http://example.com/playlist.m3u"
                            },
                            color = TextMuted
                        )
                    },
                    singleLine = true,
                    keyboardOptions = noAutoCorrect,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )

                if (type == SourceType.XTREAM) {
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        label = { Text(Loc.t("Username", lang)) },
                        singleLine = true,
                        keyboardOptions = noAutoCorrect,
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text(Loc.t("Password", lang)) },
                        singleLine = true,
                        keyboardOptions = noAutoCorrect,
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else if (type == SourceType.STALKER) {
                    OutlinedTextField(
                        value = mac,
                        onValueChange = { mac = it },
                        label = { Text(Loc.t("MAC Address", lang)) },
                        placeholder = { Text("00:1A:79:XX:XX:XX", color = TextMuted) },
                        singleLine = true,
                        keyboardOptions = noAutoCorrect,
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                OutlinedTextField(
                    value = customEpg,
                    onValueChange = { customEpg = it },
                    label = { Text(Loc.t("Custom EPG URL (Optional)", lang)) },
                    singleLine = true,
                    keyboardOptions = noAutoCorrect,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = customUa,
                    onValueChange = { customUa = it },
                    label = { Text(Loc.t("Custom User-Agent", lang)) },
                    placeholder = { Text("VLC/3.0.20 (optional)", color = TextMuted) },
                    singleLine = true,
                    keyboardOptions = noAutoCorrect,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)
            ) {
                TvActionButton(
                    text = Loc.t("Cancel", lang),
                    accentColor = NavySurface,
                    onClick = onDismiss
                )
                TvActionButton(
                    text = Loc.t("Save", lang),
                    accentColor = RoyalGold,
                    contentColor = NavyDeep,
                    enabled = url.trim().length >= 4,
                    onClick = {
                        onSave(existing?.id, name, type, url, username, password, mac, customEpg, customUa)
                    }
                )
            }
        }
    }
}

@Composable
fun SubtitlesSearchDialog(
    headerContext: String,
    loading: Boolean,
    results: List<SubtitleItem>,
    message: String,
    lang: String,
    onSelect: (SubtitleItem) -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 380.dp, max = 660.dp)
                .heightIn(min = 260.dp, max = 560.dp)
                .background(NavyPanel, RoundedCornerShape(18.dp))
                .border(1.5.dp, TurqBright.copy(alpha = 0.75f), RoundedCornerShape(18.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.Subtitles, contentDescription = null, tint = TurqBright)
                    Column {
                        Text(
                            text = Loc.t("Subtitles", lang),
                            color = Color.White,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        if (headerContext.isNotBlank()) {
                            Text(
                                text = headerContext,
                                color = RoyalGoldLight,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                TvActionButton(
                    text = Loc.t("Close", lang),
                    accentColor = NavySurface,
                    onClick = onDismiss
                )
            }

            if (message.isNotBlank()) {
                Text(message, color = RoyalGoldLight, fontSize = 13.sp)
            }

            if (loading) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(180.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(color = RoyalGold)
                        Text(Loc.t("Searching subtitles...", lang), color = TextMuted, fontSize = 13.sp)
                    }
                }
            } else if (results.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(140.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(Loc.t("No subtitles found", lang), color = TextMuted, fontSize = 14.sp)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(results, key = { idx, sub -> "${idx}_${sub.id}" }) { _, sub ->
                        val isWizdom = sub.source.contains("Wizdom", ignoreCase = true)
                        TvFocusCard(
                            onClick = { onSelect(sub) },
                            containerColor = if (isWizdom) SelectedBg else NavySurface,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = sub.title,
                                        color = Color.White,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${sub.source} · ${sub.language.uppercase(Locale.ROOT)}",
                                        fontSize = 12.sp,
                                        color = if (isWizdom) RoyalGoldLight else TurqBright,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                Text(
                                    text = if (sub.language.equals("he", true)) "🇮🇱 HE" else sub.language.uppercase(Locale.ROOT),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = RoyalGold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CatchupArchiveDialog(
    channel: ChannelItem?,
    loading: Boolean,
    programs: List<EpgProgram>,
    lang: String,
    initialFilter: String = "",
    onPlayProgram: (ChannelItem, EpgProgram) -> Unit,
    onDismiss: () -> Unit
) {
    if (channel == null) return
    val timeFmt = remember { SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()) }
    var filterQuery by remember(channel.uniqueKey, initialFilter) { mutableStateOf(initialFilter) }
    val filteredPrograms = remember(programs, filterQuery) {
        val tokens = filterQuery.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) programs
        else programs.filter { p ->
            com.chosenplayer.tv.epg.EpgEngine.matchesProgram(p, tokens) > 0
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 380.dp, max = 680.dp)
                .heightIn(min = 280.dp, max = 580.dp)
                .background(NavyPanel, RoundedCornerShape(18.dp))
                .border(1.5.dp, RoyalGold.copy(alpha = 0.75f), RoundedCornerShape(18.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "↺ ${Loc.t("Catchup Archive", lang)}",
                        color = RoyalGoldLight,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(channel.name, color = TextMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                TvActionButton(
                    text = Loc.t("Close", lang),
                    accentColor = NavySurface,
                    onClick = onDismiss
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = filterQuery,
                    onValueChange = { filterQuery = it },
                    placeholder = { Text(Loc.t("Filter archive programs...", lang), color = TextMuted, fontSize = 12.sp) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = RoyalGold, modifier = Modifier.size(18.dp)) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = RoyalGold,
                        unfocusedBorderColor = NavyBorder,
                        focusedTextColor = Color.White,
                        unfocusedTextColor = TextPrimary
                    ),
                    modifier = Modifier.weight(1f).height(46.dp)
                )
                if (filterQuery.isNotEmpty()) {
                    TvActionButton(
                        text = Loc.t("Clear", lang),
                        icon = Icons.Default.Close,
                        accentColor = NavySurface,
                        onClick = { filterQuery = "" }
                    )
                }
            }

            if (loading && programs.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(180.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(color = RoyalGold)
                        Text(Loc.t("Loading archive...", lang), color = TextMuted, fontSize = 13.sp)
                    }
                }
            } else if (filteredPrograms.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(140.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (filterQuery.isNotBlank() && programs.isNotEmpty()) Loc.t("No matching archive programs", lang) else Loc.t("No archive programs", lang),
                        color = TextMuted,
                        fontSize = 14.sp
                    )
                }
            } else {
                if (loading) {
                    LinearProgressIndicator(color = RoyalGold, trackColor = NavyBorder, modifier = Modifier.fillMaxWidth())
                }
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(filteredPrograms, key = { idx, p -> "${idx}_${p.startUtcMs}" }) { _, prog ->
                        TvFocusCard(
                            onClick = { onPlayProgram(channel, prog) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = prog.title,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        text = timeFmt.format(Date(prog.startUtcMs)),
                                        fontSize = 12.sp,
                                        color = RoyalGold
                                    )
                                }
                                if (prog.description.isNotBlank()) {
                                    Text(
                                        text = prog.description,
                                        fontSize = 12.sp,
                                        color = TextSecondary,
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
    }
}

@Composable
fun ExitConfirmDialog(
    lang: String,
    isRecording: Boolean,
    onConfirmExit: () -> Unit,
    onDismiss: () -> Unit
) {
    val noFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(60)
        runCatching { noFocus.requestFocus() }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 360.dp, max = 480.dp)
                .background(NavyPanel, RoundedCornerShape(18.dp))
                .border(2.dp, RoyalGold.copy(alpha = 0.85f), RoundedCornerShape(18.dp))
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = Loc.t("Exit App", lang),
                color = RoyalGoldLight,
                fontSize = 20.sp,
                fontWeight = FontWeight.ExtraBold
            )
            Text(
                text = Loc.t("Are you sure you want to exit Chosen Player?", lang),
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium
            )
            if (isRecording) {
                Text(
                    text = Loc.t("The recording goes on also after you exit", lang),
                    color = Color(0xFFFCA5A5),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally)
            ) {
                TvActionButton(
                    text = Loc.t("No", lang),
                    accentColor = TurqAccent,
                    modifier = Modifier.focusRequester(noFocus),
                    onClick = onDismiss
                )
                TvActionButton(
                    text = Loc.t("Yes", lang),
                    accentColor = DangerRed,
                    onClick = onConfirmExit
                )
            }
        }
    }
}

@Composable
fun ThemesDialog(
    currentThemeId: String,
    lang: String,
    onSelectTheme: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val activeFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(60)
        runCatching { activeFocus.requestFocus() }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 420.dp, max = 600.dp)
                .background(NavyPanel, RoundedCornerShape(20.dp))
                .border(2.dp, RoyalGold.copy(alpha = 0.85f), RoundedCornerShape(20.dp))
                .padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.Palette, contentDescription = null, tint = RoyalGold)
                    Text(
                        text = Loc.t("Choose Theme", lang),
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
                TvActionButton(
                    text = Loc.t("Close", lang),
                    icon = Icons.Default.Close,
                    accentColor = NavySurface,
                    onClick = onDismiss
                )
            }

            HorizontalDivider(color = NavyBorder)

            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                AppThemePreset.entries.forEach { preset ->
                    val isSelected = preset.id.equals(currentThemeId, ignoreCase = true)
                    TvFocusCard(
                        onClick = { onSelectTheme(preset.id) },
                        selected = isSelected,
                        modifier = if (isSelected) Modifier.fillMaxWidth().focusRequester(activeFocus) else Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            // 3-circle color swatch preview
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                preset.swatches.forEach { sw ->
                                    Box(
                                        modifier = Modifier
                                            .size(22.dp)
                                            .clip(CircleShape)
                                            .background(sw)
                                            .border(1.5.dp, Color.White.copy(alpha = 0.8f), CircleShape)
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = preset.displayTitle(lang),
                                    color = Color.White,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                                Text(
                                    text = preset.displaySubtitle(lang),
                                    color = TextMuted,
                                    fontSize = 12.sp
                                )
                            }
                            if (isSelected) {
                                Text(
                                    text = "✓ ${Loc.t("Active", lang)}",
                                    color = RoyalGoldLight,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ManageGroupsDialog(
    serverId: String,
    categories: List<CategoryInfo>,
    hiddenCategories: Set<String>,
    lockedCategories: Set<String>,
    customGroups: List<CustomGroup>,
    lang: String,
    onToggleHideCategory: (String) -> Unit,
    onToggleLockCategory: (String) -> Unit,
    onUnhideAll: () -> Unit,
    onCreateCustomGroup: (String) -> Unit,
    onDeleteCustomGroup: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var newGroupName by remember { mutableStateOf("") }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 500.dp, max = 760.dp)
                .heightIn(min = 380.dp, max = 580.dp)
                .background(NavyPanel, RoundedCornerShape(18.dp))
                .border(2.dp, RoyalGold.copy(alpha = 0.8f), RoundedCornerShape(18.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = Loc.t("Manage Groups", lang),
                    color = RoyalGoldLight,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TvActionButton(
                        text = Loc.t("Show All Hidden", lang),
                        accentColor = TurqAccent,
                        onClick = onUnhideAll
                    )
                    TvActionButton(
                        text = Loc.t("Close", lang),
                        accentColor = NavySurface,
                        onClick = onDismiss
                    )
                }
            }

            // Create Custom Group row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = newGroupName,
                    onValueChange = { newGroupName = it },
                    placeholder = { Text(Loc.t("Group Name", lang), color = TextMuted, fontSize = 13.sp) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = RoyalGold,
                        unfocusedBorderColor = NavyBorder,
                        focusedTextColor = Color.White,
                        unfocusedTextColor = TextPrimary
                    ),
                    modifier = Modifier.weight(1f).height(50.dp)
                )
                TvActionButton(
                    text = Loc.t("Create", lang),
                    icon = Icons.Default.Add,
                    accentColor = RoyalGold,
                    contentColor = NavyDeep,
                    enabled = newGroupName.trim().isNotEmpty(),
                    onClick = {
                        onCreateCustomGroup(newGroupName)
                        newGroupName = ""
                    }
                )
            }

            if (customGroups.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(customGroups, key = { idx, g -> "cg_${idx}_${g.id}" }) { _, grp ->
                        TvActionButton(
                            text = "${grp.name} (${grp.channelKeys.size}) ✕",
                            accentColor = SelectedBg,
                            onClick = { onDeleteCustomGroup(grp.id) }
                        )
                    }
                }
            }

            HorizontalDivider(color = NavyBorder)
            Text(
                text = Loc.t("Hidden and locked groups", lang),
                color = TurqBright,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                itemsIndexed(categories, key = { idx, c -> "hc_${idx}_${c.id}" }) { _, cat ->
                    val isHidden = "$serverId|${cat.id}" in hiddenCategories
                    val isLocked = "$serverId|${cat.id}" in lockedCategories
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TvFocusCard(
                            onClick = { onToggleHideCategory(cat.id) },
                            selected = isHidden,
                            modifier = Modifier.weight(1f)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = cat.name,
                                    color = if (isHidden) TextMuted else Color.White,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = if (isHidden) "🙈 ${Loc.t("Hidden", lang)}" else "👁 ${Loc.t("Visible", lang)}",
                                    color = if (isHidden) Color(0xFFFCA5A5) else TurqBright,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        TvActionButton(
                            text = Loc.t(if (isLocked) "Locked" else "Lock", lang),
                            icon = if (isLocked) Icons.Default.Lock else Icons.Default.LockOpen,
                            accentColor = if (isLocked) RoyalGold else NavySurface,
                            contentColor = if (isLocked) NavyDeep else Color.White,
                            onClick = { onToggleLockCategory(cat.id) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun PinPromptDialog(
    mode: String,
    errorText: String,
    lang: String,
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var pin by remember(mode) { mutableStateOf("") }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 340.dp, max = 460.dp)
                .background(NavyPanel, RoundedCornerShape(18.dp))
                .border(2.dp, RoyalGold.copy(alpha = 0.85f), RoundedCornerShape(18.dp))
                .padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(Icons.Default.Lock, contentDescription = null, tint = RoyalGold, modifier = Modifier.size(34.dp))
            Text(
                text = if (mode == "set_pin") Loc.t("Set PIN", lang) else Loc.t("Enter PIN", lang),
                color = Color.White,
                fontSize = 19.sp,
                fontWeight = FontWeight.ExtraBold
            )
            OutlinedTextField(
                value = pin,
                onValueChange = { if (it.length <= 8 && it.all { ch -> ch.isDigit() }) pin = it },
                placeholder = { Text("0000", color = TextMuted) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = RoyalGold,
                    unfocusedBorderColor = NavyBorder,
                    focusedTextColor = Color.White,
                    unfocusedTextColor = TextPrimary
                ),
                modifier = Modifier.fillMaxWidth()
            )
            if (errorText.isNotBlank()) {
                Text(errorText, color = Color(0xFFFCA5A5), fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvActionButton(
                    text = Loc.t("Cancel", lang),
                    accentColor = NavySurface,
                    onClick = onDismiss
                )
                TvActionButton(
                    text = if (mode == "set_pin") Loc.t("Save", lang) else Loc.t("Unlock", lang),
                    accentColor = RoyalGold,
                    contentColor = NavyDeep,
                    enabled = pin.length >= 4,
                    onClick = {
                        onSubmit(pin)
                        pin = ""
                    }
                )
            }
        }
    }
}

@Composable
fun AssignEpgDialog(
    channel: ChannelItem,
    searchResults: (String) -> List<Pair<String, String>>,
    lang: String,
    onAssign: (xmltvId: String, offsetMinutes: Int) -> Unit,
    onDismiss: () -> Unit
) {
    var query by remember(channel.uniqueKey) { mutableStateOf(channel.name) }
    var offsetMin by remember(channel.uniqueKey) { mutableStateOf(0) }
    val matches = remember(query) { searchResults(query) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 500.dp, max = 760.dp)
                .heightIn(min = 400.dp, max = 580.dp)
                .background(NavyPanel, RoundedCornerShape(18.dp))
                .border(2.dp, RoyalGold.copy(alpha = 0.85f), RoundedCornerShape(18.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${Loc.t("Assign EPG", lang)} · ${channel.name}",
                    color = RoyalGoldLight,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                TvActionButton(
                    text = Loc.t("Clear EPG Override", lang),
                    accentColor = DangerRed.copy(alpha = 0.75f),
                    onClick = { onAssign("", 0) }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(Loc.t("Search XMLTV channels...", lang), color = TextMuted, fontSize = 13.sp) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = RoyalGold,
                        unfocusedBorderColor = NavyBorder,
                        focusedTextColor = Color.White,
                        unfocusedTextColor = TextPrimary
                    ),
                    modifier = Modifier.weight(1f).height(50.dp)
                )
                TvActionButton(text = "-30m", accentColor = NavySurface, onClick = { offsetMin = (offsetMin - 30).coerceAtLeast(-720) })
                Text("${offsetMin}m", color = TurqBright, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                TvActionButton(text = "+30m", accentColor = NavySurface, onClick = { offsetMin = (offsetMin + 30).coerceAtMost(720) })
            }

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                itemsIndexed(matches, key = { idx, p -> "epgm_${idx}_${p.first}" }) { _, (xmlId, label) ->
                    TvFocusCard(
                        onClick = { onAssign(xmlId, offsetMin) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                            Text(label, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                            Text(xmlId, color = TextMuted, fontSize = 11.sp)
                        }
                    }
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TvActionButton(text = Loc.t("Close", lang), accentColor = NavySurface, onClick = onDismiss)
            }
        }
    }
}

@Composable
fun EpgProgramActionDialog(
    channel: ChannelItem,
    program: EpgProgram,
    lang: String,
    onSetReminder: () -> Unit,
    onScheduleRecording: () -> Unit,
    onDismiss: () -> Unit
) {
    val fmt = remember { SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()) }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 380.dp, max = 520.dp)
                .background(NavyPanel, RoundedCornerShape(18.dp))
                .border(2.dp, RoyalGold.copy(alpha = 0.85f), RoundedCornerShape(18.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(program.title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
            Text(
                text = "${channel.name}  ·  ${fmt.format(Date(program.startUtcMs))} – ${fmt.format(Date(program.endUtcMs))}",
                color = TurqBright,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            if (program.description.isNotBlank()) {
                Text(program.description, color = TextSecondary, fontSize = 13.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TvActionButton(
                    text = Loc.t("Set Reminder", lang),
                    icon = Icons.Default.NotificationsActive,
                    accentColor = RoyalGold,
                    contentColor = NavyDeep,
                    onClick = onSetReminder
                )
                TvActionButton(
                    text = Loc.t("Schedule Recording", lang),
                    icon = Icons.Default.FiberManualRecord,
                    accentColor = DangerRed,
                    onClick = onScheduleRecording
                )
                TvActionButton(
                    text = Loc.t("Close", lang),
                    accentColor = NavySurface,
                    onClick = onDismiss
                )
            }
        }
    }
}


@Composable
fun QrPairingDialog(
    pairingUrl: String,
    statusMessage: String,
    lang: String,
    onDismiss: () -> Unit
) {
    val qrBitmap = remember(pairingUrl) {
        QrCodeGenerator.generateBitmap(pairingUrl, sizePx = 420)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Row(
            modifier = Modifier
                .widthIn(min = 520.dp, max = 720.dp)
                .background(NavyPanel, RoundedCornerShape(20.dp))
                .border(2.dp, RoyalGold.copy(alpha = 0.85f), RoundedCornerShape(20.dp))
                .padding(24.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(216.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.White)
                    .padding(10.dp),
                contentAlignment = Alignment.Center
            ) {
                if (qrBitmap != null) {
                    Image(
                        bitmap = qrBitmap.asImageBitmap(),
                        contentDescription = "QR Pairing Code",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    CircularProgressIndicator(color = NavyDeep, modifier = Modifier.size(36.dp))
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = Loc.t("QR Phone Setup", lang),
                    color = Color.White,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Black
                )
                Text(
                    text = Loc.t("Scan QR with your phone camera", lang),
                    color = RoyalGoldLight,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = Loc.t("Or open this address on your phone browser:", lang),
                    color = TextSecondary,
                    fontSize = 12.sp
                )
                Text(
                    text = pairingUrl.ifBlank { "..." },
                    color = TurqBright,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(NavyDeep, RoundedCornerShape(10.dp))
                        .border(1.dp, NavyBorder, RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                )
                Text(
                    text = statusMessage.ifBlank { Loc.t("Waiting for server from phone...", lang) },
                    color = Color(0xFF4ADE80),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = Loc.t("Make sure phone and TV are on the same Wi-Fi", lang),
                    color = TextMuted,
                    fontSize = 11.sp
                )
                Row(
                    modifier = Modifier.padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TvActionButton(
                        text = Loc.t("Close", lang),
                        icon = Icons.Default.Close,
                        accentColor = NavySurface,
                        onClick = onDismiss
                    )
                }
            }
        }
    }
}
