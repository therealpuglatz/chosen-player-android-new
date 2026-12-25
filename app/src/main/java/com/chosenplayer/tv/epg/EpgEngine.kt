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
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class EpgEngine(
    private val storage: AppStorage,
    private val sources: List<EpgSourceConfig> = storage.loadBundledEpgSources()
) {
    private val syncMutex = Mutex()
    private val epgCacheDir = File(storage.cacheDir, "epg").apply { mkdirs() }

    private class CachedResolution(val serverOffsetMinutes: Int, val resolution: EpgResolution)

    private val customSources = CopyOnWriteArrayList<EpgSourceConfig>()
    private val overrides = ConcurrentHashMap<String, EpgOverride>().apply {
        putAll(storage.loadEpgOverrides())
    }
    private val providerEpg = ConcurrentHashMap<String, ConcurrentHashMap<String, List<EpgProgram>>>()
    private val loadedSources = ConcurrentHashMap<String, Map<String, XmltvChannelEntry>>()
    private val matchCache = ConcurrentHashMap<String, CachedResolution>()

    // The guide that belongs to one server: typed by the user, or named by the server itself
    private val serverGuideUrls = ConcurrentHashMap<String, List<String>>()
    private val serverGuides = ConcurrentHashMap<String, GuideIndex>()
    private val autoRegionRequested = ConcurrentHashMap<String, Boolean>()
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile var onEpgUpdated: ((String) -> Unit)? = null

    init {
        bgScope.launch { deleteOldFiles() }
    }

    @Volatile private var index: GuideIndex = GuideIndex.EMPTY
    @Volatile private var nextSyncAtMs: Long = 0L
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

    /** The guides on the TV are old, or some of them did not arrive last time. */
    fun isSyncDue(): Boolean = System.currentTimeMillis() >= nextSyncAtMs

    suspend fun syncEnabledSources(force: Boolean = false, onStatus: (String) -> Unit = {}) {
        syncMutex.withLock {
            // Prioritize fast gzipped epgshare01 / iptv-epg feeds (Sports, US, UK, IL) BEFORE slower feeds
            val bundled = sources
                .filter { it.Enabled && it.Url.startsWith("http") }
                .sortedWith(
                    compareBy<EpgSourceConfig> { if (it.Url.contains("epgshare01", true)) 0 else if (it.Url.endsWith(".gz", true)) 1 else 2 }
                        .thenBy { it.Priority }
                )
                .take(10)
            // Loaded for a country of one of the channels: these get old too
            val byRegion = sources.filter { loadedSources.containsKey(it.Url) }
            val enabled = (customSources + bundled + byRegion).distinctBy { it.Url }

            val doneCount = AtomicInteger(0)
            val failed = AtomicInteger(0)
            val total = enabled.size
            val gate = Semaphore(4)

            coroutineScope {
                enabled.map { src ->
                    async(Dispatchers.IO) {
                        gate.withPermit {
                            if (!load(src, force)) failed.incrementAndGet()
                            onStatus("EPG (${doneCount.incrementAndGet()}/$total): $totalIndexedChannels ch")
                        }
                    }
                }.awaitAll()
            }
            for (serverId in serverGuideUrls.keys) {
                if (!loadServerGuide(serverId, force)) failed.incrementAndGet()
            }

            nextSyncAtMs = System.currentTimeMillis() + if (failed.get() == 0) MAX_AGE_MS else RETRY_AFTER_MS
            onStatus(statusText())
        }
    }

    private fun statusText() = "EPG: $totalIndexedChannels ch ($loadedSourceCount src)"

    /** Returns false when there is nothing to show from this source. */
    private fun load(src: EpgSourceConfig, force: Boolean): Boolean {
        if (!force && loadedSources.containsKey(src.Url) && isFresh(cacheFile(src.Url))) return true
        val data = runCatching { downloadAndParse(src, force, useOldFile = !loadedSources.containsKey(src.Url)) }.getOrNull()
        if (data.isNullOrEmpty()) return false
        loadedSources[src.Url] = data
        rebuildIndex()
        return isFresh(cacheFile(src.Url))
    }

    /** The guide of one server. It is used only for the channels of that server, because two servers may use the same ids. */
    suspend fun setServerGuide(serverId: String, urls: List<String>) {
        val clean = urls.map { it.trim() }.filter { it.startsWith("http", ignoreCase = true) }.distinct().take(3)
        if (clean.isEmpty()) {
            removeServerGuide(serverId)
            return
        }
        if (serverGuideUrls.put(serverId, clean) != clean) serverGuides.remove(serverId)
        val ok = withContext(Dispatchers.IO) { loadServerGuide(serverId, force = false) }
        if (!ok) nextSyncAtMs = minOf(nextSyncAtMs, System.currentTimeMillis() + RETRY_AFTER_MS)
        onEpgUpdated?.invoke(statusText())
    }

    fun removeServerGuide(serverId: String) {
        serverGuideUrls.remove(serverId)
        if (serverGuides.remove(serverId) != null) matchCache.clear()
    }

    private fun loadServerGuide(serverId: String, force: Boolean): Boolean {
        val urls = serverGuideUrls[serverId] ?: return true
        if (!force && serverGuides.containsKey(serverId) && urls.all { isFresh(cacheFile(it)) }) return true
        val loaded = urls.mapIndexedNotNull { i, url ->
            runCatching { downloadAndParse(EpgSourceConfig(Name = "Server guide", Url = url, Priority = i), force) }.getOrNull()
        }
        val guide = GuideIndex.build(loaded.flatMap { it.values })
        if (guide.entries.isEmpty()) return false
        // The server was disconnected or edited in the meantime
        if (serverGuideUrls[serverId] !== urls) return true
        serverGuides[serverId] = guide
        matchCache.clear()
        return urls.all { isFresh(cacheFile(it)) }
    }

    private fun cacheFile(url: String) = File(epgCacheDir, "${md5(url)}.xml.bin")

    private fun isFresh(file: File) = file.exists() && System.currentTimeMillis() - file.lastModified() < MAX_AGE_MS

    private fun downloadAndParse(cfg: EpgSourceConfig, force: Boolean, useOldFile: Boolean = true): Map<String, XmltvChannelEntry> {
        val file = cacheFile(cfg.Url)
        if (force || !isFresh(file)) {
            // Without a new file the old one is still better than an empty guide
            runCatching { download(cfg.Url, file) }.onFailure { if (!useOldFile || !file.exists()) throw it }
        }
        return try {
            file.inputStream().use { XmltvParser.parseStream(it, cfg.Name, cfg.CountryCode, cfg.Priority) }
                .also { if (it.isEmpty()) file.delete() }
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }

    private fun download(url: String, target: File) {
        val part = File.createTempFile("guide", ".part", epgCacheDir)
        try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "ChosenPlayer/1.8 (AndroidTV)")
                .build()
            guideClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                val body = resp.body ?: throw IOException("Empty response")
                part.outputStream().use { out ->
                    val input = body.byteStream()
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > MAX_GUIDE_BYTES) throw IOException("The guide is too large")
                        out.write(buffer, 0, n)
                    }
                }
            }
            if (!part.renameTo(target)) throw IOException("Could not save the guide")
        } finally {
            part.delete()
        }
    }

    private fun deleteOldFiles() {
        val limit = System.currentTimeMillis() - 7L * 86_400_000L
        epgCacheDir.listFiles()?.filter { it.lastModified() < limit }?.forEach { it.delete() }
    }

    @Synchronized
    private fun rebuildIndex() {
        index = GuideIndex.build(loadedSources.values.flatMap { it.values })
        totalIndexedChannels = index.entries.size
        loadedSourceCount = loadedSources.size
        matchCache.clear()
    }

    fun resolve(serverOffsetMinutes: Int, channel: ChannelItem): EpgResolution {
        matchCache[channel.uniqueKey]?.let { if (it.serverOffsetMinutes == serverOffsetMinutes) return it.resolution }
        val res = resolveInternal(serverOffsetMinutes, channel)
        matchCache[channel.uniqueKey] = CachedResolution(serverOffsetMinutes, res)

        val cc = channel.countryHint.ifBlank { ChannelNormalizer.detectCountry(channel.name, channel.categoryName, channel.tvgId) }
        if (cc.isNotEmpty()) {
            val needsRegion = res.matchType == "None" ||
                (res.matchType == "Provider" && ChannelNormalizer.isPlaceholderSchedule(res.programs, System.currentTimeMillis()))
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
                val data = runCatching { downloadAndParse(src, false) }.getOrNull()
                if (!data.isNullOrEmpty()) {
                    loadedSources[src.Url] = data
                    anyLoaded = true
                }
            }
            if (anyLoaded) {
                rebuildIndex()
                onEpgUpdated?.invoke(statusText())
            }
        }
    }

    private fun resolveInternal(serverOffsetMinutes: Int, channel: ChannelItem): EpgResolution {
        val override = overrides[channel.uniqueKey]
        val offsetMs = (serverOffsetMinutes + (override?.offsetMinutes ?: 0)) * 60_000L
        // The clock of the guide, before the shift the user chose
        val check = System.currentTimeMillis() - offsetMs

        fun isReal(progs: List<EpgProgram>) = !ChannelNormalizer.isPlaceholderSchedule(progs, check)
        fun result(progs: List<EpgProgram>, label: String, type: String, entry: XmltvChannelEntry? = null) = EpgResolution(
            programs = if (offsetMs == 0L) progs else progs.map { it.shifted(offsetMs) },
            sourceLabel = label,
            matchType = type,
            matchedXmltvId = entry?.channelId.orEmpty(),
            matchedXmltvName = entry?.let { it.displayNames.firstOrNull() ?: it.channelId }.orEmpty()
        )

        val ownGuide = serverGuides[channel.serverId]
        if (override != null && override.xmltvChannelId.isNotEmpty()) {
            val entry = findEntry(override.xmltvChannelId, channel.serverId)
            if (entry != null) return result(entry.programs, "Manual · ${entry.sourceName}", "Manual", entry)
        }

        val own = ownGuide?.find(channel, check)
        if (own != null && isReal(own.entry.programs) && own.entry.programs.any { it.isLiveAt(check) }) {
            return result(own.entry.programs, own.entry.sourceName, own.type, own.entry)
        }

        val provider = providerEpg[channel.serverId]?.get(channel.id).orEmpty()
        val providerIsReal = provider.isNotEmpty() && isReal(provider)
        if (providerIsReal && provider.any { it.isLiveAt(check) }) return result(provider, "Provider", "Provider")

        val shared = index.find(channel, check)
        if (shared != null) return result(shared.entry.programs, shared.entry.sourceName, shared.type, shared.entry)

        return when {
            providerIsReal -> result(provider, "Provider", "Provider")
            own != null -> result(own.entry.programs, own.entry.sourceName, own.type, own.entry)
            provider.isNotEmpty() -> result(provider, "Provider", "Provider")
            else -> EpgResolution.EMPTY
        }
    }

    /** The channel the user chose by hand, from the guide of its server or from any other guide in the list. */
    private fun findEntry(xmltvId: String, serverId: String): XmltvChannelEntry? =
        serverGuides[serverId]?.byId(xmltvId)
            ?: index.byId(xmltvId)
            ?: serverGuides.values.firstNotNullOfOrNull { it.byId(xmltvId) }

    // Ultra-fast O(N) EPG schedule search (< 25ms even on 20,000 channels — zero expensive Levenshtein scan!)
    companion object {
        private const val MAX_AGE_MS = 6L * 3_600_000L
        private const val RETRY_AFTER_MS = 30L * 60_000L
        private const val MAX_GUIDE_BYTES = 200L * 1024 * 1024

        // A guide may take minutes to arrive, but must not hold the others forever
        private val guideClient = SharedHttp.client.newBuilder().callTimeout(5, TimeUnit.MINUTES).build()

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
        val checkNow = System.currentTimeMillis()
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

    /** Programs that match a search. The times are the ones to show, as in [resolve]. */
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
        val matchingXmltvByToken = HashMap<String, MutableList<Pair<GuideIndex.IndexedEntry, EpgProgram>>>(256)

        for (guide in listOfNotNull(serverGuides[serverId], index)) {
            for (entry in guide.entries) {
                val hit = pickBestMatchingProgram(entry.programs) ?: continue
                val lowId = entry.channelId.lowercase(Locale.ROOT)
                matchingXmltvById.putIfAbsent(lowId, hit)
                val cleanId = lowId.substringBefore('.')
                if (cleanId.isNotEmpty()) matchingXmltvById.putIfAbsent(cleanId, hit)

                val names = GuideIndex.namesOf(entry)
                val country = GuideIndex.countryOf(entry)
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
                    val idxEntry = GuideIndex.IndexedEntry(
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
            val cached = matchCache[ch.uniqueKey]?.resolution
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
        return hits.mapValues { (key, prog) -> prog.shifted(shiftMs + (overrides[key]?.offsetMinutes ?: 0) * 60_000L) }
    }


    fun searchIndexedChannels(query: String, limit: Int = 40): List<Pair<String, String>> {
        val q = query.trim().lowercase(Locale.ROOT)
        val out = ArrayList<Pair<String, String>>()
        val seen = HashSet<String>()
        for (guide in listOf(index) + serverGuides.values) {
            for (entry in guide.entries) {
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

    fun renameOverrides(newKeys: Map<String, String>) {
        val moved = overrides.mapKeys { (key, _) -> newKeys[key] ?: key }
        if (moved.keys == overrides.keys.toSet()) return
        replaceManualOverrides(moved)
        storage.saveEpgOverrides(moved)
    }

    fun replaceManualOverrides(all: Map<String, EpgOverride>) {
        overrides.clear()
        overrides.putAll(all)
        matchCache.clear()
    }

    fun setCustomXmltvUrls(urls: List<String>) {
        val next = urls.map { it.trim() }.filter { it.startsWith("http", ignoreCase = true) }.distinct()
            .map { EpgSourceConfig(Name = "Custom XMLTV", Url = it, CountryCode = "ALL", Priority = 1, Enabled = true) }
        val removed = customSources.filter { old -> next.none { it.Url == old.Url } }
        customSources.clear()
        customSources.addAll(next)
        if (removed.count { loadedSources.remove(it.Url) != null } > 0) rebuildIndex()
    }

    private fun md5(s: String): String {
        val bytes = MessageDigest.getInstance("MD5").digest(s.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
