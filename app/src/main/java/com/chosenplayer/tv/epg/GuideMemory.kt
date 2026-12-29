package com.chosenplayer.tv.epg

import android.os.SystemClock

/** The guides are the biggest thing the app keeps. A small TV shows fewer of them, and does not run out of memory. */
internal object GuideMemory {
    /** From here on no other general guide is opened. */
    const val ENOUGH = 0.70f
    /** From here on a guide that is being read is cut. */
    const val FULL = 0.85f

    private const val CLEAN_AGAIN_MS = 2_000L
    private var cleanedAtMs = -CLEAN_AGAIN_MS

    @Volatile internal var usedForTests: Float? = null

    private fun used(): Float = usedForTests ?: Runtime.getRuntime().let { (it.totalMemory() - it.freeMemory()).toFloat() / it.maxMemory() }

    fun isAbove(part: Float): Boolean {
        if (used() < part) return false
        // Much of it may be things that nobody needs any more
        synchronized(this) {
            val now = SystemClock.elapsedRealtime()
            if (now - cleanedAtMs >= CLEAN_AGAIN_MS) {
                Runtime.getRuntime().gc()
                cleanedAtMs = SystemClock.elapsedRealtime()
            }
        }
        return used() >= part
    }
}
