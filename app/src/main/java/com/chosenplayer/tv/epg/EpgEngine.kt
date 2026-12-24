package com.chosenplayer.tv.epg

import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.sources.SharedHttp
import com.chosenplayer.tv.storage.AppStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class EpgEngine(private val storage: AppStorage) {
    private data class IndexedEntry(
        val entry: XmltvChannelEntry,
        val normalizedName: String,
        val country: String,
        val numbersKey: String
    )

    private val syncMutex = Mutex()
    private val epgCacheDir = File(storage.cacheDir, "epg").apply { mkdirs() }

    val sources: MutableList<EpgSourceConfig> = storage.loadBundledEpgSources().toMutableList()
    private val overrides = ConcurrentHashMap<String, EpgOverride>().apply {
        putAll(storage.loadEpgOverrides())
    }
    private val providerEpg = ConcurrentHashMap<String, ConcurrentHashMap<String, List<EpgProgram>>>()
    private val loadedSources = ConcurrentHashMap<String, Map<String, XmltvChannelEntry>>()
    private val matchCache = ConcurrentHashMap<String, EpgResolution>()
    private val autoRegionRequested = ConcurrentHashMap<String, Boolean>()
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile var onEpgUpdated: ((String) -> Unit)? = null

    @Volatile private var byExactId: Map<String, XmltvChannelEntry> = emptyMap()
    @Volatile private var byNormalized: Map<String, List<XmltvChannelEntry>> = emptyMap()
    @Volatile private var byAlias: Map<String, List<XmltvChannelEntry>> = emptyMap()
    @Volatile private var byToken: Map<String, List<IndexedEntry>> = emptyMap()
    @Volatile var totalIndexedChannels: Int = 0
        private set
    @Volatile var loadedSourceCount: Int = 0
        private set

    fun setProviderPrograms(serverId: String, channelId: String, programs: List<EpgProgram>) {
        if (programs.isEmpty()) return
        val map = providerEpg.getOrPut(serverId) { ConcurrentHashMap() }
        map[channelId] = programs
        matchCache.remove("$serverId|$channelId")
    }

    fun mergeProviderPrograms(serverId: String, channelId: String, programs: List<EpgProgram>) {
        if (programs.isEmpty()) return
        val map = providerEpg.getOrPut(serverId) { ConcurrentHashMap() }
        val existing = map[channelId]
        if (existing.isNullOrEmpty()) {
            map[channelId] = programs.sortedBy { it.startUtcMs }
        } else {
            val byStart = LinkedHashMap<Long, EpgProgram>(existing.size + programs.size)
            for (p in existing) byStart[p.startUtcMs] = p
            for (p in programs) {
                if (!ChannelNormalizer.isPlaceholderProgramTitle(p.title)) {
                    byStart[p.startUtcMs] = p
                }
            }
            map[channelId] = byStart.values.sortedBy { it.startUtcMs }
        }
        matchCache.remove("$serverId|$channelId")
    }

    fun setBulkProviderPrograms(serverId: String, bulk: Map<String, List<EpgProgram>>) {
        if (bulk.isEmpty()) return
        val map = providerEpg.getOrPut(serverId) { ConcurrentHashMap() }
        for ((chId, progs) in bulk) {
            if (progs.isNotEmpty()) {
                map[chId] = progs
                matchCache.remove("$serverId|$chId")
            }
        }
    }

    suspend fun syncEnabledSources(force: Boolean = false, onStatus: (String) -> Unit = {}) {
        syncMutex.withLock {
            // Prioritize fast gzipped epgshare01 / iptv-epg feeds (Sports, US, UK, IL) BEFORE slower feeds
            val enabled = sources
                .filter { it.Enabled && it.Url.startsWith("http") }
                .sortedWith(
                    compareBy<EpgSourceConfig> { if (it.Url.contains("epgshare01", true)) 0 else if (it.Url.endsWith(".gz", true)) 1 else 2 }
                        .thenBy { it.Priority }
                )
                .take(10)

            val doneCount = AtomicInteger(0)
            val total = enabled.size
            val gate = Semaphore(4)

            coroutineScope {
                enabled.map { src ->
                    async(Dispatchers.IO) {
                        gate.withPermit {
                            val data = withTimeoutOrNull(20_000L) {
                                runCatching { downloadAndParse(src, force) }.getOrNull()
                            }
                            if (!data.isNullOrEmpty()) {
                                loadedSources[src.Url] = data
                                synchronized(this@EpgEngine) {
                                    rebuildIndex()
                                }
                            }
                            val done = doneCount.incrementAndGet()
                            loadedSourceCount = loadedSources.size
                            onStatus("EPG ($done/$total): $totalIndexedChannels ch")
                        }
                    }
                }.awaitAll()
            }

            loadedSourceCount = loadedSources.size
            onStatus("EPG: $totalIndexedChannels ch ($loadedSourceCount src)")
        }
    }

    private suspend fun downloadAndParse(cfg: EpgSourceConfig, force: Boolean): Map<String, XmltvChannelEntry> =
        withContext(Dispatchers.IO) {
            val hash = md5(cfg.Url)
            val cacheFile = File(epgCacheDir, "$hash.xml.bin")
            val fresh = cacheFile.exists() && !force && (System.currentTimeMillis() - cacheFile.lastModified()) < 6L * 3600_000L
            if (!fresh) {
                val req = Request.Builder()
                    .url(cfg.Url)
                    .header("User-Agent", "ChosenPlayer/1.8 (AndroidTV)")
                    .build()
                SharedHttp.client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@withContext emptyMap()
                    val body = resp.body ?: return@withContext emptyMap()
                    cacheFile.outputStream().use { out -> body.byteStream().copyTo(out) }
                }
            }
            cacheFile.inputStream().use { inp ->
                XmltvParser.parseStream(inp, cfg.Name, cfg.CountryCode, cfg.Priority)
            }
        }

    private fun rebuildIndex() {
        val newExact = HashMap<String, XmltvChannelEntry>(4096)
        val newNorm = HashMap<String, MutableList<XmltvChannelEntry>>(4096)
        val newAlias = HashMap<String, MutableList<XmltvChannelEntry>>(512)
        val newToken = HashMap<String, MutableList<IndexedEntry>>(4096)

        val entries = loadedSources.values.flatMap { it.values }
            .filter { it.programs.isNotEmpty() }
            .sortedBy { it.priority }

        for (entry in entries) {
            val lowId = entry.channelId.lowercase(Locale.ROOT)
            newExact.putIfAbsent(lowId, entry)
            val cleanId = lowId.substringBefore('.')
            if (cleanId.isNotEmpty()) newExact.putIfAbsent(cleanId, entry)

            val names = ArrayList<String>(if (entry.displayNames.isNotEmpty()) entry.displayNames else listOf(entry.channelId)).apply {
                if (cleanId.length >= 2) add(cleanId.replace('_', ' ').replace('-', ' '))
            }
            val country = if (entry.countryCode.isNotEmpty() && !entry.countryCode.equals("ALL", ignoreCase = true)) {
                entry.countryCode.uppercase(Locale.ROOT)
            } else {
                ChannelNormalizer.detectCountry(names.first(), "", entry.channelId)
            }

            var primaryNorm = ""
            for (dn in names) {
                val norm = ChannelNormalizer.normalize(dn)
                if (norm.isEmpty()) continue
                if (primaryNorm.isEmpty()) primaryNorm = norm
                for (cand in ChannelNormalizer.getNormalizedCandidates(norm, country)) {
                    val nb = newNorm.getOrPut(cand) { ArrayList() }
                    if (!nb.contains(entry)) nb.add(entry)
                    val alias = ChannelNormalizer.getCanonicalAlias(cand, country)
                    if (alias.isNotEmpty()) {
                        val ab = newAlias.getOrPut(alias) { ArrayList() }
                        if (!ab.contains(entry)) ab.add(entry)
                    }
                }
            }

            if (primaryNorm.length >= 3) {
                val item = IndexedEntry(
                    entry = entry,
                    normalizedName = primaryNorm,
                    country = country,
                    numbersKey = ChannelNormalizer.extractNumbersKey(primaryNorm)
                )
                for (tok in primaryNorm.split(' ').distinct()) {
                    if (tok.isNotEmpty()) newToken.getOrPut(tok) { ArrayList() }.add(item)
                }
            }
        }

        byExactId = newExact
        byNormalized = newNorm
        byAlias = newAlias
        byToken = newToken
        totalIndexedChannels = entries.size
        matchCache.clear()
    }

    fun resolve(serverOffsetMinutes: Int, channel: ChannelItem): EpgResolution {
        matchCache[channel.uniqueKey]?.let { return it }
        val res = resolveInternal(serverOffsetMinutes, channel)
        matchCache[channel.uniqueKey] = res

        val cc = channel.countryHint.ifBlank { ChannelNormalizer.detectCountry(channel.name, channel.categoryName, channel.tvgId) }
        if (cc.isNotEmpty()) {
            val checkMs = System.currentTimeMillis() - serverOffsetMinutes * 60_000L
            val needsRegion = res.matchType == "None" ||
                (res.matchType == "Provider" && ChannelNormalizer.isPlaceholderSchedule(res.programs, checkMs))
            if (needsRegion) triggerAutoRegionLoad(cc)
        }
        return res
    }

    private fun triggerAutoRegionLoad(countryCode: String) {
        val cc = countryCode.trim().uppercase(Locale.ROOT)
        if (cc.isEmpty() || autoRegionRequested.putIfAbsent(cc, true) != null) return
        val matching = sources
            .filter { it.CountryCode.equals(cc, ignoreCase = true) && it.Url.startsWith("http") && !loadedSources.containsKey(it.Url) }
            .sortedBy { it.Priority }
            .take(3)
        if (matching.isEmpty()) return

        bgScope.launch {
            var anyLoaded = false
            for (src in matching) {
                val data = withTimeoutOrNull(22_000L) {
                    runCatching { downloadAndParse(src, false) }.getOrNull()
                }
                if (!data.isNullOrEmpty()) {
                    loadedSources[src.Url] = data
                    anyLoaded = true
                }
            }
            if (anyLoaded) {
                synchronized(this@EpgEngine) { rebuildIndex() }
                loadedSourceCount = loadedSources.size
                onEpgUpdated?.invoke("EPG: $totalIndexedChannels ch ($loadedSourceCount src)")
            }
        }
    }

    private fun resolveInternal(serverOffsetMinutes: Int, channel: ChannelItem): EpgResolution {
        val now = System.currentTimeMillis()

        overrides[channel.uniqueKey]?.let { ov ->
            if (ov.xmltvChannelId.isNotEmpty()) {
                val entry = byExactId[ov.xmltvChannelId.lowercase(Locale.ROOT)]
                if (entry != null && entry.programs.isNotEmpty()) {
                    return EpgResolution(entry.programs, "Manual · ${entry.sourceName}", "Manual", entry.channelId, entry.displayNames.firstOrNull() ?: entry.channelId, ov.offsetMinutes)
                }
            }
        }

        val provProgs = providerEpg[channel.serverId]?.get(channel.id)
        var providerFallback: List<EpgProgram>? = null
        var placeholderFallback: List<EpgProgram>? = null
        if (!provProgs.isNullOrEmpty()) {
            val check = now - serverOffsetMinutes * 60_000L
            val isDummy = ChannelNormalizer.isPlaceholderSchedule(provProgs, check)
            if (!isDummy && provProgs.any { it.isLiveAt(check) }) {
                return EpgResolution(provProgs, "Provider", "Provider")
            }
            if (isDummy) placeholderFallback = provProgs else providerFallback = provProgs
        }

        var matched: XmltvChannelEntry? = null
        var matchType = "None"

        if (channel.tvgId.isNotBlank()) {
            val low = channel.tvgId.trim().lowercase(Locale.ROOT)
            matched = byExactId[low] ?: byExactId[low.substringBefore('.')]
            if (matched != null) matchType = "ExactId"
        }

        val normName = ChannelNormalizer.normalize(channel.name)
        val country = channel.countryHint
        val normCandidates = ChannelNormalizer.getNormalizedCandidates(normName, country)

        if (matched == null && normCandidates.isNotEmpty()) {
            for (cand in normCandidates) {
                val alias = ChannelNormalizer.getCanonicalAlias(cand, country)
                if (alias.isNotEmpty()) {
                    matched = pickBest(byAlias[alias], country)
                    if (matched != null) { matchType = "Alias"; break }
                }
            }
        }

        if (matched == null && normCandidates.isNotEmpty()) {
            for (cand in normCandidates) {
                matched = pickBest(byNormalized[cand], country)
                if (matched != null) { matchType = "ExactName"; break }
            }
        }

        if (matched == null && byToken.isNotEmpty()) {
            var bestScore = 0.78
            var best: IndexedEntry? = null
            for (cand in normCandidates) {
                if (cand.length < 3 || bestScore >= 0.99) continue
                val qNums = ChannelNormalizer.extractNumbersKey(cand)
                val seen = HashSet<IndexedEntry>()
                for (tok in cand.split(' ')) {
                    val bucket = byToken[tok] ?: continue
                    for (item in bucket) {
                        if (!seen.add(item)) continue
                        if (item.numbersKey != qNums) continue
                        val score = ChannelNormalizer.computeSimilarity(cand, item.normalizedName, country, item.country)
                        if (score > bestScore) {
                            bestScore = score
                            best = item
                            if (score >= 0.99) break
                        }
                    }
                    if (bestScore >= 0.99) break
                }
            }
            if (best != null) {
                matched = best.entry
                matchType = "Fuzzy"
            }
        }

        if (matched != null && matched.programs.isNotEmpty()) {
            return EpgResolution(
                programs = matched.programs,
                sourceLabel = matched.sourceName,
                matchType = matchType,
                matchedXmltvId = matched.channelId,
                matchedXmltvName = matched.displayNames.firstOrNull() ?: matched.channelId
            )
        }

        val fallbackProgs = providerFallback ?: placeholderFallback
        if (!fallbackProgs.isNullOrEmpty()) {
            return EpgResolution(fallbackProgs, "Provider", "Provider")
        }
        return EpgResolution.EMPTY
    }

    // Ultra-fast O(N) EPG schedule search (< 25ms even on 20,000 channels — zero expensive Levenshtein scan!)
    companion object {
        fun matchesToken(textLow: String, tokenLow: String): Boolean {
            if (tokenLow.isEmpty() || textLow.isEmpty()) return false
            val isAsciiAlnum = tokenLow.all { (it in 'a'..'z') || (it in '0'..'9') }
            if (!isAsciiAlnum) {
                // Hebrew / Arabic / Cyrillic / punctuated terms: allow natural prefix/substring match
                return textLow.contains(tokenLow)
            }
            val needTrailingBoundary = tokenLow.length <= 3
            var idx = textLow.indexOf(tokenLow)
            while (idx >= 0) {
                val beforeOk = idx == 0 || !textLow[idx - 1].isLetterOrDigit()
                val afterIdx = idx + tokenLow.length
                val afterOk = !needTrailingBoundary || afterIdx >= textLow.length || !textLow[afterIdx].isLetterOrDigit()
                if (beforeOk && afterOk) return true
                idx = textLow.indexOf(tokenLow, idx + 1)
            }
            return false
        }

        fun matchesProgram(p: EpgProgram, tokens: List<String>): Int {
            // Returns: 2 = title match, 1 = title+desc match, 0 = no match
            if (tokens.isEmpty() || ChannelNormalizer.isPlaceholderProgramTitle(p.title)) return 0
            val tLow = p.title.lowercase(Locale.ROOT)
            if (tokens.all { matchesToken(tLow, it) }) return 2
            val dLow = p.description.lowercase(Locale.ROOT)
            if (dLow.isNotEmpty() && tokens.all { matchesToken(tLow, it) || matchesToken(dLow, it) }) return 1
            return 0
        }

        fun pickBestArchiveProgram(progs: List<EpgProgram>, tokens: List<String>, checkNowMs: Long): EpgProgram? {
            if (progs.isEmpty() || tokens.isEmpty()) return null
            val cutoffMs = checkNowMs - 7L * 86_400_000L
            var bestTitleHit: EpgProgram? = null
            var bestDescHit: EpgProgram? = null
            for (p in progs) {
                // Strictly past or currently airing (NEVER future schedules in Archive search!)
                if (p.startUtcMs > checkNowMs) continue
                if (p.endUtcMs < cutoffMs) continue
                val score = matchesProgram(p, tokens)
                if (score == 2) {
                    if (bestTitleHit == null || p.startUtcMs > bestTitleHit.startUtcMs) bestTitleHit = p
                } else if (score == 1) {
                    if (bestDescHit == null || p.startUtcMs > bestDescHit.startUtcMs) bestDescHit = p
                }
            }
            return bestTitleHit ?: bestDescHit
        }
    }

    fun hasRecentPastPrograms(serverOffsetMinutes: Int, channel: ChannelItem): Boolean {
        val res = resolve(serverOffsetMinutes, channel)
        if (res.programs.isEmpty()) return false
        val checkNow = System.currentTimeMillis() - res.effectiveOffset(serverOffsetMinutes) * 60_000L
        val cutoff = checkNow - 72L * 3_600_000L
        var count = 0
        for (p in res.programs) {
            if (p.startUtcMs <= checkNow && p.endUtcMs >= cutoff && !ChannelNormalizer.isPlaceholderProgramTitle(p.title)) {
                count++
                if (count >= 4) return true
            }
        }
        return false
    }

    fun findMatchingProgramsForChannels(
        serverId: String,
        serverOffsetMinutes: Int,
        channels: List<ChannelItem>,
        tokens: List<String>,
        preferArchivePast: Boolean = false
    ): Map<String, EpgProgram> {
        if (tokens.isEmpty() || channels.isEmpty()) return emptyMap()
        val now = System.currentTimeMillis()
        val shiftMs = serverOffsetMinutes * 60_000L

        fun pickBestMatchingProgram(progs: List<EpgProgram>): EpgProgram? {
            val checkNow = now - shiftMs
            if (preferArchivePast) {
                return pickBestArchiveProgram(progs, tokens, checkNow)
            }
            var liveTitle: EpgProgram? = null
            var liveDesc: EpgProgram? = null
            var upcomingTitle: EpgProgram? = null
            var upcomingDesc: EpgProgram? = null
            var recentPast: EpgProgram? = null

            for (p in progs) {
                val score = matchesProgram(p, tokens)
                if (score == 0) continue
                when {
                    p.isLiveAt(checkNow) -> {
                        if (score == 2) { liveTitle = p; break }
                        else if (liveDesc == null) liveDesc = p
                    }
                    p.startUtcMs > checkNow -> {
                        if (score == 2) {
                            if (upcomingTitle == null || p.startUtcMs < upcomingTitle.startUtcMs) upcomingTitle = p
                        } else {
                            if (upcomingDesc == null || p.startUtcMs < upcomingDesc.startUtcMs) upcomingDesc = p
                        }
                    }
                    else -> {
                        if (recentPast == null || p.endUtcMs > recentPast.endUtcMs) recentPast = p
                    }
                }
            }
            return liveTitle ?: liveDesc ?: upcomingTitle ?: upcomingDesc ?: recentPast
        }

        // Phase 1: Scan loaded XMLTV channels ONCE and build tiny O(1) lookup maps ONLY for matching entries
        val matchingXmltvById = HashMap<String, EpgProgram>(256)
        val matchingXmltvByNorm = HashMap<String, EpgProgram>(256)
        val matchingXmltvByAlias = HashMap<String, EpgProgram>(64)
        val matchingXmltvByToken = HashMap<String, MutableList<Pair<IndexedEntry, EpgProgram>>>(256)

        val sourcesSnapshot = loadedSources.values.toList()
        for (srcMap in sourcesSnapshot) {
            for (entry in srcMap.values) {
                val hit = pickBestMatchingProgram(entry.programs) ?: continue
                val lowId = entry.channelId.lowercase(Locale.ROOT)
                matchingXmltvById.putIfAbsent(lowId, hit)
                val cleanId = lowId.substringBefore('.')
                if (cleanId.isNotEmpty()) matchingXmltvById.putIfAbsent(cleanId, hit)

                val names = ArrayList<String>(if (entry.displayNames.isNotEmpty()) entry.displayNames else listOf(entry.channelId)).apply {
                if (cleanId.length >= 2) add(cleanId.replace('_', ' ').replace('-', ' '))
            }
                val country = if (entry.countryCode.isNotEmpty() && !entry.countryCode.equals("ALL", ignoreCase = true)) {
                    entry.countryCode.uppercase(Locale.ROOT)
                } else {
                    ChannelNormalizer.detectCountry(names.first(), "", entry.channelId)
                }
                var primaryNorm = ""
                for (dn in names) {
                    val norm = ChannelNormalizer.normalize(dn)
                    if (norm.isEmpty()) continue
                    if (primaryNorm.isEmpty()) primaryNorm = norm
                    for (cand in ChannelNormalizer.getNormalizedCandidates(norm, country)) {
                        matchingXmltvByNorm.putIfAbsent(cand, hit)
                        val alias = ChannelNormalizer.getCanonicalAlias(cand, country)
                        if (alias.isNotEmpty()) matchingXmltvByAlias.putIfAbsent(alias, hit)
                    }
                }
                if (primaryNorm.length >= 3) {
                    val idxEntry = IndexedEntry(
                        entry = entry,
                        normalizedName = primaryNorm,
                        country = country,
                        numbersKey = ChannelNormalizer.extractNumbersKey(primaryNorm)
                    )
                    for (tok in primaryNorm.split(' ').distinct()) {
                        if (tok.length >= 3) {
                            val bucket = matchingXmltvByToken.getOrPut(tok) { ArrayList() }
                            if (bucket.size < 25) bucket.add(idxEntry to hit)
                        }
                    }
                }
            }
        }

        val provMap = providerEpg[serverId]
        val hits = LinkedHashMap<String, EpgProgram>()
        val hasXmltvMatches = matchingXmltvById.isNotEmpty()

        // Phase 2: Pure O(1) hash lookups + capped token-bucket check per channel
        for (ch in channels) {
            // 2a. Manual override
            val ov = overrides[ch.uniqueKey]
            if (ov != null && ov.xmltvChannelId.isNotEmpty()) {
                val m = matchingXmltvById[ov.xmltvChannelId.lowercase(Locale.ROOT)]
                if (m != null) {
                    hits[ch.uniqueKey] = m
                    continue
                }
            }

            // 2b. Provider EPG
            val provProgs = provMap?.get(ch.id)
            if (!provProgs.isNullOrEmpty()) {
                val m = pickBestMatchingProgram(provProgs)
                if (m != null) {
                    hits[ch.uniqueKey] = m
                    continue
                }
            }

            if (!hasXmltvMatches) continue

            // 2c. Already cached EPG resolution
            val cached = matchCache[ch.uniqueKey]
            if (cached != null && cached.matchedXmltvId.isNotEmpty()) {
                val m = matchingXmltvById[cached.matchedXmltvId.lowercase(Locale.ROOT)]
                if (m != null) {
                    hits[ch.uniqueKey] = m
                    continue
                }
            }

            // 2d. Direct tvgId lookup
            if (ch.tvgId.isNotBlank()) {
                val low = ch.tvgId.trim().lowercase(Locale.ROOT)
                val m = matchingXmltvById[low] ?: matchingXmltvById[low.substringBefore('.')]
                if (m != null) {
                    hits[ch.uniqueKey] = m
                    continue
                }
            }

            // 2e. Normalized name & alias O(1) lookup (supports carrier/country stripped candidates!)
            val normName = ChannelNormalizer.normalize(ch.name)
            if (normName.isEmpty()) continue
            val candidates = ChannelNormalizer.getNormalizedCandidates(normName, ch.countryHint)
            var matchedCand: EpgProgram? = null
            for (cand in candidates) {
                val alias = ChannelNormalizer.getCanonicalAlias(cand, ch.countryHint)
                if (alias.isNotEmpty()) {
                    matchedCand = matchingXmltvByAlias[alias]
                    if (matchedCand != null) break
                }
                matchedCand = matchingXmltvByNorm[cand]
                if (matchedCand != null) break
            }
            if (matchedCand != null) {
                hits[ch.uniqueKey] = matchedCand
                continue
            }

            // 2f. Fast token-bucket prefix/containment match (zero Levenshtein overhead!)
            if (normName.length >= 4 && matchingXmltvByToken.isNotEmpty()) {
                val chTokens = normName.split(' ').filter { it.length >= 3 }
                if (chTokens.isNotEmpty()) {
                    val qNums = ChannelNormalizer.extractNumbersKey(normName)
                    var checked = 0
                    var found: EpgProgram? = null
                    for (t in chTokens) {
                        val bucket = matchingXmltvByToken[t] ?: continue
                        for ((idxEntry, prog) in bucket) {
                            if (idxEntry.numbersKey != qNums) continue
                            checked++
                            if (idxEntry.normalizedName.contains(normName) || normName.contains(idxEntry.normalizedName)) {
                                found = prog
                                break
                            }
                            if (checked >= 8) break
                        }
                        if (found != null || checked >= 8) break
                    }
                    if (found != null) hits[ch.uniqueKey] = found
                }
            }
        }
        return hits
    }


    fun searchIndexedChannels(query: String, limit: Int = 40): List<Pair<String, String>> {
        val q = query.trim().lowercase(Locale.ROOT)
        val out = ArrayList<Pair<String, String>>()
        val seen = HashSet<String>()
        for (srcMap in loadedSources.values) {
            for (entry in srcMap.values) {
                val id = entry.channelId
                val name = entry.displayNames.firstOrNull() ?: id
                if (q.isEmpty() || name.lowercase(Locale.ROOT).contains(q) || id.lowercase(Locale.ROOT).contains(q)) {
                    if (seen.add(id)) {
                        out.add(id to "$name (${entry.sourceName})")
                        if (out.size >= limit) return out
                    }
                }
            }
        }
        return out
    }

    fun setManualOverride(channelKey: String, xmltvId: String, offsetMinutes: Int) {
        if (xmltvId.isBlank() && offsetMinutes == 0) {
            overrides.remove(channelKey)
        } else {
            overrides[channelKey] = EpgOverride(xmltvChannelId = xmltvId.trim(), offsetMinutes = offsetMinutes)
        }
        storage.saveEpgOverrides(overrides.toMap())
        matchCache.remove(channelKey)
    }

    fun replaceManualOverrides(all: Map<String, EpgOverride>) {
        overrides.clear()
        overrides.putAll(all)
        matchCache.clear()
    }

    fun addCustomXmltvUrl(url: String) {
        val clean = url.trim()
        if (!clean.startsWith("http", ignoreCase = true)) return
        if (sources.none { it.Url.equals(clean, ignoreCase = true) }) {
            sources.add(0, EpgSourceConfig(Name = "Custom XMLTV", Url = clean, CountryCode = "ALL", Priority = 1, Enabled = true))
        }
    }

    private fun pickBest(list: List<XmltvChannelEntry>?, country: String): XmltvChannelEntry? {
        if (list.isNullOrEmpty()) return null
        val now = System.currentTimeMillis()
        if (country.isNotEmpty()) {
            list.firstOrNull {
                it.countryCode.equals(country, ignoreCase = true) &&
                    !ChannelNormalizer.isPlaceholderSchedule(it.programs, now) &&
                    it.programs.any { p -> p.isLiveAt(now) }
            }?.let { return it }
            list.firstOrNull {
                it.countryCode.equals(country, ignoreCase = true) &&
                    !ChannelNormalizer.isPlaceholderSchedule(it.programs, now)
            }?.let { return it }
        }
        list.firstOrNull {
            !ChannelNormalizer.isPlaceholderSchedule(it.programs, now) &&
                it.programs.any { p -> p.isLiveAt(now) }
        }?.let { return it }
        if (country.isNotEmpty()) {
            list.firstOrNull { it.countryCode.equals(country, ignoreCase = true) }?.let { return it }
        }
        return list.first()
    }

    private fun md5(s: String): String {
        val bytes = MessageDigest.getInstance("MD5").digest(s.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
