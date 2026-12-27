package com.chosenplayer.tv

import android.view.KeyEvent
import com.chosenplayer.tv.ui.delayText
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** A movie with a line in every second: "line 7" is shown from 7.0 to 7.6. */
abstract class TimingBase : PlaceBase() {
    protected fun file(name: String = "a", word: String = "line", lines: Int = 3_500) = File(activity.get().filesDir, "$name.srt").apply {
        fun at(s: Int, ms: Int) = "%02d:%02d:%02d,%03d".format(s / 3600, s / 60 % 60, s % 60, ms)
        writeText((1..lines).joinToString("\n") { "$it\n${at(it, 0)} --> ${at(it, 600)}\n$word $it\n" })
    }
    protected fun shown() = vm.player.exoPlayer.currentCues.cues.joinToString { it.text.toString() }
    /** How far the movie is from the time that the file gives the line on the screen. The threads of the test are sometimes late, so the best of a few. */
    protected fun lateness(word: String = "line"): Long = (1..4).minOf {
        await("a gap") { shown().isEmpty() }; await("a line") { shown().startsWith(word) }
        pos - shown().substringAfter(' ').toLong() * 1_000L
    }
    protected fun near(expected: Long, got: Long) = assertTrue("expected $expected, got $got", got in expected - 60..expected + 300).also { note("asked $expected, got $got") }
    protected fun startMovie() { vm.playVod(movie(), startPositionMs = 100_000L); awaitPlaying("movie") }
    protected fun load(f: File) { vm.player.attachExternalSubtitle(f); awaitPlaying("with subtitles"); await("tracks") { pState.subtitleTracks.any { it.selected } } }
}

class SubtitleDelayTest : TimingBase() {
    @Test fun linesMoveWithoutOpeningTheMovieAgain() {
        startMovie(); load(file()); near(0, lateness()); val opened = server.count("/movie")
        vm.player.setSubtitleDelay(1_500L); run(3_000); near(1_500, lateness())
        vm.player.setSubtitleDelay(-2_000L); run(500); near(-2_000, lateness())
        assertEquals("no new connection", opened, server.count("/movie"))
        // After a jump the lines from before the new place are there at once
        vm.player.setSubtitleDelay(20_000L); val target = pos + 600_000L; vm.player.seekBy(600_000L); awaitPlaying("after a jump")
        await("a line") { shown().isNotEmpty() }; note("first line ${pos - target}ms after the jump"); assertTrue("${pos - target}", pos - target < 3_000); near(20_000, lateness())
        vm.player.seekBy(-300_000L); awaitPlaying("back"); near(20_000, lateness())
        // The connection was lost: the same movie, with the same file and timing
        server.cut(); server.down = true; await("noticed", 250_000) { pState.isReconnecting }; server.down = false; awaitPlaying("again", 60_000); near(20_000, lateness())
        // Another file starts from its own times
        load(file("b", "other")); assertEquals(0L, pState.subtitleDelayMs); near(0, lateness("other"))
        vm.player.setSubtitleDelay(500_000L); assertEquals(120_000L, pState.subtitleDelayMs)
        vm.playVod(movie("n")); awaitPlaying("next movie"); assertEquals(0L, pState.subtitleDelayMs); assertEquals("", shown())
    }
}

class SubtitleEndTest : TimingBase() {
    @Test fun lateLinesDoNotHoldTheEnd() {
        startMovie(); load(file(lines = 3_700)); vm.player.setSubtitleDelay(60_000L)
        val length = vm.player.exoPlayer.duration; vm.player.exoPlayer.seekTo(length - 6_000); awaitPlaying("near the end")
        await("the end", 200_000) { vm.player.exoPlayer.playbackState == androidx.media3.common.Player.STATE_ENDED }
        note("length $length, ended at $pos"); assertTrue("$length $pos", pos < length + 12_000)
    }
}

class SubtitleBarTest : TimingBase() {
    private fun ok() = press(KeyEvent.KEYCODE_DPAD_CENTER)
    @Test fun remoteMovesTheSubtitles() {
        startMovie(); run(300)
        load(file()); run(500); ok(); look("osd", 2); shoot("f-timing-osd")
        // From the pause button to the timing button: after the four jumps and the search
        press(right, 6); ok(); look("timing", 3); shoot("f-timing-bar"); val place = pos; val from = clock
        ok(); ok(); assertEquals(1_000L, pState.subtitleDelayMs)
        press(left, 2); ok(); assertEquals(500L, pState.subtitleDelayMs); press(left); ok(); assertEquals(-4_500L, pState.subtitleDelayMs)
        look("timing-moved", 2); shoot("f-timing-moved")
        val jumped = (pos - place) - (clock - from); note("played ${pos - place}ms in ${clock - from}ms"); assertTrue("the arrows moved the movie by $jumped", jumped in -5_000..5_000)
        press(KeyEvent.KEYCODE_BACK); run(300); assertTrue("still in the movie", vm.ui.value.isFullscreen); assertEquals(-4_500L, pState.subtitleDelayMs)
        val before = pos; press(right); awaitPlaying("jumped"); assertTrue("the arrows move the movie again", pos - before > 12_000)
    }
}

class DelayTextTest {
    @Test fun textOfTheDelay() {
        assertEquals("\u2066+0.5\u2069 sec", delayText(500, "en")); assertEquals("\u2066-12.0\u2069 שנ׳", delayText(-12_000, "he")); assertEquals("\u20660.0\u2069 sec", delayText(0, "en"))
    }
}
