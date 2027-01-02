package com.chosenplayer.tv

import com.chosenplayer.tv.model.ArchivePlace
import com.chosenplayer.tv.model.EpgProgram
import com.chosenplayer.tv.player.NowPlaying
import org.junit.Assert.*
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private const val MINUTE = 60_000L

/** An archive program ends, and nobody touches the remote. */
abstract class ArchiveNextBase : ArchivePlaceBase() {
    protected val minute = System.currentTimeMillis() / MINUTE * MINUTE
    protected fun program(title: String, fromMinute: Int, minutes: Int) = (minute + fromMinute * MINUTE).let { EpgProgram(it, it + minutes * MINUTE, title) }
    protected fun link(p: EpgProgram) = SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(p.startUtcMs))
    protected fun asked(p: EpgProgram) = server.hits.count { it.path.startsWith("/timeshift") && it.path.contains(link(p)) }
    protected val banner get() = vm.ui.value.statusBanner

    protected fun openServer(vararg guide: EpgProgram) {
        openServer()
        fun text(s: String) = Base64.getEncoder().encodeToString(s.toByteArray())
        val rows = guide.joinToString(",") { """{"start_timestamp":"${it.startUtcMs / 1000}","stop_timestamp":"${it.endUtcMs / 1000}","title":"${text(it.title)}","description":""}""" }
        fun question(action: String) = "/player_api.php?username=u&password=p&action=$action" to """{"epg_listings":[$rows]}"""
        // The longer beginnings first: the first one that fits answers
        server.bodies = linkedMapOf(question("get_simple_data_table"), question("get_short_epg")) + server.bodies
    }
    protected fun awaitProgram(title: String, limitMs: Long = 120_000) =
        await(title, limitMs) { (now as? NowPlaying.Catchup)?.program?.title == title && vm.player.exoPlayer.isPlaying }
    protected fun awaitLive() { await("the live channel", 120_000) { now is NowPlaying.Live }; awaitPlaying("live") }
}

class ArchiveNextTest : ArchiveNextBase() {
    @Test fun theNextProgramBeginsByItself() {
        val a = program("Morning", -300, 12); val b = program("Noon", -288, 12); val c = program("Evening", -276, 12)
        openServer(a, b, c); server.archiveSeconds = { 12 * 60.0 }
        vm.playCatchupProgram(ch(2), a, 11 * MINUTE); awaitPlaying("the first"); run(2_000); assertEquals(0, asked(b))
        awaitProgram("Noon"); note("next at ${pos}ms, banner=$banner"); assertTrue("$pos", pos < 5_000)
        assertEquals("Channel 2", (now as NowPlaying.Catchup).channel.name); assertTrue(vm.ui.value.isFullscreen); assertEquals("Noon", pState.subtitle)
        assertTrue("$banner", "$banner".contains("Noon")); shoot("archive-next")
        // Closing now and opening again goes on inside the new program, and not in the one that was over
        run(15_000); assertEquals("Noon", place.program.title)
        // Also when the viewer jumps to the end
        vm.player.seekBy(20 * MINUTE); awaitProgram("Evening"); assertEquals(1, server.hits.map { it.path }.filter { it.contains(link(c)) }.distinct().size)
        // Nothing is known after the last one, and the app says so instead of a picture that stands still
        vm.player.seekBy(20 * MINUTE); await("told") { pState.errorMessage == NOTHING_AFTER }; await("nothing to go on with") { place == ArchivePlace() }
    }
}

class ArchiveNextOverlapTest : ArchiveNextBase() {
    @Test fun aRecordingThatGoesOnAfterItsProgram() {
        val a = program("News flash", -300, 5); val b = program("Movie", -295, 30)
        openServer(a, b); server.archiveSeconds = { if (it.contains(link(a))) 8 * 60.0 else 30 * 60.0 }
        vm.playCatchupProgram(ch(2), a, 7 * MINUTE + 30_000); awaitPlaying("the first")
        awaitProgram("Movie"); await("what was seen is not shown again") { pos >= 3 * MINUTE - 3_000 }; assertTrue("$pos", pos < 4 * MINUTE)
    }
}

class ArchiveNextCutTest : ArchiveNextBase() {
    @Test fun aServerThatClosesInTheMiddle() {
        val a = program("Long one", -300, 30); val b = program("After it", -270, 30)
        openServer(a, b); server.archiveSeeks = false
        // Two minutes, then a rest of a minute and a half, and after that the server has nothing more of it
        server.archiveSeconds = { if (it.contains(link(a))) 130.0 else if (it.contains(link(a.copy(startUtcMs = a.startUtcMs + 2 * MINUTE)))) 90.0 else if (it.contains(link(b))) 1_800.0 else 0.0 }
        vm.playCatchupProgram(ch(2), a); awaitPlaying("the first")
        await("the rest of the same program", 300_000) { (now as? NowPlaying.Catchup)?.skippedMs == 2 * MINUTE }; assertEquals("Long one", watched().second); awaitPlaying("the rest")
        awaitProgram("After it", 300_000); note("links ${server.hits.map { it.path }.filter { it.startsWith("/timeshift") }.distinct()}"); assertTrue("$pos", pos < 5_000)
    }
}

class ArchiveNextToPresentTest : ArchiveNextBase() {
    @Test fun theArchiveReachesThePresent() {
        val a = program("Now on", -5, 60)
        openServer(a); server.archiveSeconds = { 6 * 60.0 }
        vm.playCatchupProgram(ch(2), a, 5 * MINUTE + 30_000); awaitPlaying("from its beginning"); awaitLive()
        assertEquals("Channel 2", vm.ui.value.playingChannel?.name); assertTrue(vm.ui.value.isFullscreen)
    }
}

class ArchiveNextNotReadyTest : ArchiveNextBase() {
    @Test fun aServerThatGivesAProgramOnlyAfterItIsOver() {
        val a = program("Before", -40, 20); val b = program("Now on", -20, 60)
        openServer(a, b); server.archiveSeconds = { 20 * 60.0 }
        server.code = listOf("ts", "m3u8").associate { "/timeshift/u/p/60/${link(b)}/2.$it" to 404 }
        vm.playCatchupProgram(ch(2), a, 19 * MINUTE + 30_000); awaitPlaying("the first"); awaitLive()
        assertTrue("it was tried first", asked(b) > 0); assertEquals("Channel 2", vm.ui.value.playingChannel?.name); assertNull(pState.errorMessage)
    }
}

class NextInListTest {
    private fun p(from: Int, to: Int, title: String = "P$from", id: String = "") = EpgProgram(from * MINUTE, to * MINUTE, title, providerProgramId = id)
    private fun next(list: List<EpgProgram>, end: Int, from: Int = end, now: Int = 1_000) = nextInList(list, end * MINUTE, from * MINUTE, now * MINUTE)?.title

    @Test fun whatComesAfter() {
        val list = listOf(p(60, 90), p(30, 60), p(0, 30)) // the newest first, as on the screen
        assertEquals("P30", next(list, 30)); assertEquals("P60", next(list, 60)); assertNull(next(list, 90))
        assertEquals("already seen", "P60", next(list, 30, from = 60))
        assertNull("not yet on", next(list, 30, now = 29))
        assertEquals("the one with the number of the server", "server", next(listOf(p(30, 60), p(31, 60, "server", "7")), 30))
        assertNull("too far", next(listOf(p(300, 330)), 30))
    }
}
