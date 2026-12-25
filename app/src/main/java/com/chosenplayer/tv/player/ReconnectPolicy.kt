package com.chosenplayer.tv.player

/** Decides when to try a lost stream again: quickly at first, then slowly, so that a server in trouble is not flooded. */
class ReconnectPolicy {
    private var attempts = 0
    private var failingSinceMs = NEVER
    private var playingSinceMs = NEVER

    /** Something else starts playing. */
    fun reset() {
        attempts = 0
        failingSinceMs = NEVER
        playingSinceMs = NEVER
    }

    fun onPlaying(nowMs: Long) {
        if (playingSinceMs == NEVER) playingSinceMs = nowMs
    }

    /** How long to wait before the next attempt, or null when it is time to give up. */
    fun nextDelayMs(nowMs: Long, hadPlayed: Boolean, refused: Boolean = false): Long? {
        // A picture that lasted only a moment does not count as a recovery
        if (playingSinceMs != NEVER && nowMs - playingSinceMs >= STABLE_MS) {
            attempts = 0
            failingSinceMs = NEVER
        }
        playingSinceMs = NEVER
        if (failingSinceMs == NEVER) failingSinceMs = nowMs
        val patienceMs = when {
            hadPlayed -> PATIENCE_MS
            refused -> REFUSED_PATIENCE_MS
            else -> FIRST_START_PATIENCE_MS
        }
        if (nowMs - failingSinceMs > patienceMs) return null
        val delays = if (refused) REFUSED_DELAYS_MS else DELAYS_MS
        return delays[minOf(attempts++, delays.lastIndex)]
    }

    companion object {
        private const val NEVER = -1L
        const val STABLE_MS = 8_000L
        const val PATIENCE_MS = 10 * 60_000L
        const val FIRST_START_PATIENCE_MS = 20_000L
        const val REFUSED_PATIENCE_MS = 90_000L // a closed connection may be counted by the server for about that long
        private val REFUSED_DELAYS_MS = longArrayOf(2_000L, 5_000L, 10_000L, 15_000L, 20_000L)
        private val DELAYS_MS = longArrayOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L, 30_000L)
    }
}
