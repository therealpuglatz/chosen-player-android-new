package com.chosenplayer.tv

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.KeyEvent
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.model.AppSettings
import com.chosenplayer.tv.storage.AppStorage
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowDialog
import java.io.File

private const val RED = KeyEvent.KEYCODE_PROG_RED
private const val GREEN = KeyEvent.KEYCODE_PROG_GREEN
private const val BLUE = KeyEvent.KEYCODE_PROG_BLUE
private const val OK = KeyEvent.KEYCODE_DPAD_CENTER

class RemoteButtonsWatchingTest : PlaceBase() {
    private fun program(code: Int, action: RemoteAction) = vm.programButton("$code", action)
    private val playing get() = vm.ui.value.playingChannel?.name

    @Test fun programmedButtonsWorkWhileWatching() {
        program(RED, RemoteAction.PREVIOUS_CHANNEL); program(KeyEvent.KEYCODE_5, RemoteAction.TOGGLE_FAVORITE); program(BLUE, RemoteAction.MINUTE_FORWARD)
        assertEquals("saved", "previous_channel", AppStorage(activity.get().application).loadSettings().remoteButtons["$RED"])
        vm.playChannel(ch(1)); awaitPlaying("first"); vm.playChannel(ch(2)); awaitPlaying("second")
        key(RED); run(200); assertEquals("Channel 1", playing)
        key(KeyEvent.KEYCODE_5); run(2_000); assertEquals(setOf(ch(1).uniqueKey), vm.ui.value.favorites); assertEquals("not a channel number", "Channel 1", playing)
        assertTrue(vm.ui.value.screenNotice, "Channel 1" in vm.ui.value.screenNotice); run(1_500); assertEquals("", vm.ui.value.screenNotice)
        key(BLUE); run(100); assertTrue("says that it does not fit", vm.ui.value.screenNotice.isNotEmpty())
        // A button that was given nothing to do, and one that is not programmed
        key(GREEN); assertEquals("Channel 1", playing); vm.programButton("$RED", null); key(RED); run(200); assertEquals("Channel 1", playing)

        // A long press on OK, when it is released
        val at = clock
        for (i in 0..6) { activity.get().dispatchKeyEvent(KeyEvent(at, clock, KeyEvent.ACTION_DOWN, OK, i)); run(100) }
        assertNull(vm.ui.value.contextMenuChannel)
        activity.get().dispatchKeyEvent(KeyEvent(at, clock, KeyEvent.ACTION_UP, OK, 0)); run(300)
        assertEquals("Channel 1", vm.ui.value.contextMenuChannel?.name); vm.closeChannelContextMenu(); run(300)

        vm.playVod(movie(), startPositionMs = 1_200_000L); awaitPlaying("movie"); run(500)
        val before = pos; key(BLUE); awaitPlaying("after the jump"); assertTrue("${pos - before}", pos - before in 55_000..75_000)

        // By its name, without programming
        key(KeyEvent.KEYCODE_GUIDE); look("guide"); assertEquals(MainSection.EPG_GRID, vm.ui.value.section); assertFalse(vm.ui.value.isFullscreen)
        val kept = vm.ui.value.favorites; key(KeyEvent.KEYCODE_5); run(200); assertEquals("digits are for writing here", kept, vm.ui.value.favorites)
    }
}

class RemoteButtonsPageTest : PlaceBase() {
    private fun window() = ShadowDialog.getLatestDialog().window!!
    private fun shootDialog(name: String) {
        run(300); val v = window().decorView; val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b)); File(shotsFolder, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun hit(code: Int) { for (a in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) window().decorView.dispatchKeyEvent(KeyEvent(a, code)); run(200); shootDialog("f-key") }

    @Test fun aButtonIsPressedAndThenItsWorkIsChosen() {
        open(MainSection.SETTINGS); press(up, 9); press(down, 3); look("remote-page"); press(left)
        if (marked()!!.width() > 1000) press(up)
        assertTrue("the button that adds: ${marked()}", marked().inContent("add").width() < 1000)
        key(OK); shootDialog("remote-wait")
        hit(up); shootDialog("remote-refused"); assertTrue("still waiting", ShadowDialog.getLatestDialog().isShowing)
        hit(GREEN); shootDialog("remote-actions"); hit(down); hit(OK); run(300)
        assertEquals(mapOf("$GREEN" to RemoteAction.entries[1].id), vm.ui.value.appSettings.remoteButtons)
        look("remote-programmed"); assertFalse(ShadowDialog.getLatestDialog().isShowing)
    }
}

@RunWith(RobolectricTestRunner::class)
class RemoteButtonNamesTest {
    private fun press(code: Int, scan: Int = 0) = KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, code, 0, 0, 0, scan)

    @Test fun whichButtonsCanBeProgrammed() {
        for (code in listOf(KeyEvent.KEYCODE_DPAD_UP, OK, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_POWER)) assertNull("$code", RemoteButtons.idOf(press(code)))
        assertEquals("$RED", RemoteButtons.idOf(press(RED)))
        assertEquals("a button without a code", "scan:240", RemoteButtons.idOf(press(KeyEvent.KEYCODE_UNKNOWN, 240))); assertNull(RemoteButtons.idOf(press(KeyEvent.KEYCODE_UNKNOWN)))
        assertEquals("כפתור אדום", RemoteButtons.nameOf("$RED", "he")); assertEquals("Button 7", RemoteButtons.nameOf("${KeyEvent.KEYCODE_7}", "en")); assertEquals("Button 240", RemoteButtons.nameOf("scan:240", "en"))
    }

    @Test fun actionsAreSavedByTheirIds() {
        assertEquals(RemoteAction.entries.size, RemoteAction.entries.map { it.id }.distinct().size)
        for (action in RemoteAction.entries) { assertEquals(action, RemoteAction.of(action.id)); assertNotEquals("in Hebrew", action.title, Loc.t(action.title, "he")) }
        // What the settings of older versions hold
        for (old in listOf("previous_channel", "epg_info", "pip")) assertNotNull(old, RemoteAction.of(old))
        val guide = "${KeyEvent.KEYCODE_GUIDE}"
        assertEquals(RemoteAction.GUIDE, RemoteButtons.actionOf(guide, AppSettings())); assertEquals("also nothing can be chosen", RemoteAction.NOTHING, RemoteButtons.actionOf(guide, AppSettings(remoteButtons = mapOf(guide to "nothing"))))
        assertNull(RemoteButtons.actionOf("$RED", AppSettings()))
    }
}
