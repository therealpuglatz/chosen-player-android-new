package com.chosenplayer.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScreenRateTest {
    /** The rate that is found in a video whose pictures come at these times. */
    private fun measured(timesUs: Sequence<Long>): Float? {
        val meter = FrameRateMeter()
        return timesUs.firstNotNullOfOrNull { meter.add(it) }
    }
    private fun steady(fps: Double, seconds: Int = 12) = (0 until (fps * seconds).toInt()).asSequence().map { (it * 1_000_000 / fps).toLong() }
    /** Matroska files keep whole milliseconds. */
    private fun Sequence<Long>.inMs() = map { Math.round(it / 1000.0) * 1000L }

    @Test fun usualRatesAreToldApart() {
        for ((fps, name) in listOf(24000 / 1001.0 to 23.976f, 24.0 to 24f, 25.0 to 25f, 30000 / 1001.0 to 29.97f, 30.0 to 30f, 50.0 to 50f, 60000 / 1001.0 to 59.94f, 60.0 to 60f)) {
            assertEquals(name, measured(steady(fps))); assertEquals("in milliseconds", name, measured(steady(fps).inMs()))
        }
        assertNull("too short", measured(steady(50.0, 5))); assertNull("not a usual rate", measured(steady(17.0)))
    }

    @Test fun skippedPicturesAndBreaks() {
        assertEquals(50f, measured(steady(50.0).filterIndexed { i, _ -> i % 9 != 4 }))
        // Film inside a broadcast of 60: the pictures stay two and three steps in turn
        assertEquals(24f, measured(generateSequence(0 to 0L) { (i, t) -> i + 1 to t + if (i % 2 == 0) 33_333L else 50_000L }.map { it.second }.take(400)))
        // The time starts over in the middle: counted again from there
        val second = steady(25.0).map { it + 90_000_000L }
        assertEquals(25f, measured(steady(50.0, 4) + second))
        // An advertisement at another rate does not count until it lasts
        val meter = FrameRateMeter(); val found = (steady(50.0, 9) + steady(25.0, 4).map { it + 9_020_000L }).mapNotNull { meter.add(it) }.toList()
        assertEquals(setOf(50f), found.toSet())
    }

    private val uhd = listOf(60f, 59.94f, 50f, 30f, 29.97f, 25f, 24f, 23.976f).mapIndexed { i, hz -> ScreenMode(i + 1, 3840, 2160, hz) }
    private val hd = listOf(60f, 50f).mapIndexed { i, hz -> ScreenMode(i + 20, 1920, 1080, hz) }
    private fun choose(fps: Float, now: ScreenMode = uhd[0], modes: List<ScreenMode> = uhd + hd) = betterMode(modes, now, fps)?.let { it.width to it.hz }

    @Test fun theModeThatSuitsTheVideo() {
        assertEquals(3840 to 50f, choose(50f)); assertEquals("each picture twice", 3840 to 50f, choose(25f))
        assertEquals(3840 to 23.976f, choose(23.976f)); assertEquals(3840 to 24f, choose(24f))
        for (fps in listOf(60f, 59.94f, 30f, 29.97f)) assertNull("$fps is fine at 60", choose(fps))
        assertEquals(3840 to 59.94f, choose(59.94f, uhd[2])); assertEquals(3840 to 60f, choose(60f, uhd[2]))
        assertEquals("the resolution stays", 1920 to 50f, choose(25f, hd[0])); assertNull(choose(24f, hd[0]))
        assertNull("only one rate", choose(50f, modes = listOf(uhd[0]))); assertNull("120 shows film as it is", choose(24f, ScreenMode(9, 3840, 2160, 120f)))
    }
}
