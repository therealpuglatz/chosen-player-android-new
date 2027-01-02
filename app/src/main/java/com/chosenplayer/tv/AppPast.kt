package com.chosenplayer.tv

import android.os.SystemClock
import androidx.lifecycle.viewModelScope
import com.chosenplayer.tv.epg.ChannelNormalizer
import com.chosenplayer.tv.epg.EpgEngine
import com.chosenplayer.tv.epg.GuideMemory
import com.chosenplayer.tv.epg.SearchQuery
import com.chosenplayer.tv.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

// ==================== WHAT THE ARCHIVE CHANNELS SHOWED ====================
//
// A search in the archive needs the programs of the last days, and most servers tell them only channel by channel.
// So they are read once, quietly, and kept on the TV. A search goes over what is known and does not wait for the server.

private const val HOUR = 3_600_000L
private const val FIRST_READ_MS = 72 * HOUR
private const val SEARCH_WORKERS = 4
private const val SEARCH_QUESTIONS = 400
private const val QUIET_QUESTIONS = 120
private const val QUIET_GAP_MS = 400L
private const val GIVE_UP_AFTER = 6            // questions in a row without an answer
private const val LEAVE_ALONE_MS = 5 * 60_000L // a server that did not answer
private const val SHOW_EVERY_MS = 350L
private const val MAX_PROGRAMS = 100_000       // about 40 MB of memory

/** Adds what the server told now to what was known, without what can no longer be watched. */
internal fun AppViewModel.rememberPast(channel: ChannelItem, told: List<EpgProgram>) {
    val now = System.currentTimeMillis()
    val byStart = java.util.TreeMap<Long, EpgProgram>()
    pastPrograms[channel.uniqueKey]?.programs?.forEach { byStart[it.startUtcMs] = it }
    for (p in told) {
        if (p.startUtcMs > now || ChannelNormalizer.isPlaceholderProgramTitle(p.title)) continue
        byStart[p.startUtcMs] = if (p.description.length > 250) p.copy(description = p.description.take(250)) else p
    }
    val oldest = now - EpgEngine.archiveMs(channel)
    pastPrograms[channel.uniqueKey] = PastPrograms(byStart.values.filter { it.endUtcMs > oldest }, now)
}

internal suspend fun AppViewModel.loadPast(serverId: String, channels: List<ChannelItem>) {
    val saved = withContext(Dispatchers.IO) { storage.loadPast(serverId) }
    if (saved.isEmpty()) return
    val now = System.currentTimeMillis()
    // A big server keeps only the last days, so there is room for the new ones
    val most = if (saved.values.sumOf { it.programs.size } > MAX_PROGRAMS / 2) FIRST_READ_MS else Long.MAX_VALUE
    for (ch in channels) {
        if (!ch.hasArchive) continue
        val past = saved[ch.uniqueKey] ?: continue
        val oldest = now - minOf(most, EpgEngine.archiveMs(ch))
        pastPrograms.putIfAbsent(ch.uniqueKey, PastPrograms(past.programs.filter { it.endUtcMs > oldest }, past.readAtMs))
    }
}

private fun AppViewModel.savePast(serverId: String) {
    val prefix = "$serverId|"
    storage.savePast(serverId, pastPrograms.filterKeys { it.startsWith(prefix) })
}

/** The server was removed, or its address now leads to other channels. */
internal fun AppViewModel.forgetPast(serverId: String) {
    if (pastServerId == serverId) pastJob?.cancel()
    pastPrograms.keys.removeAll { it.startsWith("$serverId|") }
    viewModelScope.launch(Dispatchers.IO) { storage.deletePast(serverId) }
}

/**
 * Asks the server what its archive channels showed since the last time it was asked.
 * [searching] means that somebody waits for the answers. Otherwise it goes slowly, because many questions at once make some servers block the user.
 */
internal fun AppViewModel.readPast(serverId: String, searching: Boolean) {
    val prov = providers[serverId]?.takeIf { it.tellsPast } ?: return
    val srv = _ui.value.servers.firstOrNull { it.profile.id == serverId && it.connected } ?: return
    if (pastJob?.isActive == true && pastServerId == serverId && (pastForSearch || !searching)) return
    val silentSince = pastSilentAtMs[serverId]
    if (silentSince != null && SystemClock.elapsedRealtime() - silentSince < LEAVE_ALONE_MS) return
    pastJob?.cancel()
    pastServerId = serverId
    pastForSearch = searching
    pastJob = viewModelScope.launch {
        val waiting = withContext(Dispatchers.Default) { channelsToRead(srv, searching) }
        if (waiting.isEmpty()) return@launch
        val reader = PastReader(this@readPast, srv, waiting, searching)
        try {
            withContext(Dispatchers.IO) {
                // One question first: it shows whether the server answers, and whether other channels come with the answer
                if (!reader.askNext(0)) return@withContext
                coroutineScope {
                    repeat(if (searching) SEARCH_WORKERS else 1) { worker ->
                        launch { while (reader.askNext(worker)) if (!searching) delay(QUIET_GAP_MS) }
                    }
                }
            }
        } finally {
            val current = pastJob === currentCoroutineContext().job
            withContext(NonCancellable) {
                if (current) reader.show(finished = true)
                if (reader.answered && serverId in providers) withContext(Dispatchers.IO) { savePast(serverId) }
            }
        }
    }
}

private suspend fun AppViewModel.channelsToRead(srv: RuntimeServerState, searching: Boolean): MutableList<ChannelItem> {
    val st = _ui.value
    val now = System.currentTimeMillis()
    val goodForMs = if (searching) 3 * HOUR else 8 * HOUR
    val inGuide = epgEngine.channelsWithPast(srv.profile.id, srv.liveChannels)
    val liked = st.favorites + st.recentChannelKeys
    return srv.liveChannels
        .filter {
            it.hasArchive && it.uniqueKey !in st.hiddenChannels && it.uniqueKey !in inGuide &&
                now - (pastPrograms[it.uniqueKey]?.readAtMs ?: 0L) > goodForMs
        }
        .sortedBy { if (it.uniqueKey in liked) 0 else if (it.isSports) 1 else 2 }
        .toMutableList()
}

private class PastReader(
    private val vm: AppViewModel,
    private val srv: RuntimeServerState,
    private val waiting: MutableList<ChannelItem>,
    private val searching: Boolean
) {
    private val serverId = srv.profile.id
    private val total = waiting.size
    private val startedAtMs = System.currentTimeMillis()
    private val asked = AtomicInteger(0)
    private val silent = AtomicInteger(0)
    private val stored = AtomicInteger(vm.pastPrograms.values.sumOf { it.programs.size })
    private val news = ArrayList<ChannelItem>()
    private var done = 0
    private var shownAtMs = 0L

    @Volatile
    var answered = false
        private set

    private fun since(ch: ChannelItem): Long =
        vm.pastPrograms[ch.uniqueKey]?.let { it.readAtMs - HOUR } ?: (startedAtMs - minOf(FIRST_READ_MS, EpgEngine.archiveMs(ch)))

    /** Every worker takes from another part of the list, because neighbours may come in the same answer. */
    private fun take(worker: Int): ChannelItem? = synchronized(waiting) {
        if (waiting.isEmpty()) null else waiting.removeAt(worker * waiting.size / SEARCH_WORKERS)
    }

    /** Returns false when there is nothing more to ask, or no one to answer. */
    suspend fun askNext(worker: Int): Boolean {
        if (silent.get() >= GIVE_UP_AFTER || asked.incrementAndGet() > if (searching) SEARCH_QUESTIONS else QUIET_QUESTIONS) return false
        if (stored.get() > MAX_PROGRAMS || GuideMemory.isAbove(GuideMemory.ENOUGH)) return false
        val prov = vm.providers[serverId] ?: return false
        val ch = take(worker) ?: return false
        val since = since(ch)
        val answer = try {
            prov.fetchPast(ch, since)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        currentCoroutineContext().ensureActive()
        if (answer == null) {
            if (silent.incrementAndGet() >= GIVE_UP_AFTER) vm.pastSilentAtMs[serverId] = SystemClock.elapsedRealtime()
            synchronized(news) { done++ }
        } else {
            silent.set(0)
            // A neighbour that needs more days than this answer has will be asked by itself
            val others = synchronized(waiting) {
                waiting.filter { it.id in answer && since(it) >= since }.also { waiting.removeAll(it.toSet()) }
            }
            val read = others + ch
            for (c in read) {
                val before = vm.pastPrograms[c.uniqueKey]?.programs?.size ?: 0
                vm.rememberPast(c, answer[c.id].orEmpty())
                stored.addAndGet((vm.pastPrograms[c.uniqueKey]?.programs?.size ?: 0) - before)
            }
            answered = true
            synchronized(news) {
                news.addAll(read)
                done += read.size
            }
        }
        withContext(Dispatchers.Main) { show(finished = false) }
        return true
    }

    /** Adds what was found to the results on the screen. */
    fun show(finished: Boolean) {
        val st = vm.ui.value
        val text = st.archiveSearchQuery.trim()
        val now = SystemClock.elapsedRealtime()
        if (!finished && now - shownAtMs < SHOW_EVERY_MS) return
        shownAtMs = now
        val (fresh, count) = synchronized(news) { news.toList().also { news.clear() } to done }
        val here = st.activeServerId == serverId && text.length >= 2
        val shiftMs = srv.profile.epgOffsetMinutes * 60_000L
        val query = SearchQuery(text)
        val found = if (!here) emptyMap() else fresh.mapNotNull { ch -> vm.findInPast(ch, query, shiftMs)?.let { ch.uniqueKey to it } }.toMap()
        val status = if (finished || !here || !searching) "" else "${vm.tr("Reading the past days from the server")} ($count/$total)"
        if (found.isEmpty() && status == st.archiveScanStatus) return
        vm._ui.value = vm.ui.value.copy(
            archiveSearchEpgHits = if (found.isEmpty()) st.archiveSearchEpgHits else found + st.archiveSearchEpgHits,
            archiveScanStatus = status
        )
    }
}

private fun AppViewModel.findInPast(ch: ChannelItem, query: SearchQuery, shiftMs: Long): EpgProgram? {
    val programs = pastPrograms[ch.uniqueKey]?.programs ?: return null
    val check = System.currentTimeMillis() - shiftMs
    val reach = EpgEngine.archiveMs(ch)
    val hit = EpgEngine.latestPast(programs, check, reach) { query.inTitle(it) }
        ?: EpgEngine.latestPast(programs, check, reach) { query.inProgram(it) }
    return hit?.shifted(shiftMs)
}
