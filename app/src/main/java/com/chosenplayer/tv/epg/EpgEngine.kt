package com.chosenplayer.tv.epg

import android.os.Process
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.sources.SharedHttp
import com.chosenplayer.tv.storage.AppStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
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
import java.util.concurrent.Executors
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
    // Replaced and not emptied: an answer that is still being looked for in the old guide goes to the old map
    @Volatile private var matchCache = ConcurrentHashMap<String, CachedResolution>()
    private val nameKeys = ConcurrentHashMap<String, NameKeys>()
    private val links = ConcurrentHashMap<String, Links>()
    private val linksMutex = Mutex()

    // The guide that belongs to one server: typed by the user, or named by the server itself
    private val serverGuideUrls = ConcurrentHashMap<String, List<String>>()
    private val serverGuides = ConcurrentHashMap<String, GuideIndex>()
    private val archiveIds = ConcurrentHashMap<String, Set<String>>()
    private val autoRegionRequested = ConcurrentHashMap<String, Boolean>()
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile var onEpgUpdated: (() -> Unit)? = null

    init {
        bgScope.launch { deleteOldFiles() }
    }

    @Volatile private var index: GuideIndex = GuideIndex.EMPTY
    @Volatile private var indexedAtNs: Long = 0L
    @Volatile private var hasNew = false // loaded, and not in the index yet
    @Volatile private var nextSyncAtMs: Long = 0L

    /** The countries of the channels. The guide of another country is not loaded: some of them are very big. Empty when they are not known. */
    @Volatile var countries: Set<String> = emptySet()

    /** Of the general guides and of the guides of the servers together. */
    val totalIndexedChannels: Int get() = index.entries.size + serverGuides.values.sumOf { it.entries.size }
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

    suspend fun syncEnabledSources(force: Boolean = false, onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }) {
        syncMutex.withLock {
            // Prioritize fast gzipped epgshare01 / iptv-epg feeds (Sports, US, UK, IL) BEFORE slower feeds
            val bundled = sources
                .filter { it.Enabled && it.Url.startsWith("http") && isWanted(it) }
                .sortedWith(
                    compareBy<EpgSourceConfig> { if (it.Url.contains("epgshare01", true)) 0 else if (it.Url.endsWith(".gz", true)) 1 else 2 }
                        .thenBy { it.Priority }
                )
                .take(10)
            // Loaded for a country of one of the channels: these get old too
            val byRegion = sources.filter { loadedSources.containsKey(it.Url) }
            val enabled = (customSources + bundled + byRegion).distinctBy { it.Url }

            val done = AtomicInteger(0)
            val failed = AtomicInteger(0)
            val gate = Semaphore(DOWNLOADS)

            coroutineScope {
                enabled.map { src ->
                    async {
                        gate.withPermit { if (!load(src, force)) failed.incrementAndGet() }
                        // Putting everything in order again takes long, and every row on the screen asks again: not after each guide
                        if (index.entries.isEmpty() || System.nanoTime() - indexedAtNs > SHOW_EVERY_NS) showLoaded()
                        onProgress(done.incrementAndGet(), enabled.size)
                    }
                }.awaitAll()
            }
            showLoaded()
            for (serverId in serverGuideUrls.keys) {
                if (!loadServerGuide(serverId, force)) failed.incrementAndGet()
            }

            nextSyncAtMs = System.currentTimeMillis() + if (failed.get() == 0) MAX_AGE_MS else RETRY_AFTER_MS
            onEpgUpdated?.invoke()
        }
    }

    private fun isWanted(src: EpgSourceConfig) =
        countries.isEmpty() || src.CountryCode.isBlank() || src.CountryCode.equals("ALL", true) || src.CountryCode.uppercase(Locale.ROOT) in countries

    private suspend fun showLoaded() {
        if (!hasNew) return
        withContext(quietly) { rebuildIndex() }
        onEpgUpdated?.invoke()
    }

    /** Returns false when there is nothing to show from this source. */
    private suspend fun load(src: EpgSourceConfig, force: Boolean): Boolean {
        if (!force && loadedSources.containsKey(src.Url) && isFresh(cacheFile(src.Url))) return true
        val data = quiet {
            if (!loadedSources.containsKey(src.Url) && GuideMemory.isAbove(GuideMemory.ENOUGH)) return@quiet null
            downloadAndParse(src, force, useOldFile = !loadedSources.containsKey(src.Url))
        }
        if (data.isNullOrEmpty()) return false
        loadedSources[src.Url] = data
        hasNew = true
        return isFresh(cacheFile(src.Url))
    }

    private suspend fun <T> quiet(work: suspend () -> T): T? = try {
        withContext(quietly) { work() }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) { // also when the memory is full
        null
    }

    /** The guide of one server. It is used only for the channels of that server, because two servers may use the same ids. */
    suspend fun setServerGuide(serverId: String, urls: List<String>, channels: List<ChannelItem> = emptyList()) {
        archiveIds[serverId] = channels.filter { it.hasArchive && it.tvgId.isNotBlank() }.mapTo(HashSet()) { it.tvgId.trim().lowercase(Locale.ROOT) }
        val clean = urls.map { it.trim() }.filter { it.startsWith("http", ignoreCase = true) }.distinct().take(3)
        if (clean.isEmpty()) {
            removeServerGuide(serverId)
            return
        }
        if (serverGuideUrls.put(serverId, clean) != clean) serverGuides.remove(serverId)
        val ok = loadServerGuide(serverId, force = false)
        if (!ok) nextSyncAtMs = minOf(nextSyncAtMs, System.currentTimeMillis() + RETRY_AFTER_MS)
        onEpgUpdated?.invoke()
    }

    fun removeServerGuide(serverId: String) {
        serverGuideUrls.remove(serverId)
        links.remove(serverId)
        if (serverGuides.remove(serverId) != null) {
            matchCache = ConcurrentHashMap()
            onEpgUpdated?.invoke()
        }
    }

    private suspend fun loadServerGuide(serverId: String, force: Boolean): Boolean {
        val urls = serverGuideUrls[serverId] ?: return true
        if (!force && serverGuides.containsKey(serverId) && urls.all { isFresh(cacheFile(it)) }) return true
        val loaded = urls.mapIndexedNotNull { i, url ->
            quiet { downloadAndParse(EpgSourceConfig(Name = "Server guide", Url = url, Priority = i), force, archiveIds = archiveIds[serverId].orEmpty()) }
        }
        val guide = withContext(quietly) { GuideIndex.build(loaded.flatMap { it.values }) }
        if (guide.entries.isEmpty()) return false
        // The server was disconnected or edited in the meantime
        if (serverGuideUrls[serverId] !== urls) return true
        serverGuides[serverId] = guide
        links.remove(serverId)
        matchCache = ConcurrentHashMap()
        return urls.all { isFresh(cacheFile(it)) }
    }

    private fun cacheFile(url: String) = File(epgCacheDir, "${md5(url)}.xml.bin")

    private fun isFresh(file: File) = file.exists() && System.currentTimeMillis() - file.lastModified() < MAX_AGE_MS

    /** Runs in the quiet thread, and leaves it free for another guide while this one is on its way. */
    private suspend fun downloadAndParse(
        cfg: EpgSourceConfig,
        force: Boolean,
        useOldFile: Boolean = true,
        archiveIds: Set<String> = emptySet()
    ): Map<String, XmltvChannelEntry> {
        val file = cacheFile(cfg.Url)
        if (force || !isFresh(file)) {
            // Without a new file the old one is still better than an empty guide
            try {
                withContext(Dispatchers.IO) { download(cfg.Url, file) }
            } catch (e: IOException) {
                if (!useOldFile || !file.exists()) throw e
            }
        }
        return try {
            file.inputStream().use { XmltvParser.parseStream(it, cfg.Name, cfg.CountryCode, cfg.Priority, archiveIds) }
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
        hasNew = false
        index = GuideIndex.build(loadedSources.values.flatMap { it.values })
        loadedSourceCount = loadedSources.size
        links.clear()
        matchCache = ConcurrentHashMap()
        indexedAtNs = System.nanoTime()
    }

    /** What [resolve] already found, or null when it has to be looked for. For lists, which cannot wait. */
    fun known(serverOffsetMinutes: Int, channel: ChannelItem): EpgResolution? =
        matchCache[channel.uniqueKey]?.takeIf { it.serverOffsetMinutes == serverOffsetMinutes }?.resolution

    /** The guide of a channel for the screens: looked for beside them. */
    suspend fun find(serverOffsetMinutes: Int, channel: ChannelItem): EpgResolution =
        known(serverOffsetMinutes, channel) ?: withContext(finding) { resolve(serverOffsetMinutes, channel) }

    /** Takes long on a weak device. */
    fun resolve(serverOffsetMinutes: Int, channel: ChannelItem): EpgResolution {
        val cache = matchCache
        cache[channel.uniqueKey]?.let { if (it.serverOffsetMinutes == serverOffsetMinutes) return it.resolution }
        val fromServer = providerEpg[channel.serverId]?.get(channel.id)
        val chosen = overrides[channel.uniqueKey]
        val res = resolveInternal(serverOffsetMinutes, channel)
        cache[channel.uniqueKey] = CachedResolution(serverOffsetMinutes, res)
        // Something newer arrived in the meantime: this answer is not kept
        if (providerEpg[channel.serverId]?.get(channel.id) !== fromServer || overrides[channel.uniqueKey] !== chosen) cache.remove(channel.uniqueKey)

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
            for (src in matching) {
                val data = quiet { if (GuideMemory.isAbove(GuideMemory.ENOUGH)) null else downloadAndParse(src, false) }
                if (data.isNullOrEmpty()) continue
                loadedSources[src.Url] = data
                hasNew = true
            }
            showLoaded()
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

        val own = ownGuide?.find(channel, keysOf(channel), check)
        if (own != null && isReal(own.entry.programs) && own.entry.programs.any { it.isLiveAt(check) }) {
            return result(own.entry.programs, own.entry.sourceName, own.type, own.entry)
        }

        val provider = providerEpg[channel.serverId]?.get(channel.id).orEmpty()
        val providerIsReal = provider.isNotEmpty() && isReal(provider)
        if (providerIsReal && provider.any { it.isLiveAt(check) }) return result(provider, "Provider", "Provider")

        val shared = index.find(channel, keysOf(channel), check)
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

    private fun keysOf(channel: ChannelItem): NameKeys {
        val key = "${channel.countryHint}|${channel.name}"
        nameKeys[key]?.let { return it }
        if (nameKeys.size > 60_000) nameKeys.clear()
        return NameKeys.of(listOf(channel.name), channel.countryHint).also { nameKeys[key] = it }
    }

    companion object {
        private const val MAX_AGE_MS = 6L * 3_600_000L
        private const val RETRY_AFTER_MS = 30L * 60_000L
        private const val MAX_GUIDE_BYTES = 200L * 1024 * 1024
        private const val DOWNLOADS = 2
        private const val SHOW_EVERY_NS = 20_000_000_000L

        // Two at a time, so that a new list leaves processors for the picture
        private val finding = Dispatchers.Default.limitedParallelism(2)

        /** Guides are read by one thread that gives way to the picture and to the remote. */
        private val quietly = Executors.newSingleThreadExecutor { work ->
            Thread({
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
                work.run()
            }, "guides").apply { isDaemon = true }
        }.asCoroutineDispatcher()

        // A guide may take minutes to arrive, but must not hold the others forever
        private val guideClient = SharedHttp.client.newBuilder().callTimeout(5, TimeUnit.MINUTES).build()

        /** How long after a program it can still be watched. */
        fun archiveMs(channel: ChannelItem): Long =
            if (channel.hasArchive) (channel.archiveHours.takeIf { it > 0 } ?: 72).coerceIn(24, 168) * 3_600_000L else 0L

        /** The newest program that already began. [progs] are in the order of their times. */
        inline fun latestPast(progs: List<EpgProgram>, checkMs: Long, archiveMs: Long, test: (EpgProgram) -> Boolean): EpgProgram? {
            for (i in progs.indices.reversed()) {
                val p = progs[i]
                if (p.startUtcMs <= checkMs && p.endUtcMs > checkMs - archiveMs && test(p)) return p
            }
            return null
        }

        /** What is on now, or else the nearest one. What is over counts only where it can still be watched. */
        private inline fun nearest(progs: List<EpgProgram>, checkMs: Long, archiveMs: Long, test: (EpgProgram) -> Boolean): EpgProgram? {
            for (p in progs) if (p.endUtcMs > checkMs && test(p)) return p
            return if (archiveMs > 0L) latestPast(progs, checkMs, archiveMs, test) else null
        }
    }

    /** The guides of all the channels of a server. Finding them takes much longer than the search itself, so they are kept. */
    private class Links(
        val channels: List<ChannelItem>,
        val own: GuideIndex?,
        val general: GuideIndex,
        val ownEntries: Array<XmltvChannelEntry?>,
        val generalEntries: Array<XmltvChannelEntry?>
    )

    private suspend fun linksOf(serverId: String, channels: List<ChannelItem>): Links = linksMutex.withLock {
        val own = serverGuides[serverId]
        val general = index
        links[serverId]?.let { if (it.channels === channels && it.own === own && it.general === general) return@withLock it }
        val now = System.currentTimeMillis()
        fun entryIn(guide: GuideIndex, channel: ChannelItem): XmltvChannelEntry? {
            if (guide.entries.isEmpty()) return null
            val keys = keysOf(channel)
            return guide.findExact(channel, keys, now)?.entry ?: guide.findNear(keys, channel.countryHint)
        }
        val ownEntries = arrayOfNulls<XmltvChannelEntry>(channels.size)
        val generalEntries = arrayOfNulls<XmltvChannelEntry>(channels.size)
        for ((i, channel) in channels.withIndex()) {
            if (i % 64 == 0) currentCoroutineContext().ensureActive()
            ownEntries[i] = own?.let { entryIn(it, channel) }
            generalEntries[i] = entryIn(general, channel)
        }
        val made = Links(channels, own, general, ownEntries, generalEntries)
        // An old guide is not kept in the memory only because of a search
        if (index === general && serverGuides[serverId] === own) links[serverId] = made
        made
    }

    /** So the first search does not wait for it. */
    suspend fun prepareSearch(serverId: String, channels: List<ChannelItem>) {
        linksOf(serverId, channels)
    }

    private class Seen(val entry: XmltvChannelEntry, val archiveMs: Long) {
        override fun hashCode() = System.identityHashCode(entry) * 31 + archiveMs.hashCode()
        override fun equals(other: Any?) = other is Seen && other.entry === entry && other.archiveMs == archiveMs
    }

    /**
     * The program that fits the search best in every channel of [channels] that has one. The times are the ones to show, as in [resolve].
     * [past] looks only for what already began. [archive] is what the server told about the past of a channel.
     * The titles are quick to go over, so [onTitles] gets what they gave before the descriptions are read.
     */
    suspend fun search(
        serverId: String,
        serverOffsetMinutes: Int,
        channels: List<ChannelItem>,
        query: SearchQuery,
        past: Boolean = false,
        archive: (ChannelItem) -> List<EpgProgram>? = { null },
        include: (ChannelItem) -> Boolean = { true },
        onTitles: suspend (Map<String, EpgProgram>) -> Unit = {}
    ): Map<String, EpgProgram> {
        if (query.isEmpty || channels.isEmpty()) return emptyMap()
        val linked = linksOf(serverId, channels)
        val provider = providerEpg[serverId]
        val now = System.currentTimeMillis()
        val serverMs = serverOffsetMinutes * 60_000L
        val hits = LinkedHashMap<String, EpgProgram>()

        for (titles in listOf(true, false)) {
            val seen = HashMap<Seen, EpgProgram?>()
            for ((i, channel) in channels.withIndex()) {
                if (i % 64 == 0) currentCoroutineContext().ensureActive()
                if (!include(channel)) continue
                val key = channel.uniqueKey
                if (key in hits) continue
                val override = overrides[key]
                val offsetMs = serverMs + (override?.offsetMinutes ?: 0) * 60_000L
                val archiveMs = archiveMs(channel)

                fun pick(progs: List<EpgProgram>?, shiftMs: Long): EpgProgram? {
                    if (progs.isNullOrEmpty()) return null
                    val check = now - shiftMs
                    val test = { p: EpgProgram -> if (titles) query.inTitle(p) else query.inProgram(p) }
                    return if (past) latestPast(progs, check, archiveMs, test) else nearest(progs, check, archiveMs, test)
                }
                fun pick(entry: XmltvChannelEntry?): EpgProgram? {
                    if (entry == null) return null
                    // Many channels share one guide
                    if (offsetMs != serverMs) return pick(entry.programs, offsetMs)
                    val at = Seen(entry, archiveMs)
                    if (at in seen) return seen[at]
                    return pick(entry.programs, offsetMs).also { seen[at] = it }
                }

                val chosen = override?.xmltvChannelId?.takeIf { it.isNotEmpty() }?.let { findEntry(it, serverId) }
                val told = archive(channel)
                var hit: EpgProgram? = null
                if (past) hit = pick(told, serverMs)?.shifted(serverMs)
                if (hit == null) {
                    hit = when {
                        chosen != null -> pick(chosen)
                        // The server itself told what was on, so nothing has to be guessed by the name
                        past && !told.isNullOrEmpty() -> pick(provider?.get(channel.id), offsetMs)
                        else -> pick(linked.ownEntries[i]) ?: pick(provider?.get(channel.id), offsetMs) ?: pick(linked.generalEntries[i])
                    }?.shifted(offsetMs)
                }
                if (hit == null && !past) hit = pick(told, serverMs)?.shifted(serverMs)
                if (hit != null) hits[key] = hit
            }
            if (titles) onTitles(HashMap(hits))
        }
        return hits
    }

    /** Channels whose own guide already tells what was on in the last days, so the server does not have to be asked. */
    suspend fun channelsWithPast(serverId: String, channels: List<ChannelItem>): Set<String> {
        val linked = linksOf(serverId, channels)
        val now = System.currentTimeMillis()
        val out = HashSet<String>()
        for ((i, channel) in channels.withIndex()) {
            if (!channel.hasArchive) continue
            val from = now - minOf(archiveMs(channel), 48 * 3_600_000L) + 6 * 3_600_000L
            val programs = linked.ownEntries[i]?.programs ?: continue
            if (programs.first().startUtcMs <= from && programs.count { it.startUtcMs <= now && !ChannelNormalizer.isPlaceholderProgramTitle(it.title) } >= 8) {
                out.add(channel.uniqueKey)
            }
        }
        return out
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
        matchCache = ConcurrentHashMap()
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
