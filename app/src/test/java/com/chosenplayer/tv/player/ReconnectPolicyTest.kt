package com.chosenplayer.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ReconnectPolicyTest {
    private val policy = ReconnectPolicy()

    @Test
    fun waitsLongerAfterEveryFailure() {
        assertEquals(
            listOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L, 30_000L, 30_000L),
            (0 until 7).map { policy.nextDelayMs(it * 1_000L, hadPlayed = true) }
        )
    }

    @Test
    fun startsQuicklyAgainAfterRealPlayback() {
        repeat(5) { policy.nextDelayMs(0L, hadPlayed = true) }
        policy.onPlaying(1_000L)
        assertEquals(1_000L, policy.nextDelayMs(1_000L + ReconnectPolicy.STABLE_MS, hadPlayed = true))
    }

    @Test
    fun aShortFlashOfPictureIsNotARecovery() {
        policy.nextDelayMs(0L, hadPlayed = true)
        policy.onPlaying(1_000L)
        assertEquals(2_000L, policy.nextDelayMs(2_000L, hadPlayed = true))
        policy.onPlaying(ReconnectPolicy.PATIENCE_MS)
        assertNull(policy.nextDelayMs(ReconnectPolicy.PATIENCE_MS + 1L, hadPlayed = true))
    }

    @Test
    fun givesUpSoonerWhenNothingWasEverPlayed() {
        val late = ReconnectPolicy.FIRST_START_PATIENCE_MS + 1L
        policy.nextDelayMs(0L, hadPlayed = false)
        assertNull(policy.nextDelayMs(late, hadPlayed = false))
        assertNotNull(policy.nextDelayMs(late, hadPlayed = true))
        policy.reset()
        assertEquals(1_000L, policy.nextDelayMs(late, hadPlayed = false))
    }
}
