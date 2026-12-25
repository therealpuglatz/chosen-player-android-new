package com.chosenplayer.tv

import androidx.lifecycle.viewModelScope
import com.chosenplayer.tv.epg.EpgEngine
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.player.NowPlaying
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.Locale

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
    val archiveHorizonMs = (channel.archiveHours.takeIf { it > 0 } ?: 72) * 3_600_000L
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

    val cachedPast = archiveCatchupCache[channel.uniqueKey]
    if (!cachedPast.isNullOrEmpty() && !com.chosenplayer.tv.epg.ChannelNormalizer.isPlaceholderCatchupList(cachedPast)) {
        _ui.value = _ui.value.copy(catchupPrograms = cachedPast.map { it.shifted(serverShiftMs) })
    }

    val prov = providers[channel.serverId]
    if (prov != null) {
        viewModelScope.launch {
            val provPast = runCatching { prov.fetchCatchupPrograms(channel) }.getOrDefault(emptyList())
            val provIsPlaceholder = provPast.isEmpty() ||
                com.chosenplayer.tv.epg.ChannelNormalizer.isPlaceholderCatchupList(provPast)
            if (!provIsPlaceholder && provPast.isNotEmpty()) {
                archiveCatchupCache[channel.uniqueKey] = provPast
                epgEngine.mergeProviderPrograms(channel.serverId, channel.id, provPast)
            }
            val merged = when {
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
                provPast.isNotEmpty() -> provPast.map { it.shifted(serverShiftMs) }
                else -> xmltvPast
            }
            _ui.value = _ui.value.copy(catchupLoading = false, catchupPrograms = merged)
        }
    } else {
        _ui.value = _ui.value.copy(catchupLoading = false)
    }
}

fun AppViewModel.closeCatchupDialog() {
    _ui.value = _ui.value.copy(showCatchupDialog = false, catchupLoading = false)
}

fun AppViewModel.playCatchupProgram(channel: ChannelItem, program: EpgProgram) {
    if (channel.serverId !in providers) return
    if (askPin(needsPin(channel)) { playCatchupProgram(channel, program) }) return
    startPlaying(NowPlaying.Catchup(channel, program))
    _ui.value = _ui.value.copy(
        showCatchupDialog = false,
        previewingChannelKey = null,
        isFullscreen = true
    )
}

// ==================== ARCHIVE (CATCHUP-ENABLED CHANNELS) ====================

fun AppViewModel.selectArchiveCategory(catId: String) {
    if (_ui.value.archiveCategoryId == catId) return
    _ui.value = _ui.value.copy(archiveCategoryId = catId)
}

internal fun AppViewModel.persistArchiveCacheForServer(serverId: String) {
    val prefix = "$serverId|"
    val snap = HashMap<String, List<EpgProgram>>()
    for ((k, v) in archiveCatchupCache) {
        if (k.startsWith(prefix)) snap[k] = v
    }
    if (snap.isNotEmpty()) {
        storage.saveArchiveEpgCache(serverId, snap)
    }
}

internal fun AppViewModel.isSportsSearchQuery(tokens: List<String>): Boolean {
    val sportsWords = setOf(
        "nba", "nfl", "nhl", "mlb", "ufc", "mma", "f1", "wwe", "atp", "wta", "pga", "fifa", "uefa",
        "sport", "sports", "football", "soccer", "basketball", "tennis", "boxing", "golf", "cricket",
        "rugby", "racing", "premier", "champions", "euroleague", "warriors", "lakers", "celtics", "knicks",
        "ספורט", "כדורגל", "כדורסל", "ליגה", "מכבי", "הפועל", "טניס", "אלופות"
    )
    return tokens.any { it in sportsWords }
}

fun AppViewModel.prewarmArchiveCatchupCache(targetServerId: String? = null) {
    val srv = if (targetServerId != null) {
        _ui.value.servers.firstOrNull { it.profile.id == targetServerId && it.connected }
    } else {
        _ui.value.servers.firstOrNull { it.profile.id == _ui.value.activeServerId && it.connected }
            ?: _ui.value.servers.firstOrNull { it.connected }
    } ?: return
    val prov = providers[srv.profile.id] ?: return
    val hiddenChs = _ui.value.hiddenChannels
    val archiveChannels = srv.liveChannels.filter { it.hasArchive && it.uniqueKey !in hiddenChs }
    if (archiveChannels.isEmpty() || archiveChannels.size > 160) return

    // Prioritize sports & channels without XMLTV past EPG first during background prewarm
    val uncached = archiveChannels
        .filter { !archiveCatchupCache.containsKey(it.uniqueKey) }
        .sortedBy { ch ->
            val hasXml = epgEngine.hasRecentPastPrograms(srv.profile.epgOffsetMinutes, ch)
            when {
                ch.isSports && !hasXml -> 0
                !hasXml -> 1
                ch.isSports -> 2
                else -> 3
            }
        }
    if (uncached.isEmpty()) return

    archivePrewarmJob?.cancel()
    archivePrewarmJob = viewModelScope.launch(Dispatchers.IO) {
        // Nobody waits for this, and many requests at once make some servers block the user
        val gate = Semaphore(2)
        var updatedAny = false
        coroutineScope {
            uncached.map { ch ->
                async {
                    if (_ui.value.archiveSearchingEpg || archiveCatchupCache.containsKey(ch.uniqueKey)) return@async
                    gate.withPermit {
                        if (_ui.value.archiveSearchingEpg || archiveCatchupCache.containsKey(ch.uniqueKey)) return@withPermit
                        val progs = withTimeoutOrNull(9_000L) {
                            runCatching { prov.fetchCatchupProgramsForIndex(ch) }.getOrNull()
                        }
                        delay(250)
                        if (progs == null) return@withPermit
                        archiveCatchupCache[ch.uniqueKey] = progs
                        updatedAny = true
                        if (progs.isNotEmpty() && !com.chosenplayer.tv.epg.ChannelNormalizer.isPlaceholderCatchupList(progs)) {
                            epgEngine.mergeProviderPrograms(ch.serverId, ch.id, progs)
                        }
                    }
                }
            }.awaitAll()
        }
        if (updatedAny) {
            persistArchiveCacheForServer(srv.profile.id)
        }
    }
}

fun AppViewModel.setArchiveSearch(q: String) {
    val trimmed = q.trim()
    archiveEpgSearchJob?.cancel()
    if (trimmed.length < 2) {
        _ui.value = _ui.value.copy(
            archiveSearchQuery = q,
            archiveSearchEpgHits = emptyMap(),
            archiveSearchingEpg = false,
            archiveScanStatus = ""
        )
        return
    }
    _ui.value = _ui.value.copy(archiveSearchQuery = q)
    runArchiveEpgSearch(trimmed, immediate = false)
}

internal fun AppViewModel.runArchiveEpgSearch(trimmed: String, immediate: Boolean) {
    val srv = _ui.value.servers.firstOrNull { it.profile.id == _ui.value.activeServerId && it.connected }
        ?: _ui.value.servers.firstOrNull { it.connected }
    if (srv == null) {
        _ui.value = _ui.value.copy(archiveSearchEpgHits = emptyMap(), archiveSearchingEpg = false, archiveScanStatus = "")
        return
    }
    val tokens = trimmed.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (tokens.isEmpty()) {
        _ui.value = _ui.value.copy(archiveSearchEpgHits = emptyMap(), archiveSearchingEpg = false, archiveScanStatus = "")
        return
    }
    val hiddenChs = _ui.value.hiddenChannels
    val allArchive = srv.liveChannels.filter { it.hasArchive && it.uniqueKey !in hiddenChs }
    if (allArchive.isEmpty()) {
        _ui.value = _ui.value.copy(archiveSearchEpgHits = emptyMap(), archiveSearchingEpg = false, archiveScanStatus = "")
        return
    }

    val catId = _ui.value.archiveCategoryId
    val sportsQuery = isSportsSearchQuery(tokens)
    archivePrewarmJob?.cancel()
    archiveEpgSearchJob?.cancel()
    _ui.value = _ui.value.copy(archiveSearchingEpg = true, archiveScanStatus = "")
    archiveEpgSearchJob = viewModelScope.launch {
        try {
            if (!immediate) delay(200)
            // The archive answers of the server are kept with its own times
            val shiftMs = srv.profile.epgOffsetMinutes * 60_000L
            val checkNow = System.currentTimeMillis() - shiftMs

            // Phase 1 (<20ms): Instant search across RAM/Disk archive cache + XMLTV/Provider EPG!
            val mergedHits = ConcurrentHashMap<String, EpgProgram>()
            val (instantHits, toScan) = withContext(Dispatchers.Default) {
                val xmlHits = epgEngine.findMatchingProgramsForChannels(
                    serverId = srv.profile.id,
                    serverOffsetMinutes = srv.profile.epgOffsetMinutes,
                    channels = allArchive,
                    tokens = tokens,
                    preferArchivePast = true
                )
                val out = LinkedHashMap<String, EpgProgram>(xmlHits)
                for (ch in allArchive) {
                    val cached = archiveCatchupCache[ch.uniqueKey] ?: continue
                    val hit = com.chosenplayer.tv.epg.EpgEngine.pickBestArchiveProgram(cached, tokens, checkNow)
                    if (hit != null) out[ch.uniqueKey] = hit.shifted(shiftMs)
                }

                // Smart Priority Order for uncached channels:
                // 0 = Sports channels first if sports query (hits SKY SPORTS+ HD in 2-3 seconds!)
                // 1 = Active category channels
                // 2 = Channels missing XMLTV past EPG (most likely to have server-only archive EPG)
                // 3 = Remaining uncached archive channels
                val uncachedOrdered = allArchive
                    .filter { !archiveCatchupCache.containsKey(it.uniqueKey) }
                    .sortedBy { ch ->
                        val inCat = catId != "*" && (ch.categoryId == catId || catId in ch.categoryIds)
                        val hasXml = epgEngine.hasRecentPastPrograms(srv.profile.epgOffsetMinutes, ch)
                        when {
                            sportsQuery && ch.isSports -> 0
                            inCat && !hasXml -> 1
                            inCat -> 2
                            !hasXml -> 3
                            else -> 4
                        }
                    }
                    .take(160)
                out to uncachedOrdered
            }
            mergedHits.putAll(instantHits)
            if (_ui.value.archiveSearchQuery.trim() != trimmed) return@launch
            _ui.value = _ui.value.copy(archiveSearchEpgHits = LinkedHashMap(mergedHits))

            // Phase 2: ask the server about the channels that are still unknown, a few at a time
            val prov = providers[srv.profile.id]
            if (prov != null && toScan.isNotEmpty()) {
                val lang = _ui.value.language
                val scanLabel = Loc.t("Scanning archive EPG", lang)
                val total = toScan.size
                val doneCount = AtomicInteger(0)
                val lastUiUpdateMs = java.util.concurrent.atomic.AtomicLong(0L)
                val gate = Semaphore(5)

                _ui.value = _ui.value.copy(archiveScanStatus = "$scanLabel (0/$total)...")
                withContext(Dispatchers.IO) {
                    coroutineScope {
                        toScan.map { ch ->
                            async {
                                gate.withPermit {
                                    if (_ui.value.archiveSearchQuery.trim() != trimmed) return@withPermit
                                    val progs = withTimeoutOrNull(9_000L) {
                                        runCatching { prov.fetchCatchupProgramsForIndex(ch) }.getOrNull()
                                    }.also { if (it != null) archiveCatchupCache[ch.uniqueKey] = it } ?: emptyList()
                                    if (progs.isNotEmpty() && !com.chosenplayer.tv.epg.ChannelNormalizer.isPlaceholderCatchupList(progs)) {
                                        epgEngine.mergeProviderPrograms(ch.serverId, ch.id, progs)
                                    }
                                    val hit = com.chosenplayer.tv.epg.EpgEngine.pickBestArchiveProgram(progs, tokens, checkNow)
                                    val foundHit = hit != null
                                    if (hit != null) {
                                        mergedHits[ch.uniqueKey] = hit.shifted(shiftMs)
                                    }
                                    val done = doneCount.incrementAndGet()
                                    val nowMs = System.currentTimeMillis()
                                    val shouldPushUi = foundHit || done == total || (nowMs - lastUiUpdateMs.get() >= 350L)
                                    if (shouldPushUi && _ui.value.archiveSearchQuery.trim() == trimmed) {
                                        lastUiUpdateMs.set(nowMs)
                                        _ui.value = _ui.value.copy(
                                            archiveSearchEpgHits = LinkedHashMap(mergedHits),
                                            archiveScanStatus = "$scanLabel ($done/$total)..."
                                        )
                                    }
                                }
                            }
                        }.awaitAll()
                    }
                    // Persist full archive index to disk (4-hour TTL) so future searches are <20ms!
                    persistArchiveCacheForServer(srv.profile.id)
                }
            }

            if (_ui.value.archiveSearchQuery.trim() == trimmed) {
                _ui.value = _ui.value.copy(
                    archiveSearchEpgHits = LinkedHashMap(mergedHits),
                    archiveSearchingEpg = false,
                    archiveScanStatus = ""
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            if (_ui.value.archiveSearchQuery.trim() == trimmed) {
                _ui.value = _ui.value.copy(archiveSearchingEpg = false, archiveScanStatus = "")
            }
        } finally {
            if (_ui.value.archiveSearchQuery.trim() == trimmed && _ui.value.archiveSearchingEpg) {
                _ui.value = _ui.value.copy(archiveSearchingEpg = false, archiveScanStatus = "")
            }
        }
    }
}

fun AppViewModel.getArchiveChannels(): List<ChannelItem> {
    val state = _ui.value
    val activeSrv = state.servers.firstOrNull { it.profile.id == state.activeServerId && it.connected }
        ?: state.servers.firstOrNull { it.connected }
        ?: return emptyList()
    val hiddenChs = state.hiddenChannels
    val q = state.archiveSearchQuery.trim()
    val tokens = if (q.isNotEmpty()) q.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() } else emptyList()

    val base = activeSrv.liveChannels.filter { ch ->
        if (!ch.hasArchive || ch.uniqueKey in hiddenChs) return@filter false
        if (tokens.isEmpty() && state.archiveCategoryId != "*") {
            if (ch.categoryId != state.archiveCategoryId && state.archiveCategoryId !in ch.categoryIds) return@filter false
        }
        true
    }

    if (tokens.isEmpty()) return base

    val epgHits = state.archiveSearchEpgHits
    val matched = ArrayList<Pair<Int, ChannelItem>>()
    for (ch in base) {
        val hay = "${ch.name} ${ch.categoryName}".lowercase(Locale.ROOT)
        val nameMatch = tokens.all { com.chosenplayer.tv.epg.EpgEngine.matchesToken(hay, it) }
        val epgProg = epgHits[ch.uniqueKey]
        if (!nameMatch && epgProg == null) continue

        val titleMatch = epgProg != null && com.chosenplayer.tv.epg.EpgEngine.matchesProgram(epgProg, tokens) == 2
        val rank = when {
            titleMatch -> 0
            nameMatch -> 1
            else -> 2
        }
        matched.add(rank to ch)
    }
    matched.sortWith(compareBy<Pair<Int, ChannelItem>> { it.first }.thenBy { it.second.name.lowercase(Locale.ROOT) })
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
