package com.chosenplayer.tv

import androidx.lifecycle.viewModelScope
import com.chosenplayer.tv.epg.SearchQuery
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.player.ArchiveLink
import com.chosenplayer.tv.player.NowPlaying
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ==================== CATCHUP ARCHIVE ====================

internal fun AppViewModel.findBestOverlappingProviderSlot(provSlots: List<EpgProgram>, target: EpgProgram): EpgProgram? {
    if (provSlots.isEmpty()) return null
    val playable = provSlots.filter { it.providerProgramId.isNotBlank() || it.providerCmd.isNotBlank() }
    if (playable.isEmpty()) return null
    var best: EpgProgram? = null
    var bestOverlap = -1L
    for (slot in playable) {
        val ovStart = maxOf(slot.startUtcMs, target.startUtcMs)
        val ovEnd = minOf(slot.endUtcMs, target.endUtcMs)
        val overlap = ovEnd - ovStart
        if (overlap > bestOverlap) {
            bestOverlap = overlap
            best = slot
        }
    }
    if (best != null && bestOverlap > 0L) return best
    var minDist = 5_400_000L // 90 min
    for (slot in playable) {
        val d = kotlin.math.abs(slot.startUtcMs - target.startUtcMs)
        if (d < minDist) {
            minDist = d
            best = slot
        }
    }
    return best
}

fun AppViewModel.openCatchupForChannel(channel: ChannelItem) {
    if (askPin(needsPin(channel)) { openCatchupForChannel(channel) }) return
    val srv = _ui.value.servers.firstOrNull { it.profile.id == channel.serverId }
    val offset = srv?.profile?.epgOffsetMinutes ?: 0
    val res = epgEngine.resolve(offset, channel)
    val now = System.currentTimeMillis()
    val serverShiftMs = offset * 60_000L
    val archiveHorizonMs = archiveReachMs(channel)
    val xmltvPast = res.programs
        .filter {
            !com.chosenplayer.tv.epg.ChannelNormalizer.isPlaceholderProgramTitle(it.title) &&
                it.startUtcMs <= now &&
                it.endUtcMs >= now - archiveHorizonMs
        }
        .sortedByDescending { it.startUtcMs }

    _ui.value = _ui.value.copy(
        contextMenuChannel = null,
        showCatchupDialog = true,
        catchupLoading = true,
        catchupChannel = channel,
        catchupPrograms = xmltvPast
    )

    val known = pastPrograms[channel.uniqueKey]?.programs.orEmpty()
    if (known.isNotEmpty()) {
        _ui.value = _ui.value.copy(catchupPrograms = known.asReversed().map { it.shifted(serverShiftMs) })
    }

    if (channel.serverId in providers) {
        viewModelScope.launch {
            val merged = askForPast(channel, xmltvPast, known, serverShiftMs)
            _ui.value = _ui.value.copy(catchupLoading = false, catchupPrograms = merged)
        }
    } else {
        _ui.value = _ui.value.copy(catchupLoading = false)
    }
}

/** Asks the server what the channel showed, and joins the answer with the guide and with what was known before. */
internal suspend fun AppViewModel.askForPast(
    channel: ChannelItem, xmltvPast: List<EpgProgram>, known: List<EpgProgram>, serverShiftMs: Long
): List<EpgProgram> {
    val now = System.currentTimeMillis()
    val prov = providers[channel.serverId] ?: return xmltvPast
    val provPast = runCatching { prov.fetchCatchupPrograms(channel) }.getOrDefault(emptyList())
    val provIsPlaceholder = provPast.isEmpty() ||
        com.chosenplayer.tv.epg.ChannelNormalizer.isPlaceholderCatchupList(provPast)
    if (!provIsPlaceholder && provPast.isNotEmpty()) {
        rememberPast(channel, provPast)
        epgEngine.mergeProviderPrograms(channel.serverId, channel.id, provPast)
    }
    return when {
        provIsPlaceholder && xmltvPast.isNotEmpty() -> {
            // Replace TimeShift placeholders with real XMLTV programs while attaching the overlapping Stalker slot's providerProgramId/providerCmd!
            xmltvPast.map { xp ->
                val slot = findBestOverlappingProviderSlot(provPast, xp.original())
                if (slot != null) {
                    xp.copy(
                        providerProgramId = slot.providerProgramId.ifBlank { xp.providerProgramId },
                        providerCmd = slot.providerCmd.ifBlank { xp.providerCmd }
                    )
                } else xp
            }
        }
        provPast.isNotEmpty() || known.isNotEmpty() -> {
            // What was read before may go back more days than this answer
            val told = provPast.mapTo(HashSet()) { it.startUtcMs }
            (provPast + known.filter { it.startUtcMs !in told && it.endUtcMs <= now - serverShiftMs })
                .sortedByDescending { it.startUtcMs }.map { it.shifted(serverShiftMs) }
        }
        else -> xmltvPast
    }
}

fun AppViewModel.closeCatchupDialog() {
    _ui.value = _ui.value.copy(showCatchupDialog = false, catchupLoading = false)
}

fun AppViewModel.playCatchupProgram(channel: ChannelItem, program: EpgProgram, startPositionMs: Long = 0L) {
    if (channel.serverId !in providers) return
    if (askPin(needsPin(channel)) { playCatchupProgram(channel, program, startPositionMs) }) return
    startPlaying(NowPlaying.Catchup(channel, program), startPositionMs)
    _ui.value = _ui.value.copy(
        showCatchupDialog = false,
        previewingChannelKey = null,
        isFullscreen = true
    )
    if (startPositionMs > 10_000L) {
        _ui.value = _ui.value.copy(statusBanner = "▶ ${tr("Resume")}: ${program.title} (${formatResumeClock(startPositionMs)})")
    }
}

// ==================== THE PROGRAM THAT WAS STOPPED IN THE MIDDLE ====================

internal fun archiveReachMs(channel: ChannelItem): Long = (channel.archiveHours.takeIf { it > 0 } ?: 72) * 3_600_000L

/** Remembers where the viewer is, so that the app opens there next time. A program that was seen to its end is forgotten. */
internal fun AppViewModel.keepArchivePlace(target: NowPlaying.Catchup) {
    // A program that never opened must not replace the one that was really watched
    if (!player.hasPlayed) return
    val prog = player.progress.value
    val position = target.skippedMs + prog.positionMs
    val length = if (prog.durationMs > 0L) target.skippedMs + prog.durationMs else target.program.endUtcMs - target.program.startUtcMs
    if (length - position < ARCHIVE_END_MS) {
        forgetArchivePlace()
        return
    }
    // The server went back to the beginning by itself, and the viewer may only have looked and left
    if (position < 10_000L && archivePlace.channelId == target.channel.id && archivePlace.program == target.program) return
    saveArchivePlace(ArchivePlace(target.serverId, target.channel.id, target.program, position))
    val settings = storage.loadSettings()
    if (settings.lastServerId != target.serverId) storage.saveSettings(settings.copy(lastServerId = target.serverId))
}

internal fun AppViewModel.forgetArchivePlace() = saveArchivePlace(ArchivePlace())

private fun AppViewModel.saveArchivePlace(place: ArchivePlace) {
    if (place == archivePlace) return
    archivePlace = place
    storage.saveArchivePlace(place)
}

/** The channel of the program to go on with on this server, as long as the server still keeps the program. */
internal fun AppViewModel.archiveChannelToResume(serverId: String, channels: List<ChannelItem>): ChannelItem? {
    if (archivePlace.serverId != serverId) return null
    val channel = channels.firstOrNull { it.id == archivePlace.channelId } ?: return null
    return channel.takeIf { archivePlace.program.startUtcMs > System.currentTimeMillis() - archiveReachMs(it) }
}

/** Some servers send the archive without a way to jump inside it. Many links say when to begin, so the link itself begins later. */
internal fun AppViewModel.beginArchiveLater(wantedMs: Long): Boolean {
    val target = _ui.value.nowPlaying as? NowPlaying.Catchup ?: return false
    val skipMs = wantedMs / 60_000L * 60_000L // the links know only whole minutes
    if (skipMs == 0L) return false
    if (!ArchiveLink.canBeginLater(player.currentUrl)) {
        showBanner(FROM_THE_BEGINNING)
        return false
    }
    openArchive(target.copy(skippedMs = target.skippedMs + skipMs), onlyOneTry = true)
    return true
}

/** The server did not bring the place in the middle. Whatever happens, the program itself opens, as it does from the list. */
internal fun AppViewModel.onArchiveJumpFailed(wantedMs: Long, opened: Boolean) {
    val target = _ui.value.nowPlaying as? NowPlaying.Catchup ?: return
    if (skipLostRest()) return
    if (opened && beginArchiveLater(wantedMs)) return
    openArchive(target.copy(skippedMs = 0L), onlyOneTry = false)
    showBanner(FROM_THE_BEGINNING)
}

internal fun AppViewModel.openArchive(target: NowPlaying.Catchup, onlyOneTry: Boolean) {
    reconnect.reset()
    player.prepareLoading(target.title, target.subtitle, isLive = false, jumpsAfterOpening = true, onlyOneTry = onlyOneTry)
    _ui.value = _ui.value.copy(nowPlaying = target)
    openStream(target, 0L)
}

private const val FROM_THE_BEGINNING = "The server could not go on from the middle. Playing from the beginning"

private const val ARCHIVE_END_MS = 60_000L

// ==================== ARCHIVE (CATCHUP-ENABLED CHANNELS) ====================

fun AppViewModel.selectArchiveCategory(catId: String) {
    if (_ui.value.archiveCategoryId == catId) return
    _ui.value = _ui.value.copy(archiveCategoryId = catId)
}

fun AppViewModel.setArchiveSearch(q: String) {
    val trimmed = q.trim()
    _ui.value = _ui.value.copy(archiveSearchQuery = q)
    if (trimmed.length >= 2) {
        runArchiveSearch(trimmed, again = false)
    } else {
        archiveEpgSearchJob?.cancel()
        _ui.value = _ui.value.copy(archiveSearchEpgHits = emptyMap(), archiveSearchingEpg = false, archiveScanStatus = "")
    }
}

/** Goes over what is known on the TV. What the server still has to tell is added by [readPast] when it comes. */
internal fun AppViewModel.runArchiveSearch(trimmed: String, again: Boolean) {
    val srv = searchedServer() ?: return
    archiveEpgSearchJob?.cancel()
    if (!again) _ui.value = _ui.value.copy(archiveSearchingEpg = true)
    archiveEpgSearchJob = viewModelScope.launch {
        delay(if (again) 400 else 200)
        val query = SearchQuery(trimmed)
        val result = withContext(Dispatchers.Default) {
            runCatching {
                epgEngine.search(
                    serverId = srv.profile.id,
                    serverOffsetMinutes = srv.profile.epgOffsetMinutes,
                    channels = srv.liveChannels,
                    query = query,
                    past = true,
                    archive = { pastPrograms[it.uniqueKey]?.programs },
                    include = { it.hasArchive },
                    onTitles = { found -> withContext(Dispatchers.Main) { showArchiveHits(found, query) } }
                )
            }
        }
        currentCoroutineContext().ensureActive()
        result.getOrNull()?.let { showArchiveHits(it, query) }
        _ui.value = _ui.value.copy(archiveSearchingEpg = false)
        readPast(srv.profile.id, searching = true)
    }
}

/** The server may have told something in the meantime, and that stays too. */
private fun AppViewModel.showArchiveHits(found: Map<String, EpgProgram>, query: SearchQuery) {
    _ui.value = _ui.value.copy(archiveSearchEpgHits = _ui.value.archiveSearchEpgHits.filterValues { query.inProgram(it) } + found)
}

fun AppViewModel.getArchiveChannels(): List<ChannelItem> {
    val state = _ui.value
    val activeSrv = searchedServer() ?: return emptyList()
    val query = SearchQuery(state.archiveSearchQuery)
    val base = activeSrv.liveChannels.filter { ch ->
        ch.hasArchive && ch.uniqueKey !in state.hiddenChannels &&
            (!query.isEmpty || state.archiveCategoryId == "*" || ch.categoryId == state.archiveCategoryId || state.archiveCategoryId in ch.categoryIds)
    }.distinctBy { it.uniqueKey }
    if (query.isEmpty) return base

    val matched = ArrayList<Pair<Int, ChannelItem>>()
    for (ch in base) {
        val program = state.archiveSearchEpgHits[ch.uniqueKey]?.takeIf { query.inProgram(it) }
        val rank = when {
            program != null && query.inTitle(program) -> 0
            query.inChannel(ch.name, ch.categoryName) -> 1
            program != null -> 2
            else -> continue
        }
        matched.add(rank to ch)
    }
    matched.sortWith(compareBy<Pair<Int, ChannelItem>> { it.first }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.second.name })
    return matched.take(500).map { it.second }
}

// ==================== LIVE SPORTS GUIDE ====================

fun AppViewModel.setSportsQuery(q: String) {
    _ui.value = _ui.value.copy(sportsQuery = q)
}

fun AppViewModel.setSportsOnlyWithEpg(v: Boolean) {
    _ui.value = _ui.value.copy(sportsOnlyWithEpg = v)
}

fun AppViewModel.refreshSportsGuide() {
    _ui.value = _ui.value.copy(sportsLoading = true)
    viewModelScope.launch {
        val rows = withContext(Dispatchers.Default) {
            val now = System.currentTimeMillis()
            val out = ArrayList<SportsGuideRow>()
            for (srv in _ui.value.servers.filter { it.connected }) {
                val off = srv.profile.epgOffsetMinutes
                for (ch in srv.liveChannels) {
                    if (!ch.isSports) continue
                    val res = epgEngine.resolve(off, ch)
                    val cur = res.programs.firstOrNull { it.isLiveAt(now) }
                    val nxt = res.programs.firstOrNull { it.startUtcMs > now }
                    out.add(SportsGuideRow(srv.profile.id, srv.profile.name, ch, cur, nxt, res.sourceLabel))
                }
            }
            out.sortWith(compareByDescending<SportsGuideRow> { it.current != null }.thenBy { it.channel.countryHint }.thenBy { it.channel.name })
            out
        }
        val anyWithEpg = rows.any { it.current != null }
        _ui.value = _ui.value.copy(
            sportsRows = rows,
            sportsLoading = false,
            sportsOnlyWithEpg = anyWithEpg
        )
    }
}
