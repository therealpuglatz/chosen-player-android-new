package com.chosenplayer.tv

import androidx.lifecycle.viewModelScope
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.player.NowPlaying
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

// ==================== LIVE TV, INSTANT CATEGORY FOCUS, 2-CLICK PREVIEW/FULLSCREEN ====================

fun AppViewModel.selectActiveServer(serverId: String) {
    val savedCat = storage.loadSettings().lastCategoryByServer[serverId] ?: "*"
    liveEpgSearchJob?.cancel()
    archiveEpgSearchJob?.cancel()
    archivePrewarmJob?.cancel()
    _ui.value = _ui.value.copy(
        activeServerId = serverId,
        selectedCategoryId = savedCat,
        selectedRadioCategoryId = "*",
        archiveCategoryId = "*",
        archiveSearchQuery = "",
        archiveSearchEpgHits = emptyMap(),
        archiveSearchingEpg = false,
        archiveScanStatus = "",
        liveSearchQuery = "",
        liveSearchEpgHits = emptyMap(),
        liveSearchingEpg = false,
        categorySwitchNonce = _ui.value.categorySwitchNonce + 1,
        vodCategoryId = "*",
        vodSearchQuery = "",
        vodItems = emptyList(),
        vodSuggestions = emptyList(),
        seriesCategoryId = "*",
        seriesSearchQuery = "",
        seriesItems = emptyList(),
        seriesSuggestions = emptyList()
    )
    when (_ui.value.section) {
        MainSection.VOD -> loadVod("*", "")
        MainSection.SERIES -> loadSeries("*", "")
        else -> {}
    }
}

// Fix #2: Moving focus onto any category immediately switches displayed channels without pressing OK!
fun AppViewModel.onCategoryFocused(catId: String) {
    if (_ui.value.selectedCategoryId == catId && _ui.value.liveSearchQuery.isBlank()) return
    selectCategory(catId)
}

fun AppViewModel.selectCategory(catId: String) {
    liveEpgSearchJob?.cancel()
    liveCategoryLoadJob?.cancel()
    _ui.value = _ui.value.copy(
        selectedCategoryId = catId,
        liveSearchQuery = "",
        liveSearchEpgHits = emptyMap(),
        liveSearchingEpg = false,
        liveCategoryLoading = false,
        categorySwitchNonce = _ui.value.categorySwitchNonce + 1
    )
    val srvId = resolveConnectedServerId() ?: return
    val cur = storage.loadSettings()
    val cats = cur.lastCategoryByServer.toMutableMap()
    cats[srvId] = catId
    storage.saveSettings(cur.copy(lastCategoryByServer = cats))

    // On-demand fallback: if selected category currently has 0 channels in memory, fetch directly from server!
    if (catId != "*" && !catId.startsWith("custom:")) {
        val srvState = _ui.value.servers.firstOrNull { it.profile.id == srvId && it.connected }
        val hasAny = srvState?.liveChannels?.any { it.categoryId == catId || catId in it.categoryIds } == true
        val prov = providers[srvId]
        if (!hasAny && prov != null) {
            _ui.value = _ui.value.copy(liveCategoryLoading = true)
            liveCategoryLoadJob = viewModelScope.launch {
                delay(180)
                val fetched = runCatching { prov.getLiveChannels(catId) }.getOrDefault(emptyList())
                if (_ui.value.activeServerId != srvId || _ui.value.selectedCategoryId != catId) return@launch
                if (fetched.isNotEmpty()) {
                    updateServerState(srvId) { st ->
                        val byId = LinkedHashMap<String, ChannelItem>()
                        for (c in st.liveChannels) byId[c.id] = c
                        for (c in fetched) {
                            val prev = byId[c.id]
                            if (prev == null) {
                                byId[c.id] = c
                            } else {
                                val mergedCats = (prev.categoryIds + prev.categoryId + c.categoryIds + catId)
                                    .filter { it.isNotBlank() }.distinct()
                                byId[c.id] = prev.copy(categoryIds = mergedCats)
                            }
                        }
                        st.copy(liveChannels = byId.values.toList())
                    }
                }
                _ui.value = _ui.value.copy(liveCategoryLoading = false)
            }
        }
    }
}

fun AppViewModel.retriggerLiveEpgSearchIfActive() {
    val q = _ui.value.liveSearchQuery.trim()
    if (q.length >= 2) {
        runLiveEpgSearch(q, immediate = true)
    }
    val aq = _ui.value.archiveSearchQuery.trim()
    if (aq.length >= 2) {
        runArchiveEpgSearch(aq, immediate = true)
    }
}

fun AppViewModel.setLiveSearch(q: String) {
    val trimmed = q.trim()
    liveEpgSearchJob?.cancel()

    val nextSection = _ui.value.section

    if (trimmed.length < 2) {
        _ui.value = _ui.value.copy(
            section = nextSection,
            liveSearchQuery = q,
            liveSearchEpgHits = emptyMap(),
            liveSearchingEpg = false
        )
        return
    }

    _ui.value = _ui.value.copy(
        section = nextSection,
        liveSearchQuery = q
    )
    runLiveEpgSearch(trimmed, immediate = false)
}

internal fun AppViewModel.runLiveEpgSearch(trimmed: String, immediate: Boolean) {
    val srv = _ui.value.servers.firstOrNull { it.profile.id == _ui.value.activeServerId && it.connected }
        ?: _ui.value.servers.firstOrNull { it.connected }
    if (srv == null) {
        _ui.value = _ui.value.copy(liveSearchEpgHits = emptyMap(), liveSearchingEpg = false)
        return
    }

    if (epgEngine.loadedSourceCount == 0) {
        syncEpg(force = false)
    }

    val tokens = trimmed.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (tokens.isEmpty()) {
        _ui.value = _ui.value.copy(liveSearchEpgHits = emptyMap(), liveSearchingEpg = false)
        return
    }

    liveEpgSearchJob?.cancel()
    _ui.value = _ui.value.copy(liveSearchingEpg = true)
    liveEpgSearchJob = viewModelScope.launch {
        try {
            if (!immediate) delay(180)
            val epgHits = withContext(Dispatchers.Default) {
                epgEngine.findMatchingProgramsForChannels(
                    serverId = srv.profile.id,
                    serverOffsetMinutes = srv.profile.epgOffsetMinutes,
                    channels = srv.liveChannels,
                    tokens = tokens
                )
            }
            if (_ui.value.liveSearchQuery.trim() == trimmed) {
                _ui.value = _ui.value.copy(
                    liveSearchEpgHits = epgHits,
                    liveSearchingEpg = false
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            if (_ui.value.liveSearchQuery.trim() == trimmed) {
                _ui.value = _ui.value.copy(liveSearchingEpg = false)
            }
        } finally {
            if (_ui.value.liveSearchQuery.trim() == trimmed && _ui.value.liveSearchingEpg) {
                _ui.value = _ui.value.copy(liveSearchingEpg = false)
            }
        }
    }
}

fun AppViewModel.getDisplayedLiveChannels(): List<ChannelItem> {
    val state = _ui.value
    val activeSrv = state.servers.firstOrNull { it.profile.id == state.activeServerId && it.connected }
        ?: state.servers.firstOrNull { it.connected }
        ?: return emptyList()

    val q = state.liveSearchQuery.trim()
    val tokens = if (q.isNotEmpty()) q.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() } else emptyList()

    val hiddenChs = state.hiddenChannels
    val hiddenCats = state.hiddenCategories
    val baseList = when {
        state.selectedCategoryId.startsWith("custom:") -> {
            val gId = state.selectedCategoryId.removePrefix("custom:")
            val grp = state.customGroups.firstOrNull { it.id == gId }
            val keySet = grp?.channelKeys?.toSet() ?: emptySet()
            state.servers.filter { it.connected }.flatMap { it.liveChannels }.filter { it.uniqueKey in keySet }
        }
        tokens.isNotEmpty() -> {
            activeSrv.liveChannels.filter { it.uniqueKey !in hiddenChs }
        }
        state.selectedCategoryId == "*" -> {
            activeSrv.liveChannels.filter { ch ->
                ch.uniqueKey !in hiddenChs && "${ch.serverId}|${ch.categoryId}" !in hiddenCats
            }
        }
        else -> {
            activeSrv.liveChannels.filter { ch ->
                (ch.categoryId == state.selectedCategoryId || state.selectedCategoryId in ch.categoryIds) && ch.uniqueKey !in hiddenChs
            }
        }
    }

    val filtered = if (tokens.isEmpty()) {
        baseList
    } else {
        val epgHits = state.liveSearchEpgHits
        val now = System.currentTimeMillis()
        val matched = ArrayList<Pair<Int, ChannelItem>>()
        for (ch in baseList) {
            val hay = "${ch.name} ${ch.categoryName}".lowercase(Locale.ROOT)
            val nameMatch = tokens.all { hay.contains(it) }
            val epgProg = epgHits[ch.uniqueKey]
            if (!nameMatch && epgProg == null) continue

            val rank = when {
                epgProg != null && epgProg.isLiveAt(now) -> 0
                nameMatch -> 1
                epgProg != null && epgProg.startUtcMs > now -> 2
                else -> 3
            }
            matched.add(rank to ch)
        }
        matched.sortWith(compareBy<Pair<Int, ChannelItem>> { it.first }.thenBy { it.second.name.lowercase(Locale.ROOT) })
        matched.take(500).map { it.second }
    }
    activeLiveList = filtered
    return filtered
}

fun AppViewModel.getFavoriteChannels(): List<ChannelItem> {
    val favs = _ui.value.favorites
    if (favs.isEmpty()) return emptyList()
    return _ui.value.servers
        .filter { it.connected }
        .flatMap { it.liveChannels + it.radioChannels }
        .distinctBy { it.uniqueKey }
        .filter { it.uniqueKey in favs }
}

fun AppViewModel.toggleFavorite(channel: ChannelItem) {
    val next = _ui.value.favorites.toMutableSet()
    if (!next.add(channel.uniqueKey)) next.remove(channel.uniqueKey)
    storage.saveFavorites(next)
    _ui.value = _ui.value.copy(favorites = next)
}

fun AppViewModel.onChannelFocused(channel: ChannelItem) {
    if (_ui.value.selectedChannel?.uniqueKey == channel.uniqueKey) return
    _ui.value = _ui.value.copy(selectedChannel = channel)
    val srv = _ui.value.servers.firstOrNull { it.profile.id == channel.serverId }
    val offset = srv?.profile?.epgOffsetMinutes ?: 0
    val res = epgEngine.resolve(offset, channel)
    val now = System.currentTimeMillis()
    if (res.programs.none { it.isLiveAt(now) }) {
        val prov = providers[channel.serverId] ?: return
        focusEpgJob?.cancel()
        focusEpgJob = viewModelScope.launch {
            delay(280)
            val shortProgs = runCatching { prov.fetchChannelShortEpg(channel) }.getOrDefault(emptyList())
            if (shortProgs.isNotEmpty()) {
                epgEngine.setProviderPrograms(channel.serverId, channel.id, shortProgs)
                _ui.value = _ui.value.copy(epgRevision = _ui.value.epgRevision + 1)
            }
        }
    }
}

fun AppViewModel.selectChannel(channel: ChannelItem) {
    onChannelFocused(channel)
}

fun AppViewModel.onChannelClickedInLiveList(channel: ChannelItem, isCompactPhone: Boolean) {
    if (isCompactPhone) {
        playChannel(channel, goFullscreen = true)
        return
    }
    if (_ui.value.previewingChannelKey == channel.uniqueKey) {
        setFullscreen(true)
    } else {
        playChannel(channel, goFullscreen = false)
    }
}

fun AppViewModel.playChannel(channel: ChannelItem, goFullscreen: Boolean = true) {
    if (channel.serverId !in providers) return
    if (askPin(needsPin(channel)) { playChannel(channel, goFullscreen) }) return
    val prevKey = lastLiveKey?.takeIf { it != channel.uniqueKey } ?: _ui.value.previousChannelKey
    lastLiveKey = channel.uniqueKey
    val nextRecent = (listOf(channel.uniqueKey) + _ui.value.recentChannelKeys.filterNot { it == channel.uniqueKey }).take(25)

    _ui.value = _ui.value.copy(
        selectedChannel = channel,
        previewingChannelKey = channel.uniqueKey,
        previousChannelKey = prevKey,
        recentChannelKeys = nextRecent,
        playingRadioStation = null,
        isFullscreen = goFullscreen,
        zapNonce = if (goFullscreen) _ui.value.zapNonce + 1 else _ui.value.zapNonce
    )

    val curSettings = storage.loadSettings()
    val chMap = curSettings.lastChannelByServer.toMutableMap().apply { put(channel.serverId, channel.id) }
    val catMap = curSettings.lastCategoryByServer.toMutableMap().apply {
        if (channel.categoryId.isNotBlank()) put(channel.serverId, channel.categoryId)
    }
    val updatedSettings = curSettings.copy(
        lastServerId = channel.serverId,
        lastChannelByServer = chMap,
        lastCategoryByServer = catMap,
        recentChannelKeys = nextRecent
    )
    storage.saveSettings(updatedSettings)
    _ui.value = _ui.value.copy(appSettings = updatedSettings)

    val srv = _ui.value.servers.firstOrNull { it.profile.id == channel.serverId }
    val res = epgEngine.resolve(srv?.profile?.epgOffsetMinutes ?: 0, channel)
    val nowProg = res.programs.firstOrNull {
        it.isLiveAt(System.currentTimeMillis())
    }

    startPlaying(NowPlaying.Live(channel, subtitle = nowProg?.title ?: channel.categoryName))
}

fun AppViewModel.zapChannel(delta: Int) {
    val state = _ui.value
    val cur = state.playingChannel ?: state.selectedChannel ?: return
    var list = activeLiveList.ifEmpty { getDisplayedLiveChannels() }
    if (list.none { it.uniqueKey == cur.uniqueKey }) {
        // Another category was opened in the side list: move inside the category of the channel that plays
        list = state.servers.firstOrNull { it.profile.id == cur.serverId }?.liveChannels.orEmpty()
            .filter { it.categoryId == cur.categoryId && (it.uniqueKey == cur.uniqueKey || it.uniqueKey !in state.hiddenChannels) }
    }
    list = list.filter { it.uniqueKey == cur.uniqueKey || !needsPin(it) }
    val idx = list.indexOfFirst { it.uniqueKey == cur.uniqueKey }
    if (idx < 0) return
    playChannel(list[(idx + delta + list.size) % list.size], goFullscreen = state.isFullscreen)
}

// ==================== RADIO WORKSPACE (FIX #4) ====================

fun AppViewModel.selectRadioCategory(catId: String) {
    if (_ui.value.selectedRadioCategoryId == catId && _ui.value.radioSearchQuery.isBlank()) return
    _ui.value = _ui.value.copy(selectedRadioCategoryId = catId, radioSearchQuery = "")
}

fun AppViewModel.setRadioSearch(q: String) {
    _ui.value = _ui.value.copy(radioSearchQuery = q)
}

fun AppViewModel.getDisplayedRadioStations(): List<ChannelItem> {
    val state = _ui.value
    val activeSrv = state.servers.firstOrNull { it.profile.id == state.activeServerId && it.connected }
        ?: state.servers.firstOrNull { it.connected }
        ?: return emptyList()

    val q = state.radioSearchQuery.trim()
    val tokens = if (q.isNotEmpty()) q.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() } else emptyList()
    val base = if (tokens.isNotEmpty() || state.selectedRadioCategoryId == "*") {
        activeSrv.radioChannels
    } else {
        activeSrv.radioChannels.filter { it.categoryId == state.selectedRadioCategoryId }
    }
    return if (tokens.isEmpty()) base else base.filter { ch ->
        val hay = "${ch.name} ${ch.categoryName}".lowercase(Locale.ROOT)
        tokens.all { hay.contains(it) }
    }
}

fun AppViewModel.playRadioStation(station: ChannelItem) {
    if (station.serverId !in providers) return
    startPlaying(NowPlaying.Radio(station))
    _ui.value = _ui.value.copy(
        playingRadioStation = station,
        previewingChannelKey = null,
        statusBanner = "📻 ${station.name}"
    )
}

fun AppViewModel.stopRadio() {
    stopPlayback()
    _ui.value = _ui.value.copy(statusBanner = tr("Radio stopped"))
}

// ==================== CHANNEL CONTEXT MENU (LONG-PRESS OK) ====================

fun AppViewModel.openChannelContextMenu(channel: ChannelItem) {
    _ui.value = _ui.value.copy(selectedChannel = channel, contextMenuChannel = channel)
}

fun AppViewModel.closeChannelContextMenu() {
    _ui.value = _ui.value.copy(contextMenuChannel = null)
}

// ==================== v2.0 PREVIOUS CHANNEL & HISTORY ====================

fun AppViewModel.switchToPreviousChannel(): Boolean {
    val prevKey = _ui.value.previousChannelKey ?: return false
    val ch = _ui.value.servers.filter { it.connected }
        .flatMap { it.liveChannels }
        .firstOrNull { it.uniqueKey == prevKey } ?: return false
    playChannel(ch, goFullscreen = _ui.value.isFullscreen)
    return true
}

fun AppViewModel.getRecentChannels(): List<ChannelItem> {
    val keys = _ui.value.recentChannelKeys
    if (keys.isEmpty()) return emptyList()
    val byKey = _ui.value.servers.filter { it.connected }
        .flatMap { it.liveChannels }
        .associateBy { it.uniqueKey }
    return keys.mapNotNull { byKey[it] }
}

// ==================== v2.0 HIDE CATEGORIES / CHANNELS & CUSTOM GROUPS ====================

fun AppViewModel.openManageGroupsDialog() {
    _ui.value = _ui.value.copy(showManageGroupsDialog = true)
}

fun AppViewModel.closeManageGroupsDialog() {
    _ui.value = _ui.value.copy(showManageGroupsDialog = false)
}

fun AppViewModel.toggleHideCategory(serverId: String, categoryId: String) {
    val key = "$serverId|$categoryId"
    val next = _ui.value.hiddenCategories.toMutableSet()
    if (!next.add(key)) next.remove(key)
    storage.saveHiddenCategories(next)
    val nextCat = if (_ui.value.selectedCategoryId == categoryId && key in next) "*" else _ui.value.selectedCategoryId
    _ui.value = _ui.value.copy(hiddenCategories = next, selectedCategoryId = nextCat)
}

fun AppViewModel.toggleHideChannel(channel: ChannelItem) {
    val next = _ui.value.hiddenChannels.toMutableSet()
    if (!next.add(channel.uniqueKey)) next.remove(channel.uniqueKey)
    storage.saveHiddenChannels(next)
    _ui.value = _ui.value.copy(hiddenChannels = next, contextMenuChannel = null)
    if (channel.uniqueKey in next) showBanner("Hidden. To show it again: Manage Groups, Show All Hidden", channel.name)
}

fun AppViewModel.unhideAllCategoriesAndChannels() {
    storage.saveHiddenCategories(emptySet())
    storage.saveHiddenChannels(emptySet())
    _ui.value = _ui.value.copy(hiddenCategories = emptySet(), hiddenChannels = emptySet())
}

fun AppViewModel.createCustomGroup(name: String) {
    val clean = name.trim()
    if (clean.isEmpty()) return
    val next = _ui.value.customGroups + CustomGroup(name = clean)
    storage.saveCustomGroups(next)
    _ui.value = _ui.value.copy(customGroups = next)
}

fun AppViewModel.deleteCustomGroup(groupId: String) {
    val next = _ui.value.customGroups.filterNot { it.id == groupId }
    storage.saveCustomGroups(next)
    val nextCat = if (_ui.value.selectedCategoryId == "custom:$groupId") "*" else _ui.value.selectedCategoryId
    _ui.value = _ui.value.copy(customGroups = next, selectedCategoryId = nextCat)
}

fun AppViewModel.toggleChannelInCustomGroup(groupId: String, channel: ChannelItem) {
    val next = _ui.value.customGroups.map { grp ->
        if (grp.id != groupId) grp
        else {
            val keys = grp.channelKeys.toMutableList()
            if (channel.uniqueKey in keys) keys.remove(channel.uniqueKey) else keys.add(channel.uniqueKey)
            grp.copy(channelKeys = keys)
        }
    }
    storage.saveCustomGroups(next)
    _ui.value = _ui.value.copy(customGroups = next)
}
