package com.chosenplayer.tv

import androidx.lifecycle.viewModelScope
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.player.NowPlaying
import kotlinx.coroutines.launch
import java.util.Locale

// ==================== v2.0 CONTINUE WATCHING, WATCHED EPISODES & WATCHLIST ====================

fun AppViewModel.saveActiveVodProgressIfNeeded() {
    val target = _ui.value.nowPlaying
    if (target !is NowPlaying.Movie && target !is NowPlaying.Episode) return
    val prog = player.progress.value
    if (prog.positionMs < 10_000L) return
    if (prog.durationMs in 1L..59_999L) return

    val frac = if (prog.durationMs > 0L) prog.positionMs.toFloat() / prog.durationMs.toFloat() else 0f
    val nextMap = _ui.value.watchProgress.toMutableMap()
    val nextWatched = _ui.value.watchedEpisodes.toMutableSet()

    // The length is unknown until the movie opens: keep the one from last time
    fun durationFor(key: String) = prog.durationMs.takeIf { it > 0L } ?: nextMap[key]?.durationMs ?: 0L

    if (target is NowPlaying.Movie) {
        val mov = target.item
        if (frac >= 0.92f) {
            nextMap.remove(mov.uniqueKey)
        } else {
            nextMap[mov.uniqueKey] = WatchProgressEntry(
                mediaKey = mov.uniqueKey,
                serverId = mov.serverId,
                mediaType = "vod",
                itemId = mov.id,
                title = mov.name,
                subtitle = mov.categoryName,
                posterUrl = mov.posterUrl,
                positionMs = prog.positionMs,
                durationMs = durationFor(mov.uniqueKey),
                updatedAtMs = System.currentTimeMillis(),
                cmd = mov.cmd,
                streamUrl = mov.streamUrl,
                containerExtension = mov.containerExtension
            )
        }
    } else if (target is NowPlaying.Episode) {
        val ser = target.series
        val ep = target.episode
        val effSeriesId = ep.seriesId.ifBlank { ser.id }
        val epKey = "${ep.serverId}|ep|$effSeriesId|${ep.seasonNumber}|${ep.episodeNumber}"
        if (frac >= 0.90f) {
            nextMap.remove(epKey)
            nextWatched.add(epKey)
        } else {
            nextMap[epKey] = WatchProgressEntry(
                mediaKey = epKey,
                serverId = ser.serverId,
                mediaType = "episode",
                itemId = ep.id,
                seriesId = ser.id,
                title = ser.name,
                subtitle = "S%02dE%02d · %s".format(ep.seasonNumber, ep.episodeNumber, ep.title),
                posterUrl = ser.posterUrl,
                positionMs = prog.positionMs,
                durationMs = durationFor(epKey),
                seasonNumber = ep.seasonNumber,
                episodeNumber = ep.episodeNumber,
                updatedAtMs = System.currentTimeMillis(),
                cmd = ep.cmd,
                streamUrl = ep.streamUrl,
                containerExtension = ep.containerExtension
            )
        }
    }

    storage.saveWatchProgress(nextMap)
    storage.saveWatchedEpisodes(nextWatched)
    _ui.value = _ui.value.copy(watchProgress = nextMap, watchedEpisodes = nextWatched)
}

internal fun AppViewModel.formatResumeClock(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

fun AppViewModel.getContinueWatchingForType(mediaType: String): List<WatchProgressEntry> {
    return _ui.value.watchProgress.values
        .filter { it.mediaType == mediaType }
        .sortedByDescending { it.updatedAtMs }
        .take(12)
}

fun AppViewModel.getSeriesLatestProgress(serverId: String, seriesId: String): WatchProgressEntry? {
    if (serverId.isBlank() || seriesId.isBlank()) return null
    return _ui.value.watchProgress.values
        .filter {
            it.mediaType == "episode" &&
                it.serverId == serverId &&
                it.positionMs > 10_000L &&
                (it.seriesId == seriesId || it.mediaKey.startsWith("$serverId|ep|$seriesId|"))
        }
        .maxByOrNull { it.updatedAtMs }
}

fun AppViewModel.getUnifiedVodWatchlist(query: String = ""): List<WatchlistEntry> {
    val st = _ui.value
    val byKey = LinkedHashMap<String, WatchlistEntry>()
    // 1. All In-Progress / Continue Watching movies first (sorted by most recently watched)
    val inProgress = st.watchProgress.values
        .filter { it.mediaType == "vod" && it.positionMs >= 10_000L }
        .sortedByDescending { it.updatedAtMs }
    for (p in inProgress) {
        val existingWl = st.watchlist.firstOrNull { it.mediaKey == p.mediaKey }
        byKey[p.mediaKey] = existingWl ?: WatchlistEntry(
            mediaKey = p.mediaKey,
            serverId = p.serverId,
            mediaType = "vod",
            itemId = p.itemId,
            title = p.title,
            posterUrl = p.posterUrl,
            categoryName = p.subtitle,
            cmd = p.cmd,
            streamUrl = p.streamUrl,
            containerExtension = p.containerExtension
        )
    }
    // 2. All manually bookmarked movies
    for (w in st.watchlist) {
        if (w.mediaType == "vod") byKey.putIfAbsent(w.mediaKey, w)
    }
    val q = query.trim().lowercase(Locale.ROOT)
    val list = byKey.values.toList()
    return if (q.isEmpty()) list else list.filter { it.title.lowercase(Locale.ROOT).contains(q) }
}

fun AppViewModel.getUnifiedSeriesWatchlist(query: String = ""): List<WatchlistEntry> {
    val st = _ui.value
    val byKey = LinkedHashMap<String, WatchlistEntry>()
    // 1. All In-Progress / Continue Watching series first (most recently watched episode per series)
    val latestBySeries = st.watchProgress.values
        .filter { it.mediaType == "episode" && it.positionMs >= 10_000L && it.seriesId.isNotBlank() }
        .sortedByDescending { it.updatedAtMs }
    for (p in latestBySeries) {
        val sKey = "${p.serverId}|series|${p.seriesId}"
        if (byKey.containsKey(sKey)) continue
        val existingWl = st.watchlist.firstOrNull { it.mediaKey == sKey }
        val cached = loadedSeriesCache[p.serverId]?.get(sKey)
            ?: st.seriesItems.firstOrNull { it.uniqueKey == sKey }
        byKey[sKey] = existingWl ?: WatchlistEntry(
            mediaKey = sKey,
            serverId = p.serverId,
            mediaType = "series",
            itemId = p.seriesId,
            title = cached?.name ?: p.title,
            posterUrl = (cached?.posterUrl ?: "").ifBlank { p.posterUrl },
            year = cached?.year ?: "",
            rating = cached?.rating ?: "",
            originalName = cached?.originalName ?: "",
            categoryId = cached?.categoryId ?: "",
            categoryName = cached?.categoryName ?: "",
            cmd = cached?.cmd ?: ""
        )
    }
    // 2. All manually bookmarked series
    for (w in st.watchlist) {
        if (w.mediaType == "series") byKey.putIfAbsent(w.mediaKey, w)
    }
    val q = query.trim().lowercase(Locale.ROOT)
    val list = byKey.values.toList()
    return if (q.isEmpty()) list else list.filter { it.title.lowercase(Locale.ROOT).contains(q) }
}

fun AppViewModel.toggleVodWatchlistMode() {
    _ui.value = _ui.value.copy(vodWatchlistOnly = !_ui.value.vodWatchlistOnly)
}

fun AppViewModel.toggleSeriesWatchlistMode() {
    _ui.value = _ui.value.copy(seriesWatchlistOnly = !_ui.value.seriesWatchlistOnly)
}

fun AppViewModel.toggleWatchlistVod(movie: VodItem) {
    val next = _ui.value.watchlist.toMutableList()
    val idx = next.indexOfFirst { it.mediaKey == movie.uniqueKey }
    val lang = _ui.value.language
    val banner = if (idx >= 0) {
        next.removeAt(idx)
        "${Loc.t("Removed from Watchlist", lang)}: ${movie.name}"
    } else {
        next.add(
            0,
            WatchlistEntry(
                mediaKey = movie.uniqueKey,
                serverId = movie.serverId,
                mediaType = "vod",
                itemId = movie.id,
                title = movie.name,
                posterUrl = movie.posterUrl,
                year = movie.year,
                rating = movie.rating,
                originalName = movie.originalName,
                categoryId = movie.categoryId,
                categoryName = movie.categoryName,
                cmd = movie.cmd,
                streamUrl = movie.streamUrl,
                containerExtension = movie.containerExtension
            )
        )
        "★ ${Loc.t("Added to Watchlist", lang)}: ${movie.name}"
    }
    storage.saveWatchlist(next)
    _ui.value = _ui.value.copy(watchlist = next, statusBanner = banner)
}

fun AppViewModel.toggleWatchlistSeries(series: SeriesItem) {
    val next = _ui.value.watchlist.toMutableList()
    val idx = next.indexOfFirst { it.mediaKey == series.uniqueKey }
    val lang = _ui.value.language
    val banner = if (idx >= 0) {
        next.removeAt(idx)
        "${Loc.t("Removed from Watchlist", lang)}: ${series.name}"
    } else {
        next.add(
            0,
            WatchlistEntry(
                mediaKey = series.uniqueKey,
                serverId = series.serverId,
                mediaType = "series",
                itemId = series.id,
                title = series.name,
                posterUrl = series.posterUrl,
                year = series.year,
                rating = series.rating,
                originalName = series.originalName,
                categoryId = series.categoryId,
                categoryName = series.categoryName,
                cmd = series.cmd
            )
        )
        "★ ${Loc.t("Added to Watchlist", lang)}: ${series.name}"
    }
    storage.saveWatchlist(next)
    _ui.value = _ui.value.copy(watchlist = next, statusBanner = banner)
}

/** Continues a movie or an episode from the place where it was stopped. */
fun AppViewModel.resumeFromEntry(entry: WatchProgressEntry) {
    if (entry.serverId !in providers) {
        showBanner("Connect a server first", entry.title)
        return
    }
    if (entry.mediaType == "vod") {
        resumeVodFromEntry(entry)
        return
    }
    val series = loadedSeriesCache[entry.serverId]?.values?.firstOrNull { it.id == entry.seriesId }
        ?: SeriesItem(serverId = entry.serverId, id = entry.seriesId, name = entry.title, posterUrl = entry.posterUrl)
    resumeSeriesFromProgress(series, entry)
}

internal fun AppViewModel.resumeVodFromEntry(entry: WatchProgressEntry) {
    val cached = loadedVodCache[entry.serverId]?.get(entry.mediaKey)
        ?: _ui.value.vodItems.firstOrNull { it.uniqueKey == entry.mediaKey }
    if (cached != null) {
        playVod(cached, startPositionMs = entry.positionMs)
    } else {
        val stub = VodItem(
            serverId = entry.serverId,
            id = entry.itemId,
            name = entry.title,
            categoryName = entry.subtitle,
            posterUrl = entry.posterUrl,
            cmd = entry.cmd,
            streamUrl = entry.streamUrl,
            containerExtension = entry.containerExtension
        )
        playVod(stub, startPositionMs = entry.positionMs)
    }
}

fun AppViewModel.resumeSeriesFromProgress(series: SeriesItem, progress: WatchProgressEntry) {
    val prov = providers[series.serverId] ?: return
    if (askPin(isVodLocked()) { resumeSeriesFromProgress(series, progress) }) return
    val canDirectPlay = progress.streamUrl.isNotBlank() ||
        (prov.type != SourceType.STALKER && progress.itemId.isNotBlank()) ||
        (prov.type == SourceType.STALKER && progress.cmd.isNotBlank())
    if (canDirectPlay) {
        val epTitle = progress.subtitle.substringAfter("· ", progress.subtitle).ifBlank {
            "Episode ${progress.episodeNumber}"
        }
        val ep = EpisodeItem(
            serverId = series.serverId,
            seriesId = series.id,
            seasonNumber = progress.seasonNumber,
            episodeNumber = progress.episodeNumber,
            id = progress.itemId,
            title = epTitle,
            streamUrl = progress.streamUrl,
            cmd = progress.cmd,
            containerExtension = progress.containerExtension
        )
        _ui.value = _ui.value.copy(
            statusBanner = "▶ ${Loc.t("Resume", _ui.value.language)}: ${series.name} S%02dE%02d (${formatResumeClock(progress.positionMs)})".format(progress.seasonNumber, progress.episodeNumber)
        )
        playEpisode(series, ep, startPositionMs = progress.positionMs)
        return
    }

    // Legacy saved progress without cmd/streamUrl: resolve exact season & episode from portal, then auto-resume!
    _ui.value = _ui.value.copy(
        statusBanner = "▶ ${Loc.t("Resume", _ui.value.language)}: ${series.name} S%02dE%02d...".format(progress.seasonNumber, progress.episodeNumber)
    )
    seriesLoadJob?.cancel()
    seriesLoadJob = viewModelScope.launch {
        val seas = runCatching { prov.getSeasons(series) }.getOrDefault(emptyList())
        val targetSeason = seas.firstOrNull { it.seasonNumber == progress.seasonNumber } ?: seas.firstOrNull()
        if (targetSeason != null) {
            val eps = targetSeason.preloadedEpisodes.ifEmpty {
                runCatching { prov.getEpisodes(series, targetSeason) }.getOrDefault(emptyList())
            }
            val targetEp = eps.firstOrNull { it.episodeNumber == progress.episodeNumber }
                ?: eps.firstOrNull { it.id == progress.itemId }
            if (targetEp != null) {
                playEpisode(series, targetEp, startPositionMs = progress.positionMs)
                return@launch
            }
        }
        openSeriesDetails(series)
    }
}

internal fun AppViewModel.resolveWatchlistVodItem(entry: WatchlistEntry): VodItem {
    val prog = _ui.value.watchProgress[entry.mediaKey]
    return loadedVodCache[entry.serverId]?.get(entry.mediaKey)
        ?: _ui.value.vodItems.firstOrNull { it.uniqueKey == entry.mediaKey }
        ?: VodItem(
            serverId = entry.serverId,
            id = entry.itemId,
            name = entry.title,
            originalName = entry.originalName,
            categoryId = entry.categoryId,
            categoryName = entry.categoryName,
            posterUrl = entry.posterUrl,
            year = entry.year,
            rating = entry.rating,
            cmd = entry.cmd.ifBlank { prog?.cmd ?: "" },
            streamUrl = entry.streamUrl.ifBlank { prog?.streamUrl ?: "" },
            containerExtension = entry.containerExtension.ifBlank { prog?.containerExtension ?: "mp4" }
        )
}

internal fun AppViewModel.resolveWatchlistSeriesItem(entry: WatchlistEntry): SeriesItem {
    return loadedSeriesCache[entry.serverId]?.get(entry.mediaKey)
        ?: _ui.value.seriesItems.firstOrNull { it.uniqueKey == entry.mediaKey }
        ?: SeriesItem(
            serverId = entry.serverId,
            id = entry.itemId,
            name = entry.title,
            originalName = entry.originalName,
            categoryId = entry.categoryId,
            categoryName = entry.categoryName,
            posterUrl = entry.posterUrl,
            year = entry.year,
            rating = entry.rating,
            cmd = entry.cmd
        )
}

fun AppViewModel.openWatchlistVod(entry: WatchlistEntry, forceDetails: Boolean = false) {
    val item = resolveWatchlistVodItem(entry)
    val resumeMs = _ui.value.watchProgress[entry.mediaKey]?.positionMs ?: 0L
    if (!forceDetails && resumeMs > 10_000L && providers.containsKey(item.serverId)) {
        playVod(item, startPositionMs = resumeMs)
    } else {
        openVodDetails(item)
    }
}

fun AppViewModel.openWatchlistSeries(entry: WatchlistEntry, forceDetails: Boolean = false) {
    val item = resolveWatchlistSeriesItem(entry)
    val latest = getSeriesLatestProgress(entry.serverId, entry.itemId)
    if (!forceDetails && latest != null && latest.positionMs > 10_000L && providers.containsKey(item.serverId)) {
        resumeSeriesFromProgress(item, latest)
    } else {
        openSeriesDetails(item)
    }
}
