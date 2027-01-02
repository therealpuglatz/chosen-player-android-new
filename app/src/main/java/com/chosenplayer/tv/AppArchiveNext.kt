package com.chosenplayer.tv

import androidx.lifecycle.viewModelScope
import com.chosenplayer.tv.epg.ChannelNormalizer
import com.chosenplayer.tv.model.ChannelItem
import com.chosenplayer.tv.model.EpgProgram
import com.chosenplayer.tv.model.SourceType
import com.chosenplayer.tv.player.ArchiveLink
import com.chosenplayer.tv.player.FaultLog
import com.chosenplayer.tv.player.NowPlaying
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

// ==================== WHEN A PROGRAM OF THE ARCHIVE ENDS, THE NEXT ONE BEGINS ====================
//
// The server cuts its archive by the times of the guide, and broadcasts rarely keep to them. The end of a program
// that began late is at the beginning of the next recording, so the archive goes on by itself, as the channel did.

private const val MINUTE = 60_000L
private const val LOOK_AHEAD_MS = 2 * MINUTE   // the next program is looked for before it is needed
private const val CUT_SHORT_MS = 3 * MINUTE    // a recording that is shorter than its program by more than this was cut
private const val PRESENT_MS = 2 * MINUTE      // closer than this to the present it is simply the live channel
private const val CLOSE_TO_END_MS = 10_000L
private const val ONLY_A_MOMENT_MS = 20_000L   // some servers send a short clip instead of a program they do not have
private const val SMALL_HOLE_MS = 10 * MINUTE
private const val LARGEST_HOLE_MS = 180 * MINUTE

/** What is known about the archive program that plays now. Every program that is opened gets a new one. */
internal class ArchiveFlow {
    val openedAtMs = System.currentTimeMillis()
    var startedByItself = false
    var next: Deferred<EpgProgram?>? = null
    /** How far inside the program the server closed it too early. Below zero when it did not. */
    var cutAtMs = -1L
}

/** The first program after [endMs] that had not ended yet at [fromMs]. */
internal fun nextInList(programs: List<EpgProgram>, endMs: Long, fromMs: Long, nowMs: Long): EpgProgram? {
    val after = programs.filter {
        it.startUtcMs in (endMs - MINUTE)..minOf(nowMs, endMs + LARGEST_HOLE_MS) &&
            it.endUtcMs > fromMs + MINUTE && !ChannelNormalizer.isPlaceholderProgramTitle(it.title)
    }
    val first = after.minByOrNull { it.startUtcMs } ?: return null
    // The same program from the server itself: some servers open it only by their own number
    return after.firstOrNull { it.hasServerId && it.startUtcMs - first.startUtcMs <= PRESENT_MS } ?: first
}

private val EpgProgram.hasServerId get() = providerProgramId.isNotBlank() || providerCmd.isNotBlank()

private fun AppViewModel.archiveNow() = _ui.value.nowPlaying as? NowPlaying.Catchup

/** How far inside the program the viewer is. */
private fun AppViewModel.reachedMs(target: NowPlaying.Catchup) = target.skippedMs + player.progress.value.positionMs

private fun AppViewModel.lengthMs(target: NowPlaying.Catchup): Long {
    val known = player.progress.value.durationMs
    return if (known > 0L) target.skippedMs + known else target.program.endUtcMs - target.program.startUtcMs
}

private suspend fun AppViewModel.findNext(channel: ChannelItem, endMs: Long, fromMs: Long): EpgProgram? {
    val shiftMs = guideOffset(channel) * MINUTE
    val needsId = providers[channel.serverId]?.type == SourceType.STALKER
    val onScreen = _ui.value.let { if (it.catchupChannel?.uniqueKey == channel.uniqueKey) it.catchupPrograms else emptyList() }
    val past = pastPrograms[channel.uniqueKey]?.programs.orEmpty().map { it.shifted(shiftMs) }
    val guide = epgEngine.find(guideOffset(channel), channel).programs
    val lists = listOf(onScreen, past, guide)
    for (list in lists) {
        val found = nextInList(list, endMs, fromMs, System.currentTimeMillis()) ?: continue
        if (found.startUtcMs - maxOf(endMs, fromMs) <= SMALL_HOLE_MS && (!needsId || found.hasServerId)) return found
    }
    val told = askForPast(channel, guide.filter { it.startUtcMs <= System.currentTimeMillis() }, pastPrograms[channel.uniqueKey]?.programs.orEmpty(), shiftMs)
    nextInList(told + lists.flatten(), endMs, fromMs, System.currentTimeMillis())?.let { return it }
    // The past of a server often does not include the program that is on now
    val around = providers[channel.serverId]?.fetchChannelShortEpg(channel).orEmpty().map { it.shifted(shiftMs) }
    return nextInList(around, endMs, fromMs, System.currentTimeMillis())
}

private fun AppViewModel.lookForNext(target: NowPlaying.Catchup, fromMs: Long): Deferred<EpgProgram?> = viewModelScope.async(Dispatchers.Main) {
    try {
        findNext(target.channel, target.program.endUtcMs, fromMs)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        FaultLog.add("the next program was not found: ${e.javaClass.simpleName}")
        null
    }
}

/** Once a second. */
internal fun AppViewModel.watchArchive() {
    val target = archiveNow() ?: return
    val flow = archiveFlow ?: return
    if (player.hasPlayed) {
        if (flow.next == null && lengthMs(target) - reachedMs(target) < LOOK_AHEAD_MS) flow.next = lookForNext(target, target.program.endUtcMs)
        return
    }
    if (player.state.value.errorMessage == null) return
    // Many servers give a program only after it is over
    if (flow.startedByItself && target.program.endUtcMs > System.currentTimeMillis()) goLive(target)
    else if (flow.cutAtMs >= 0L) {
        flow.cutAtMs = -1L
        playNext(target)
    }
}

/** The recording that the server sent is over. */
internal fun AppViewModel.onArchiveEnded() {
    val target = archiveNow() ?: return
    val flow = archiveFlow ?: return
    player.pollProgress(force = true)
    val now = System.currentTimeMillis()
    val length = target.program.endUtcMs - target.program.startUtcMs
    val reached = reachedMs(target)
    FaultLog.add("the program of the archive ended after ${reached / 1000}s of ${length / 1000}s")
    val nothingCame = !player.hasPlayed || (reached - target.skippedMs < ONLY_A_MOMENT_MS && length > MINUTE)
    if (nothingCame && flow.cutAtMs < 0L) {
        // Going on from here could run through the whole list in a minute
        if (flow.startedByItself && target.program.endUtcMs > now) goLive(target) else player.showError(NOT_ON_SERVER)
        return
    }
    val wasOnAir = flow.openedAtMs < target.program.endUtcMs
    if (player.hasPlayed && length - reached > (if (wasOnAir) MINUTE else CUT_SHORT_MS)) {
        if (now - (target.program.startUtcMs + reached) < PRESENT_MS) {
            goLive(target)
            return
        }
        if (reached - maxOf(flow.cutAtMs, 0L) >= MINUTE && goOnInside(target, reached, wasOnAir)) return
    }
    playNext(target)
}

/** The connection was lost right at the end: there is nothing more to bring from this program. */
internal fun AppViewModel.isArchiveOver(hadPlayed: Boolean): Boolean {
    val target = archiveNow() ?: return false
    if (!hadPlayed) return false
    player.pollProgress(force = true)
    if (kotlin.math.abs(lengthMs(target) - reachedMs(target)) > CLOSE_TO_END_MS) return false
    viewModelScope.launch(Dispatchers.Main) { if (_ui.value.nowPlaying === target) playNext(target) }
    return true
}

/** The server closed the program in its middle, or gave only what it had recorded until then. Asks for the rest of it. */
private fun AppViewModel.goOnInside(target: NowPlaying.Catchup, reached: Long, wasOnAir: Boolean): Boolean {
    when {
        ArchiveLink.canBeginLater(player.currentUrl) -> {
            archiveFlow = ArchiveFlow()
            openArchive(target.copy(skippedMs = reached / MINUTE * MINUTE), onlyOneTry = true)
        }
        wasOnAir -> startPlaying(target.copy(skippedMs = 0L), reached)
        else -> return false
    }
    archiveFlow?.cutAtMs = reached
    archiveFlow?.startedByItself = true
    return true
}

/** The rest of the program could not be opened. Returns false when that was not what was tried. */
internal fun AppViewModel.skipLostRest(): Boolean {
    val target = archiveNow() ?: return false
    if ((archiveFlow?.cutAtMs ?: -1L) < 0L) return false
    playNext(target)
    return true
}

private fun AppViewModel.playNext(target: NowPlaying.Catchup) {
    val flow = archiveFlow ?: return
    val end = target.program.endUtcMs
    // Some recordings go on after their program. What was already seen of the next one is not shown again
    val from = (target.program.startUtcMs + reachedMs(target)).let { if (it - end >= MINUTE) it else end }
    val search = if (from == end) flow.next ?: lookForNext(target, end).also { flow.next = it } else lookForNext(target, from)
    viewModelScope.launch(Dispatchers.Main) {
        val next = search.await()
        // Meanwhile the viewer chose something else, or went back inside the program
        if (archiveFlow !== flow || _ui.value.nowPlaying !== target || player.exoPlayer.isPlaying) return@launch
        val now = System.currentTimeMillis()
        val place = maxOf(from, next?.startUtcMs ?: from)
        when {
            now - place < PRESENT_MS -> goLive(target)
            next == null -> player.showError(NOTHING_AFTER)
            else -> {
                startPlaying(NowPlaying.Catchup(target.channel, next), (from - next.startUtcMs).takeIf { it >= MINUTE } ?: 0L)
                archiveFlow?.startedByItself = true
                showBanner("Next program", next.title)
            }
        }
    }
}

private fun AppViewModel.goLive(target: NowPlaying.Catchup) {
    archiveFlow = null
    playChannel(target.channel, goFullscreen = _ui.value.isFullscreen)
    showBanner("The archive reached the present. Playing live")
}

internal const val NOT_ON_SERVER = "The server does not have this program"
internal const val NOTHING_AFTER = "The program is over, and the guide does not tell what came after it"
