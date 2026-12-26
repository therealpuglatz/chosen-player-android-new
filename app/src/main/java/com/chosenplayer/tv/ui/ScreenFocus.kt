package com.chosenplayer.tv.ui

import android.view.KeyEvent
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import com.chosenplayer.tv.MainSection
import kotlinx.coroutines.delay

private const val STEP_MS = 60L
private const val REVEAL_LAST_MS = 180L        // the place from before may be outside the shown part of a list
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
    private var lastKey = 0

    internal fun onKey(code: Int) {
        keyPressed = true
        lastKey = code
    }

    /**
     * When the marked item disappears the system may choose the first button of the menu. Nobody asked to go there,
     * so the mark goes back. Returns whether the menu was really asked for.
     */
    internal fun onMenuMarked(): Boolean {
        if (lastKey == KeyEvent.KEYCODE_DPAD_LEFT || lastKey == KeyEvent.KEYCODE_DPAD_RIGHT) return true
        again()
        return false
    }

    /** Scrolls to the place from before. */
    internal var reveal: (suspend (String) -> Unit)? = null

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

    /** The screen shows something else by purpose, and the place from before is not in it: begins like a new screen. */
    fun startOver() {
        last.remove(section)
        again()
    }

    internal val lastKeyHere: String? get() = last[section]

    internal fun startSettingsAt(key: String) { last[MainSection.SETTINGS] = key }

    internal fun again() { requests++ }

    /** For arrows that have to lead to a certain place. */
    fun requester(key: String): FocusRequester? = spots[key]?.requester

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
        var revealed = false
        while (waited < GIVE_UP_MS && !keyPressed) {
            val spot = find(waited)
            if (spot != null) {
                if (!spot.marked) runCatching { spot.requester.requestFocus() }
                if (spot.marked) return
            } else if (!revealed && waited >= REVEAL_LAST_MS) {
                revealed = true
                last[section]?.let { reveal?.invoke(it) }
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

/** For grids: with another width other items are shown, and the one from before may be outside. [indexOf] gives -1 when it is gone. */
@Composable
fun RevealLast(indexOf: (String) -> Int, scrollTo: suspend (Int) -> Unit) {
    val focus = LocalScreenFocus.current ?: return
    val currentIndexOf by rememberUpdatedState(indexOf)
    DisposableEffect(focus) {
        val reveal: suspend (String) -> Unit = { key -> currentIndexOf(key).let { if (it >= 0) scrollTo(it) } }
        focus.reveal = reveal
        onDispose { if (focus.reveal === reveal) focus.reveal = null }
    }
}

/** When the marked item of a row or grid is removed, the one that takes its place is marked. */
@Composable
fun MarkNeighborOfRemoved(keys: List<String>) {
    val focus = LocalScreenFocus.current ?: return
    val seen = remember { arrayOf(keys) }
    val neighbor = remember(keys) {
        // Asked here, while the removed item is still marked
        val at = seen[0].indexOf(focus.lastKeyHere)
        seen[0] = keys
        if (at >= 0 && keys.isNotEmpty() && focus.lastKeyHere !in keys) keys[at.coerceAtMost(keys.lastIndex)] else null
    }
    LaunchedEffect(neighbor) { if (neighbor != null) focus.jumpTo(neighbor) }
}

/** An arrow to the side leads to [target] of this group, and not to whatever happens to be at the same height. */
@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.enterFromSideAt(target: () -> FocusRequester?): Modifier = focusProperties {
    enter = { direction ->
        val side = direction == FocusDirection.Left || direction == FocusDirection.Right
        (if (side) target() else null) ?: FocusRequester.Default
    }
}

/** Up at the first item and down at the last one stay in the list, and do not jump to something beside it. */
@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.staysInList(first: Boolean, last: Boolean): Modifier = focusProperties {
    if (first) up = FocusRequester.Cancel
    if (last) down = FocusRequester.Cancel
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

/** The arrows go on out of a text field, also with remotes that the field takes for a keyboard. In a text left and right move the cursor. */
@Composable
fun Modifier.leaveWithArrows(text: String): Modifier {
    val focusManager = LocalFocusManager.current
    return onPreviewKeyEvent { event ->
        val direction = when (event.nativeKeyEvent.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> FocusDirection.Up
            KeyEvent.KEYCODE_DPAD_DOWN -> FocusDirection.Down
            KeyEvent.KEYCODE_DPAD_LEFT -> FocusDirection.Left.takeIf { text.isEmpty() }
            KeyEvent.KEYCODE_DPAD_RIGHT -> FocusDirection.Right.takeIf { text.isEmpty() }
            else -> null
        }
        direction != null && event.type == KeyEventType.KeyDown && focusManager.moveFocus(direction)
    }
}
