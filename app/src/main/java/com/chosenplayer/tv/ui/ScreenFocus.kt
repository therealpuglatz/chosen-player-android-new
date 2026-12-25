package com.chosenplayer.tv.ui

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import com.chosenplayer.tv.MainSection
import kotlinx.coroutines.delay

private const val STEP_MS = 60L
private const val WAIT_FOR_LAST_MS = 420L      // the place from before may need a moment to appear
private const val WAIT_FOR_CONTENT_MS = 2_500L // then a button of the screen is better than nothing
private const val GIVE_UP_MS = 20_000L

/** Decides what is marked when a screen opens, and remembers the place in every screen for the way back. */
class ScreenFocus {
    class Spot(val requester: FocusRequester) {
        var start = false
        var fallback = false
        var marked = false
    }

    private val spots = LinkedHashMap<String, Spot>()
    private val last = HashMap<MainSection, String>()
    internal var section = MainSection.HOME
    internal var keyPressed = false
    internal var requests by mutableIntStateOf(0)
        private set

    internal fun attach(key: String, spot: Spot) { spots[key] = spot }
    internal fun detach(key: String, spot: Spot) { if (spots[key] === spot) spots.remove(key) }
    internal fun onMarked(key: String) { last[section] = key }

    /** Marks this place now, or as soon as it appears. */
    fun jumpTo(key: String) {
        last[section] = key
        again()
    }

    internal fun again() { requests++ }

    internal fun find(waitedMs: Long = GIVE_UP_MS): Spot? {
        val before = last[section]
        before?.let { spots[it] }?.let { return it }
        if (before != null && waitedMs < WAIT_FOR_LAST_MS) return null
        return spots.values.firstOrNull { it.start }
            ?: if (waitedMs >= WAIT_FOR_CONTENT_MS) spots.values.firstOrNull { it.fallback } else null
    }

    /** Content may still be on its way from the server. Stops as soon as a key is pressed. */
    internal suspend fun place() {
        keyPressed = false
        var waited = 0L
        while (waited < GIVE_UP_MS && !keyPressed) {
            val spot = find(waited)
            if (spot != null) {
                if (!spot.marked) runCatching { spot.requester.requestFocus() }
                if (spot.marked) return
            }
            delay(STEP_MS)
            waited += STEP_MS
        }
    }
}

val LocalScreenFocus = staticCompositionLocalOf<ScreenFocus?> { null }

/**
 * A place that can be marked again after coming back to the screen. [start] is where a new screen begins,
 * and [fallback] is used when the screen has nothing to begin with.
 */
@Composable
fun Modifier.focusSpot(key: String, start: Boolean = false, fallback: Boolean = false): Modifier {
    val focus = LocalScreenFocus.current ?: return this
    val spot = remember(key) { ScreenFocus.Spot(FocusRequester()) }
    SideEffect {
        spot.start = start
        spot.fallback = fallback
    }
    DisposableEffect(spot) {
        focus.attach(key, spot)
        onDispose { focus.detach(key, spot) }
    }
    return focusRequester(spot.requester).onFocusChanged {
        spot.marked = it.hasFocus
        if (it.hasFocus) focus.onMarked(key)
    }
}

/** An arrow to the side leads to [target] of this group, and not to whatever happens to be at the same height. */
@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.enterFromSideAt(target: () -> FocusRequester?): Modifier = focusProperties {
    enter = { direction ->
        val side = direction == FocusDirection.Left || direction == FocusDirection.Right
        (if (side) target() else null) ?: FocusRequester.Default
    }
}

/** Runs when [value] really changes, and not when the screen only comes back. */
@Composable
fun OnRealChange(value: String, action: suspend () -> Unit) {
    var seen by rememberSaveable { mutableStateOf(value) }
    LaunchedEffect(value) {
        if (seen != value) {
            seen = value
            action()
        }
    }
}
