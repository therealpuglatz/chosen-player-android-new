package com.chosenplayer.tv

import androidx.lifecycle.viewModelScope
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.player.NowPlaying
import com.chosenplayer.tv.sources.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

// ==================== VOD & SERIES + LIVE AUTOCOMPLETE SUGGESTIONS ====================

internal fun AppViewModel.cacheSeriesList(serverId: String, items: List<SeriesItem>) {
    if (items.isEmpty()) return
    val map = loadedSeriesCache.getOrPut(serverId) { LinkedHashMap() }
    for (it in items) map[it.uniqueKey] = it
}

internal fun AppViewModel.cacheVodList(serverId: String, items: List<VodItem>) {
    if (items.isEmpty()) return
    val map = loadedVodCache.getOrPut(serverId) { LinkedHashMap() }
    for (it in items) map[it.uniqueKey] = it
}

internal fun AppViewModel.localSeriesMatches(serverId: String, query: String): List<SeriesItem> {
    val qLower = query.trim().lowercase(Locale.ROOT)
    val tokens = qLower.split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (tokens.isEmpty()) return emptyList()
    val pool = loadedSeriesCache[serverId]?.values ?: emptyList()
    return pool.filter { s ->
        val hay = "${s.name} ${s.originalName}".lowercase(Locale.ROOT)
        tokens.all { hay.contains(it) }
    }.sortedWith(
        compareBy<SeriesItem> {
            val n = it.name.lowercase(Locale.ROOT)
            when {
                n == qLower -> 0
                n.startsWith(qLower) -> 1
                n.contains(qLower) -> 2
                else -> 3
            }
        }.thenBy { it.name.lowercase(Locale.ROOT) }
    )
}

internal fun AppViewModel.localVodMatches(serverId: String, query: String): List<VodItem> {
    val qLower = query.trim().lowercase(Locale.ROOT)
    val tokens = qLower.split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (tokens.isEmpty()) return emptyList()
    val pool = loadedVodCache[serverId]?.values ?: emptyList()
    return pool.filter { v ->
        val hay = "${v.name} ${v.originalName}".lowercase(Locale.ROOT)
        tokens.all { hay.contains(it) }
    }.sortedWith(
        compareBy<VodItem> {
            val n = it.name.lowercase(Locale.ROOT)
            when {
                n == qLower -> 0
                n.startsWith(qLower) -> 1
                n.contains(qLower) -> 2
                else -> 3
            }
        }.thenBy { it.name.lowercase(Locale.ROOT) }
    )
}

fun AppViewModel.onVodSearchQueryChanged(query: String) {
    val trimmed = query.trim()
    vodSuggestJob?.cancel()
    if (trimmed.length < 2) {
        _ui.value = _ui.value.copy(vodSearchQuery = query, vodSuggestions = emptyList(), vodSearching = false)
        if (trimmed.isEmpty()) loadVod(_ui.value.vodCategoryId, "")
        return
    }
    val srvId = resolveConnectedServerId() ?: run {
        _ui.value = _ui.value.copy(vodSearchQuery = query)
        return
    }
    val prov = providers[srvId] ?: return
    val instantLocal = localVodMatches(srvId, trimmed)
    _ui.value = _ui.value.copy(
        vodSearchQuery = query,
        vodSearching = true,
        vodSuggestions = instantLocal.take(12),
        vodItems = if (instantLocal.isNotEmpty()) instantLocal else _ui.value.vodItems
    )
    vodSuggestJob = viewModelScope.launch {
        delay(220)
        val remote = runCatching { prov.searchVod(trimmed) }.getOrDefault(emptyList())
        cacheVodList(srvId, remote)
        val merged = (remote + localVodMatches(srvId, trimmed)).distinctBy { it.uniqueKey }
        if (_ui.value.vodSearchQuery.trim() == trimmed) {
            _ui.value = _ui.value.copy(
                vodSearching = false,
                vodSuggestions = merged.take(12),
                vodItems = merged
            )
        }
    }
}

fun AppViewModel.loadVod(categoryId: String = "*", searchQuery: String = "") {
    val srvId = resolveConnectedServerId() ?: return
    val prov = providers[srvId] ?: return
    vodSuggestJob?.cancel()
    vodLoadJob?.cancel()
    vodMoreJob?.cancel()
    val trimmed = searchQuery.trim()
    val cacheKey = "$srvId|$categoryId"

    if (trimmed.length < 2) {
        val cached = synchronized(vodPageCache) { vodPageCache[cacheKey] }
        if (cached != null) {
            _ui.value = _ui.value.copy(
                activeServerId = srvId,
                vodCategoryId = categoryId,
                vodSearchQuery = searchQuery,
                vodWatchlistOnly = false,
                vodItems = cached.first,
                vodHasMore = cached.second,
                vodNextPage = cached.third,
                vodLoading = false,
                vodLoadingMore = false,
                vodSearching = false,
                vodSuggestions = emptyList()
            )
            return
        }
    }

    _ui.value = _ui.value.copy(
        activeServerId = srvId,
        vodLoading = true,
        vodLoadingMore = false,
        vodSearching = false,
        vodCategoryId = categoryId,
        vodSearchQuery = searchQuery,
        vodWatchlistOnly = false,
        vodNextPage = 1,
        vodHasMore = false,
        vodSuggestions = if (trimmed.length < 2) emptyList() else _ui.value.vodSuggestions
    )
    vodLoadJob = viewModelScope.launch {
        val srvState = _ui.value.servers.firstOrNull { it.profile.id == srvId }
        if (srvState != null && srvState.vodCategories.isEmpty()) {
            val fetchedCats = runCatching { prov.getCategories("vod") }.getOrDefault(emptyList())
            if (fetchedCats.isNotEmpty()) {
                updateServerState(srvId) { it.copy(vodCategories = fetchedCats) }
            }
        }
        val pageStep = if (prov is StalkerProvider) 3 else 1
        val (items, hasMore) = runCatching {
            if (trimmed.length >= 2) prov.searchVod(trimmed) to false
            else prov.getVodItems(categoryId, 1)
        }.getOrDefault(emptyList<VodItem>() to false)
        val deduped = items.distinctBy { it.uniqueKey }
        cacheVodList(srvId, deduped)
        val nextPage = 1 + pageStep
        if (trimmed.length < 2 && deduped.isNotEmpty()) {
            synchronized(vodPageCache) {
                if (vodPageCache.size > 40) vodPageCache.remove(vodPageCache.keys.first())
                vodPageCache[cacheKey] = Triple(deduped, hasMore, nextPage)
            }
        }
        _ui.value = _ui.value.copy(
            vodItems = deduped,
            vodHasMore = hasMore,
            vodNextPage = nextPage,
            vodSuggestions = if (trimmed.length >= 2) deduped.take(12) else emptyList(),
            vodLoading = false,
            vodLoadingMore = false
        )
    }
}

fun AppViewModel.loadMoreVod() {
    val st = _ui.value
    if (st.vodLoading || st.vodLoadingMore || !st.vodHasMore || st.vodSearchQuery.trim().length >= 2) return
    val srvId = resolveConnectedServerId() ?: return
    val prov = providers[srvId] ?: return
    val catId = st.vodCategoryId
    val reqPage = st.vodNextPage.coerceAtLeast(2)
    val cacheKey = "$srvId|$catId"
    _ui.value = st.copy(vodLoadingMore = true)

    vodMoreJob?.cancel()
    vodMoreJob = viewModelScope.launch {
        val pageStep = if (prov is StalkerProvider) 3 else 1
        val (fetched, hasMore) = runCatching {
            prov.getVodItems(catId, reqPage)
        }.getOrDefault(emptyList<VodItem>() to false)
        val cur = _ui.value
        if (cur.vodCategoryId != catId || cur.activeServerId != srvId) return@launch
        val existingKeys = cur.vodItems.map { it.uniqueKey }.toHashSet()
        val added = fetched.filter { existingKeys.add(it.uniqueKey) }
        val merged = if (added.isNotEmpty()) cur.vodItems + added else cur.vodItems
        val finalHasMore = hasMore && added.isNotEmpty()
        val nextPage = reqPage + pageStep
        if (added.isNotEmpty()) cacheVodList(srvId, added)
        synchronized(vodPageCache) {
            vodPageCache[cacheKey] = Triple(merged, finalHasMore, nextPage)
        }
        _ui.value = cur.copy(
            vodItems = merged,
            vodHasMore = finalHasMore,
            vodNextPage = nextPage,
            vodLoadingMore = false
        )
    }
}

fun AppViewModel.selectVod(item: VodItem) {
    if (_ui.value.selectedVod?.uniqueKey == item.uniqueKey && _ui.value.selectedImdbForKey == item.uniqueKey && _ui.value.selectedImdb != null) return
    _ui.value = _ui.value.copy(selectedVod = item, selectedImdb = null, selectedImdbForKey = item.uniqueKey, imdbLoading = true)
    imdbJob?.cancel()
    imdbJob = viewModelScope.launch {
        // Passing over many posters asks about none of them
        delay(400)
        val meta = runCatching { imdbService.lookup(item.originalName.ifBlank { item.name }, isSeries = item.isSeries) }.getOrNull()
        if (_ui.value.selectedImdbForKey == item.uniqueKey) {
            _ui.value = _ui.value.copy(selectedImdb = meta, imdbLoading = false)
        }
    }
}

fun AppViewModel.openVodDetails(item: VodItem) {
    if (askPin(isVodLocked()) { openVodDetails(item) }) return
    if (item.isSeries) {
        openSeriesDetails(
            SeriesItem(
                serverId = item.serverId,
                id = item.id,
                name = item.name,
                originalName = item.originalName,
                categoryId = item.categoryId,
                categoryName = item.categoryName,
                posterUrl = item.posterUrl,
                year = item.year,
                rating = item.rating,
                description = item.description,
                cmd = item.cmd
            )
        )
        return
    }
    _ui.value = _ui.value.copy(vodDetailsItem = item)
    selectVod(item)
}

fun AppViewModel.closeVodDetails() {
    _ui.value = _ui.value.copy(vodDetailsItem = null)
}

fun AppViewModel.playVod(item: VodItem, startPositionMs: Long = 0L) {
    if (item.serverId !in providers) return
    if (askPin(isVodLocked()) { playVod(item, startPositionMs) }) return
    startPlaying(NowPlaying.Movie(item), startPositionMs)
    _ui.value = _ui.value.copy(
        selectedVod = item,
        vodDetailsItem = null,
        previewingChannelKey = null,
        isFullscreen = true,
        statusBanner = if (startPositionMs > 10_000L) "▶ ${Loc.t("Resume", _ui.value.language)}: ${item.name} (${formatResumeClock(startPositionMs)})" else "${tr("Loading...")} ${item.name}"
    )
}

fun AppViewModel.onSeriesSearchQueryChanged(query: String) {
    val trimmed = query.trim()
    seriesSuggestJob?.cancel()
    if (trimmed.length < 2) {
        _ui.value = _ui.value.copy(seriesSearchQuery = query, seriesSuggestions = emptyList(), seriesSearching = false)
        if (trimmed.isEmpty()) loadSeries(_ui.value.seriesCategoryId, "")
        return
    }
    val srvId = resolveConnectedServerId() ?: run {
        _ui.value = _ui.value.copy(seriesSearchQuery = query)
        return
    }
    val prov = providers[srvId] ?: return
    val instantLocal = localSeriesMatches(srvId, trimmed)
    _ui.value = _ui.value.copy(
        seriesSearchQuery = query,
        seriesSearching = true,
        seriesSuggestions = instantLocal.take(12),
        seriesItems = instantLocal
    )
    seriesSuggestJob = viewModelScope.launch {
        delay(220)
        val remote = runCatching { prov.searchSeries(trimmed) }.getOrDefault(emptyList())
        cacheSeriesList(srvId, remote)
        val merged = (remote + localSeriesMatches(srvId, trimmed)).distinctBy { it.uniqueKey }
        if (_ui.value.seriesSearchQuery.trim() == trimmed) {
            _ui.value = _ui.value.copy(
                seriesSearching = false,
                seriesSuggestions = merged.take(12),
                seriesItems = merged
            )
        }
    }
}

fun AppViewModel.loadSeries(categoryId: String = "*", searchQuery: String = "") {
    val srvId = resolveConnectedServerId() ?: return
    val prov = providers[srvId] ?: return
    seriesSuggestJob?.cancel()
    seriesCatalogJob?.cancel()
    seriesMoreJob?.cancel()
    val trimmed = searchQuery.trim()
    val cacheKey = "$srvId|$categoryId"

    if (trimmed.length < 2) {
        val cached = synchronized(seriesPageCache) { seriesPageCache[cacheKey] }
        if (cached != null) {
            _ui.value = _ui.value.copy(
                activeServerId = srvId,
                seriesCategoryId = categoryId,
                seriesSearchQuery = searchQuery,
                seriesWatchlistOnly = false,
                seriesItems = cached.first,
                seriesHasMore = cached.second,
                seriesNextPage = cached.third,
                seriesLoading = false,
                seriesLoadingMore = false,
                seriesSearching = false,
                seriesSuggestions = emptyList()
            )
            return
        }
    }

    _ui.value = _ui.value.copy(
        activeServerId = srvId,
        seriesLoading = true,
        seriesLoadingMore = false,
        seriesSearching = false,
        seriesCategoryId = categoryId,
        seriesSearchQuery = searchQuery,
        seriesWatchlistOnly = false,
        seriesNextPage = 1,
        seriesHasMore = false,
        seriesSuggestions = if (trimmed.length < 2) emptyList() else _ui.value.seriesSuggestions
    )
    seriesCatalogJob = viewModelScope.launch {
        val srvState = _ui.value.servers.firstOrNull { it.profile.id == srvId }
        if (srvState != null && srvState.seriesCategories.isEmpty()) {
            val fetchedCats = runCatching { prov.getCategories("series") }.getOrDefault(emptyList())
            if (fetchedCats.isNotEmpty()) {
                updateServerState(srvId) { it.copy(seriesCategories = fetchedCats) }
            }
        }
        val pageStep = if (prov is StalkerProvider) 3 else 1
        val (items, hasMore) = runCatching {
            if (trimmed.length >= 2) prov.searchSeries(trimmed) to false
            else prov.getSeriesItems(categoryId, 1)
        }.getOrDefault(emptyList<SeriesItem>() to false)
        val deduped = items.distinctBy { it.uniqueKey }
        cacheSeriesList(srvId, deduped)
        val nextPage = 1 + pageStep
        if (trimmed.length < 2 && deduped.isNotEmpty()) {
            synchronized(seriesPageCache) {
                if (seriesPageCache.size > 40) seriesPageCache.remove(seriesPageCache.keys.first())
                seriesPageCache[cacheKey] = Triple(deduped, hasMore, nextPage)
            }
        }
        _ui.value = _ui.value.copy(
            seriesItems = deduped,
            seriesHasMore = hasMore,
            seriesNextPage = nextPage,
            seriesSuggestions = if (trimmed.length >= 2) deduped.take(12) else emptyList(),
            seriesLoading = false,
            seriesLoadingMore = false
        )
    }
}

fun AppViewModel.loadMoreSeries() {
    val st = _ui.value
    if (st.seriesLoading || st.seriesLoadingMore || !st.seriesHasMore || st.seriesSearchQuery.trim().length >= 2) return
    val srvId = resolveConnectedServerId() ?: return
    val prov = providers[srvId] ?: return
    val catId = st.seriesCategoryId
    val reqPage = st.seriesNextPage.coerceAtLeast(2)
    val cacheKey = "$srvId|$catId"
    _ui.value = st.copy(seriesLoadingMore = true)

    seriesMoreJob?.cancel()
    seriesMoreJob = viewModelScope.launch {
        val pageStep = if (prov is StalkerProvider) 3 else 1
        val (fetched, hasMore) = runCatching {
            prov.getSeriesItems(catId, reqPage)
        }.getOrDefault(emptyList<SeriesItem>() to false)
        val cur = _ui.value
        if (cur.seriesCategoryId != catId || cur.activeServerId != srvId) return@launch
        val existingKeys = cur.seriesItems.map { it.uniqueKey }.toHashSet()
        val added = fetched.filter { existingKeys.add(it.uniqueKey) }
        val merged = if (added.isNotEmpty()) cur.seriesItems + added else cur.seriesItems
        val finalHasMore = hasMore && added.isNotEmpty()
        val nextPage = reqPage + pageStep
        if (added.isNotEmpty()) cacheSeriesList(srvId, added)
        synchronized(seriesPageCache) {
            seriesPageCache[cacheKey] = Triple(merged, finalHasMore, nextPage)
        }
        _ui.value = cur.copy(
            seriesItems = merged,
            seriesHasMore = finalHasMore,
            seriesNextPage = nextPage,
            seriesLoadingMore = false
        )
    }
}

fun AppViewModel.openSeriesDetails(item: SeriesItem) {
    val prov = providers[item.serverId] ?: return
    if (askPin(isVodLocked()) { openSeriesDetails(item) }) return
    _ui.value = _ui.value.copy(
        selectedSeries = item,
        seriesDetailsItem = item,
        seasonsLoading = true,
        episodesLoading = false,
        seasons = emptyList(),
        selectedSeason = null,
        episodes = emptyList(),
        selectedImdb = null,
        selectedImdbForKey = item.uniqueKey,
        imdbLoading = true
    )
    imdbJob?.cancel()
    imdbJob = viewModelScope.launch {
        val meta = runCatching { imdbService.lookup(item.originalName.ifBlank { item.name }, isSeries = true) }.getOrNull()
        if (_ui.value.selectedImdbForKey == item.uniqueKey) {
            _ui.value = _ui.value.copy(selectedImdb = meta, imdbLoading = false)
        }
    }
    seriesLoadJob?.cancel()
    seriesLoadJob = viewModelScope.launch {
        try {
            val seas = runCatching { prov.getSeasons(item) }.getOrDefault(emptyList())
            val latestProg = getSeriesLatestProgress(item.serverId, item.id)
            val firstSeason = (if (latestProg != null) seas.firstOrNull { it.seasonNumber == latestProg.seasonNumber } else null)
                ?: seas.firstOrNull()
            _ui.value = _ui.value.copy(
                seasonsLoading = false,
                seasons = seas,
                selectedSeason = firstSeason,
                episodesLoading = firstSeason != null && firstSeason.preloadedEpisodes.isEmpty(),
                episodes = firstSeason?.preloadedEpisodes ?: emptyList()
            )
            if (firstSeason != null && firstSeason.preloadedEpisodes.isEmpty()) {
                val eps = runCatching { prov.getEpisodes(item, firstSeason) }.getOrDefault(emptyList())
                _ui.value = _ui.value.copy(episodesLoading = false, episodes = eps)
            }
        } catch (t: Throwable) {
            _ui.value = _ui.value.copy(
                seasonsLoading = false,
                episodesLoading = false,
                statusBanner = "${tr("Error")}: ${describe(t)}"
            )
        }
    }
}

fun AppViewModel.closeSeriesDetails() {
    _ui.value = _ui.value.copy(seriesDetailsItem = null)
}

fun AppViewModel.selectSeason(season: SeasonItem) {
    val series = _ui.value.selectedSeries ?: return
    val prov = providers[series.serverId] ?: return
    if (season.preloadedEpisodes.isNotEmpty()) {
        _ui.value = _ui.value.copy(
            selectedSeason = season,
            episodesLoading = false,
            episodes = season.preloadedEpisodes
        )
        return
    }
    _ui.value = _ui.value.copy(selectedSeason = season, episodesLoading = true, episodes = emptyList())
    seriesLoadJob?.cancel()
    seriesLoadJob = viewModelScope.launch {
        val eps = runCatching { prov.getEpisodes(series, season) }.getOrDefault(emptyList())
        _ui.value = _ui.value.copy(episodesLoading = false, episodes = eps)
    }
}

fun AppViewModel.playEpisode(series: SeriesItem, ep: EpisodeItem, startPositionMs: Long = -1L) {
    if (ep.serverId !in providers) return
    if (askPin(isVodLocked()) { playEpisode(series, ep, startPositionMs) }) return
    val effSeriesId = ep.seriesId.ifBlank { series.id }
    val epKey = "${ep.serverId}|ep|$effSeriesId|${ep.seasonNumber}|${ep.episodeNumber}"
    val altEpKey = "${ep.serverId}|ep|${series.id}|${ep.seasonNumber}|${ep.episodeNumber}"
    val resumeMs = when {
        startPositionMs >= 0L -> startPositionMs
        else -> (_ui.value.watchProgress[epKey] ?: _ui.value.watchProgress[altEpKey])?.takeIf { !it.isFinishedEpisode }?.positionMs ?: 0L
    }
    startPlaying(NowPlaying.Episode(series, ep), resumeMs)
    _ui.value = _ui.value.copy(
        selectedSeries = series,
        seriesDetailsItem = null,
        previewingChannelKey = null,
        isFullscreen = true
    )
}
