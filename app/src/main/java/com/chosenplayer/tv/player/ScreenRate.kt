package com.chosenplayer.tv.player

import android.app.Activity
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import kotlin.math.abs
import kotlin.math.roundToInt

private val STANDARD_RATES = floatArrayOf(23.976f, 24f, 25f, 29.97f, 30f, 50f, 59.94f, 60f, 100f, 119.88f, 120f)

/** The usual rate that a measured one stands for. Null for something that no screen follows. */
internal fun standardRate(fps: Float): Float? =
    STANDARD_RATES.minByOrNull { abs(it / fps - 1f) }?.takeIf { fps > 0f && abs(it / fps - 1f) < 0.005f }

/** Finds how many pictures a second a video has, by their times: most broadcasts do not declare it. */
internal class FrameRateMeter {
    private val steps = ArrayList<Long>()
    private var total = 0L
    private var last = NONE
    private var previous: Float? = null

    /** Returns the rate when two parts of the video in a row agree about it. */
    fun add(timeUs: Long): Float? {
        val step = timeUs - last
        val first = last == NONE
        last = timeUs
        if (first) return null
        if (step <= 0L || step > 500_000L) {
            // A jump or a break in the broadcast
            clear()
            previous = null
            return null
        }
        steps.add(step)
        total += step
        // Film inside a broadcast has short and long steps in turn, so they are counted in pairs
        if (total < PART_US || steps.size % 2 != 0) return null
        val rate = standardRate(measured())
        clear()
        val agreed = rate != null && rate == previous
        previous = rate
        return if (agreed) rate else null
    }

    private fun measured(): Float {
        val usual = steps.sorted()[steps.size / 2]
        // A picture that was skipped leaves a double step
        val frames = steps.sumOf { (it.toDouble() / usual + 0.25).toInt().coerceAtLeast(1) }
        return (frames * 1_000_000.0 / total).toFloat()
    }

    private fun clear() {
        steps.clear()
        total = 0L
    }

    private companion object {
        const val NONE = Long.MIN_VALUE
        const val PART_US = 3_000_000L
    }
}

internal data class ScreenMode(val id: Int, val width: Int, val height: Int, val hz: Float)

/** How far the screen is from showing every picture for the same time. */
private fun misfit(hz: Float, fps: Float): Float = abs(hz / (fps * (hz / fps).roundToInt().coerceAtLeast(1)) - 1f)

/** The mode of the screen that suits the video, at the same resolution. Null when the present one is good, or there is no better. */
internal fun betterMode(modes: List<ScreenMode>, current: ScreenMode, fps: Float): ScreenMode? {
    // 60 instead of 59.94 repeats one picture in 16 seconds. That is not worth a black screen.
    val enough = 0.002f
    if (misfit(current.hz, fps) <= enough) return null
    return modes
        .filter { it.width == current.width && it.height == current.height && misfit(it.hz, fps) <= enough }
        .minWithOrNull(
            compareBy<ScreenMode> { if (misfit(it.hz, fps) < 0.0005f) 0 else 1 }
                // The menus of the app are smooth too at 50 and 60
                .thenBy { if (it.hz in 47f..61f) 0 else if (it.hz < 47f) 1 else 2 }
                .thenBy { it.hz }
        )
}

/** Changes how many times a second the TV refreshes the picture. */
class ScreenRate(private val activity: Activity) {
    /** The mode to change to for a video with this rate. */
    internal fun modeFor(fps: Float): ScreenMode? {
        val display = displayOf(activity) ?: return null
        // In the small window the screen belongs to another app
        if (isForbidden(activity) || activity.isInPictureInPictureMode) return null
        return betterMode(display.supportedModes.map { it.simple() }, display.mode.simple(), fps)
            // Asked before, and the TV did not do it: asking on every channel would only repeat the notice
            ?.takeIf { it.id != activity.window.attributes.preferredDisplayModeId }
    }

    internal fun use(mode: ScreenMode) = prefer(mode.id)

    /** Back to the rate that the TV had. */
    fun release() = prefer(0)

    private fun prefer(modeId: Int) {
        val window = activity.window
        if (window.attributes.preferredDisplayModeId == modeId) return
        window.attributes = window.attributes.apply { preferredDisplayModeId = modeId }
    }

    companion object {
        internal var forbiddenForTests: Boolean? = null

        private fun Display.Mode.simple() = ScreenMode(modeId, physicalWidth, physicalHeight, refreshRate)

        private fun displayOf(context: Context): Display? =
            (context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.getDisplay(Display.DEFAULT_DISPLAY)

        private fun isForbidden(context: Context): Boolean {
            forbiddenForTests?.let { return it }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
            val manager = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return false
            return manager.matchContentFrameRateUserPreference == DisplayManager.MATCH_CONTENT_FRAMERATE_NEVER
        }

        /** What the viewer should know before relying on it. A key of Loc. */
        fun note(context: Context): String {
            val display = displayOf(context)
            val now = display?.mode?.simple()
            val rates = display?.supportedModes.orEmpty().map { it.simple() }
                .filter { it.width == now?.width && it.height == now.height }.map { it.hz.roundToInt() }.distinct()
            return when {
                isForbidden(context) -> "The TV settings forbid matching the frame rate. Allow it in the display settings of the TV"
                rates.size < 2 -> "This TV offers only one refresh rate, so nothing will change"
                else -> "The TV follows the rate of the video a few seconds after it starts. The screen goes black for a moment"
            }
        }
    }
}
