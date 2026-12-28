package com.chosenplayer.tv

import com.chosenplayer.tv.model.ArchivePlace
import com.chosenplayer.tv.player.ArchiveLink
import com.chosenplayer.tv.player.NowPlaying
import org.junit.Assert.*
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private const val MINUTE = 60_000L

/** The archive as real servers give it: a transport stream, and an answer that takes its time. */
abstract class RealArchiveBase : ArchivePlaceBase() {
    protected fun start(minutes: Int) = SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(program.startUtcMs + minutes * MINUTE))
    protected val links get() = server.hits.filter { it.path.startsWith("/timeshift") }
    protected val skipped get() = (now as? NowPlaying.Catchup)?.skippedMs ?: -1L
    protected fun stoppedAt(positionMs: Long) { storage.saveArchivePlace(ArchivePlace("x", "2", program, positionMs)); server.hits.clear(); reopen() }
    protected fun goesOn(limitMs: Long = 200_000): Long {
        val took = await("goes on", limitMs) { assertNull("${links.size} requests", pState.errorMessage); vm.player.exoPlayer.isPlaying && pos + skipped >= 20 * MINUTE }
        note("goes on after ${took}ms at ${(pos + skipped) / 1000}s, ${links.size} requests, links ${links.map { it.path }.distinct()}")
        assertTrue("${pos + skipped}", pos + skipped < 21 * MINUTE + 10_000); return took
    }
    /** The place that is asked for is in the middle, and not one of the ends that are read to know the length. */
    protected fun FakeServer.Hit.isJump() = path.startsWith("/timeshift") && range in 2_000_000L..400_000_000L
}

private const val STOPPED = 20 * MINUTE + 30_000

class ArchiveSlowServerTest : RealArchiveBase() {
    @Test fun aServerThatAnswersSlowly() {
        openServer(); server.archiveIsBroadcast = true; server.archiveDelayMs = 1_500
        vm.playCatchupProgram(ch(2), program); note("from the list: ${awaitPlaying("from the list")}ms, ${links.size} requests"); run(5_000); vm.onBack(); run(200)
        stoppedAt(STOPPED); val took = goesOn(); assertTrue("$took", took < 40_000)
        // Lost in the middle: continues from there, and does not start over
        run(8_000); val left = pos + skipped; server.archiveDelayMs = 0; server.cut(); run(20_000); awaitPlaying("after the cut")
        note("before the cut ${left / 1000}s, after it ${(pos + skipped) / 1000}s"); assertTrue("$left ${pos + skipped}", pos + skipped in left..left + 60_000)
    }
}

class ArchiveSilentJumpTest : RealArchiveBase() {
    @Test fun aServerThatNeverAnswersAJump() {
        openServer(); server.archiveIsBroadcast = true; server.silent = { it.isJump() }
        stoppedAt(STOPPED); val took = goesOn(); assertTrue("$took", took < 60_000); assertEquals(20 * MINUTE, skipped)
    }
}

class ArchiveOnlyFromTheBeginningTest : RealArchiveBase() {
    @Test fun aServerThatOnlyPlaysFromTheBeginning() {
        openServer(); server.archiveIsBroadcast = true; val whole = start(0)
        server.silent = { it.isJump() || it.path.startsWith("/timeshift") && !it.path.contains(whole) }
        stoppedAt(STOPPED); run(2_000)
        val took = await("plays from the beginning", 200_000) { assertNull("${links.size} requests", pState.errorMessage); vm.player.exoPlayer.isPlaying && skipped == 0L && pos in 500..60_000 }
        note("from the beginning after ${took}ms, ${links.size} requests, banner=${vm.ui.value.statusBanner}"); assertTrue("$took", took < 90_000)
        assertTrue("${vm.ui.value.statusBanner}", vm.ui.value.statusBanner.orEmpty().contains("מההתחלה"))
        vm.onBack(); run(200); assertEquals("looking for a moment does not lose the place", STOPPED, place.positionMs)
    }
}

class ArchiveSilentLaterLinkTest : RealArchiveBase() {
    @Test fun noJumpsAndNoLinksThatBeginLater() {
        openServer(); server.archiveIsBroadcast = true; server.archiveSeeks = false; val whole = start(0)
        server.silent = { it.path.startsWith("/timeshift") && !it.path.contains(whole) }
        stoppedAt(STOPPED); await("tried a later link", 60_000) { links.any { !it.path.contains(whole) } }
        val took = await("plays from the beginning", 200_000) { assertNull("${links.size} requests", pState.errorMessage); vm.player.exoPlayer.isPlaying && skipped == 0L && pos > 500 }
        note("from the beginning after ${took}ms, ${links.size} requests, banner=${vm.ui.value.statusBanner}"); assertTrue("$took", took < 60_000)
    }
}

class ArchiveHiddenWhileOpeningTest : RealArchiveBase() {
    @Test fun leavingBeforeThePlaceIsReached() {
        openServer(); server.archiveIsBroadcast = true; server.archiveDelayMs = 1_500
        stoppedAt(STOPPED); await("the jump began", 60_000) { links.any { it.isJump() } }
        activity.pause().stop(); run(1_000); val n = links.size; run(45_000)
        assertEquals("nothing is asked while the app is hidden", n, links.size)
        activity.start().resume(); val took = goesOn(); assertTrue("$took", took < 40_000); assertEquals(0L, skipped)
    }
}

class ArchiveLinkTest {
    @Test fun linksThatBeginLater() {
        val link = "http://a.b:80/timeshift/u/p/60/2026-12-31:23-50/7.ts"
        assertEquals("http://a.b:80/timeshift/u/p/40/2027-01-01:00-10/7.ts", ArchiveLink.beginLater(link, 20 * MINUTE + 59_000))
        assertEquals(link, ArchiveLink.beginLater(link, 0L))
        assertEquals("never shorter than ten minutes", "http://a.b:80/timeshift/u/p/10/2027-01-01:00-45/7.ts?t=1", ArchiveLink.beginLater("$link?t=1", 55 * MINUTE))
        assertEquals("http://a/timeshift/u/p/30/2026-12-31%3A12-30/7.m3u8", ArchiveLink.beginLater("http://a/timeshift/u/p/60/2026-12-31%3A12-00/7.m3u8", 30 * MINUTE))
        val other = "http://a/media/55.mpg?token=x"
        assertFalse(ArchiveLink.canBeginLater(other)); assertEquals(other, ArchiveLink.beginLater(other, 30 * MINUTE))
    }
}
