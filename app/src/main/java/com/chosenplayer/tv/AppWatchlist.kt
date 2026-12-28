package com.chosenplayer.tv

import androidx.lifecycle.viewModelScope
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.player.NowPlaying
import com.chosenplayer.tv.sources.SourceProvider
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.util.Locale

// ==================== v2.0 CONTINUE WATCHING, WATCHED EPISODES & WATCHLIST ====================

fun AppViewModel.saveActiveVodProgressIfNeeded() {
    val target = _ui.value.nowPlaying
    if (target is NowPlaying.Catchup) keepArchivePlace(target)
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
        val entry = WatchProgressEntry(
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
        if (entry.isFinishedEpisode) nextWatched.add(epKey)
        // Of the finished episodes only the last one says where the viewer is
        nextMap.values.removeAll { it.isFinishedEpisode && it.serverId == entry.serverId && it.seriesId == entry.seriesId }
        nextMap[epKey] = entry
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

/** Movies and series together, the last watched first. The same list opens from the movies and from the series. */
fun AppViewModel.getWatchlist(query: String = ""): List<WatchlistEntry> =
    (getUnifiedVodWatchlist(query) + getUnifiedSeriesWatchlist(query)).sortedByDescending { watchProgressOf(it)?.updatedAtMs ?: 0L }

fun AppViewModel.watchProgressOf(entry: WatchlistEntry): WatchProgressEntry? =
    if (entry.mediaType == "series") getSeriesLatestProgress(entry.serverId, entry.itemId) else _ui.value.watchProgress[entry.mediaKey]

fun AppViewModel.toggleVodWatchlistMode() {
    val open = !_ui.value.vodWatchlistOnly
    // An old search would hide a part of the list, or all of it
    if (open && _ui.value.vodSearchQuery.isNotEmpty()) loadVod(_ui.value.vodCategoryId, "")
    _ui.value = _ui.value.copy(vodWatchlistOnly = open)
}

fun AppViewModel.toggleSeriesWatchlistMode() {
    val open = !_ui.value.seriesWatchlistOnly
    if (open && _ui.value.seriesSearchQuery.isNotEmpty()) loadSeries(_ui.value.seriesCategoryId, "")
    _ui.value = _ui.value.copy(seriesWatchlistOnly = open)
}

// ==================== WHAT CAN BE DONE WITH AN ITEM OF THE LIST ====================

fun AppViewModel.openWatchMenu(entry: WatchlistEntry) {
    val series = if (entry.mediaType == "series") resolveWatchlistSeriesItem(entry) else null
    showWatchMenu(
        WatchMenu(
            title = entry.title,
            posterUrl = entry.posterUrl,
            movie = if (series == null) resolveWatchlistVodItem(entry) else null,
            series = series,
            progress = watchProgressOf(entry)
        )
    )
}

fun AppViewModel.openContinueMenu(entry: WatchProgressEntry) {
    val isSeries = entry.mediaType == "episode"
    showWatchMenu(
        WatchMenu(
            title = entry.title,
            posterUrl = entry.posterUrl,
            movie = if (isSeries) null else movieOf(entry),
            series = if (isSeries) seriesOf(entry) else null,
            progress = entry,
            fromHome = true
        )
    )
}

private fun AppViewModel.showWatchMenu(menu: WatchMenu) {
    val serverId = menu.series?.serverId ?: menu.movie?.serverId ?: return
    nextEpisodeJob?.cancel()
    val provider = providers[serverId]
    val series = menu.series
    val progress = menu.progress
    val lookForNext = provider != null && series != null && progress != null
    _ui.value = _ui.value.copy(watchMenu = menu.copy(online = provider != null, nextNote = if (lookForNext) WatchMenu.LOOKING_FOR_NEXT else ""))
    if (provider == null || series == null || progress == null) return
    nextEpisodeJob = viewModelScope.launch {
        val found = runCatching { findNextEpisode(provider, series, progress) }
        ensureActive() // closed meanwhile, and maybe opened for something else
        val current = _ui.value.watchMenu ?: return@launch
        val next = found.getOrNull()
        val note = when {
            next != null -> ""
            found.isSuccess -> "This is the last episode"
            else -> "The next episode could not be checked"
        }
        _ui.value = _ui.value.copy(watchMenu = current.copy(nextEpisode = next, nextNote = note, playNextWhenFound = false))
        if (next != null && current.playNextWhenFound) playNextEpisode()
    }
}

private suspend fun findNextEpisode(provider: SourceProvider, series: SeriesItem, after: WatchProgressEntry): EpisodeItem? {
    val seasons = provider.getSeasons(series)
    if (seasons.isEmpty()) throw IllegalStateException("No seasons")
    suspend fun episodesOf(number: Int): List<EpisodeItem> = seasons.filter { it.seasonNumber == number }
        .flatMap { season -> season.preloadedEpisodes.ifEmpty { provider.getEpisodes(series, season) } }
    episodesOf(after.seasonNumber).filter { it.episodeNumber > after.episodeNumber }.minByOrNull { it.episodeNumber }?.let { return it }
    for (number in seasons.map { it.seasonNumber }.filter { it > after.seasonNumber }.distinct().sorted()) {
        episodesOf(number).minByOrNull { it.episodeNumber }?.let { return it }
    }
    return null
}

fun AppViewModel.closeWatchMenu() {
    nextEpisodeJob?.cancel()
    _ui.value = _ui.value.copy(watchMenu = null)
}

fun AppViewModel.playNextEpisode() {
    val menu = _ui.value.watchMenu ?: return
    val series = menu.series ?: return
    val next = menu.nextEpisode
    if (next == null) {
        // Pressed before the server answered
        if (nextEpisodeJob?.isActive == true) _ui.value = _ui.value.copy(watchMenu = menu.copy(playNextWhenFound = true))
        return
    }
    closeWatchMenu()
    playEpisode(series, next)
}

fun AppViewModel.playFromMenu(fromStart: Boolean) {
    val menu = _ui.value.watchMenu ?: return
    closeWatchMenu()
    val progress = menu.progress
    val position = if (fromStart || progress == null || progress.isFinishedEpisode) 0L else progress.positionMs
    if (menu.movie != null) playVod(menu.movie, position)
    else if (menu.series != null && progress != null) resumeSeriesFromProgress(menu.series, progress, position)
}

fun AppViewModel.openDetailsFromMenu() {
    val menu = _ui.value.watchMenu ?: return
    closeWatchMenu()
    menu.movie?.let { openVodDetails(it) }
    menu.series?.let { openSeriesDetails(it) }
}

/** From the home screen only the place in this movie or episode is forgotten. From the watch list the whole item goes. */
fun AppViewModel.removeFromMenu() {
    val menu = _ui.value.watchMenu ?: return
    closeWatchMenu()
    val st = _ui.value
    val key = menu.movie?.uniqueKey ?: menu.series?.uniqueKey ?: return
    val series = menu.series
    val progress = if (menu.fromHome || series == null) {
        st.watchProgress - (menu.progress?.mediaKey ?: key)
    } else {
        st.watchProgress.filterValues { !(it.mediaType == "episode" && it.serverId == series.serverId && it.seriesId == series.id) }
    }
    val watchlist = if (menu.fromHome) st.watchlist else st.watchlist.filter { it.mediaKey != key }
    storage.saveWatchProgress(progress)
    storage.saveWatchlist(watchlist)
    _ui.value = st.copy(watchProgress = progress, watchlist = watchlist)
    showBanner(if (menu.fromHome) "Removed from Continue Watching" else "Removed from Watchlist", menu.title)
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
    resumeSeriesFromProgress(seriesOf(entry), entry)
}

private fun AppViewModel.seriesOf(entry: WatchProgressEntry): SeriesItem =
    loadedSeriesCache[entry.serverId]?.values?.firstOrNull { it.id == entry.seriesId }
        ?: SeriesItem(serverId = entry.serverId, id = entry.seriesId, name = entry.title, posterUrl = entry.posterUrl)

private fun AppViewModel.movieOf(entry: WatchProgressEntry): VodItem =
    loadedVodCache[entry.serverId]?.get(entry.mediaKey)
        ?: _ui.value.vodItems.firstOrNull { it.uniqueKey == entry.mediaKey }
        ?: VodItem(
            serverId = entry.serverId,
            id = entry.itemId,
            name = entry.title,
            categoryName = entry.subtitle,
            posterUrl = entry.posterUrl,
            cmd = entry.cmd,
            streamUrl = entry.streamUrl,
            containerExtension = entry.containerExtension
        )

internal fun AppViewModel.resumeVodFromEntry(entry: WatchProgressEntry) {
    playVod(movieOf(entry), startPositionMs = entry.positionMs)
}

fun AppViewModel.resumeSeriesFromProgress(series: SeriesItem, progress: WatchProgressEntry, positionMs: Long = progress.positionMs) {
    val prov = providers[series.serverId] ?: return
    if (askPin(isVodLocked()) { resumeSeriesFromProgress(series, progress, positionMs) }) return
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
            statusBanner = "▶ ${if (positionMs > 0L) tr("Resume") + ": " else ""}${series.name} S%02dE%02d (${formatResumeClock(positionMs)})".format(progress.seasonNumber, progress.episodeNumber)
        )
        playEpisode(series, ep, startPositionMs = positionMs)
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
                playEpisode(series, targetEp, startPositionMs = positionMs)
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
    if (!forceDetails && latest?.isFinishedEpisode == true) {
        openWatchMenu(entry)
    } else if (!forceDetails && latest != null && latest.positionMs > 10_000L && providers.containsKey(item.serverId)) {
        resumeSeriesFromProgress(item, latest)
    } else {
        openSeriesDetails(item)
    }
}
