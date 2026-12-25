package com.chosenplayer.tv

import android.graphics.Rect
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import com.chosenplayer.tv.model.*
import org.junit.Assert.*
import org.junit.Test

/** What is marked with the remote when a screen opens, and after coming back to it. Hebrew, so the menu is on the right. */
abstract class PlaceBase : PlaybackBase() {
    private fun views(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } } ?: emptyList())
    private fun compose() = views(activity.get().window.decorView).first { it.javaClass.name.contains("AndroidComposeView") }

    protected fun marked(): Rect? {
        val r = compose().let { it.javaClass.getMethod("getFocusOwner").invoke(it) }.let { o -> o.javaClass.methods.first { it.name == "getFocusRect" }.invoke(o) } ?: return null
        fun side(n: String) = (r.javaClass.getMethod(n).invoke(r) as Float).toInt()
        return Rect(side("getLeft"), side("getTop"), side("getRight"), side("getBottom"))
    }
    /** The simulator arranges the screen only when it is drawn. */
    protected fun look(name: String, times: Int = 4) = repeat(times) { run(300); shoot("f-$name") }
    protected fun press(code: Int, times: Int = 1) = repeat(times) { key(code); run(150); shoot("f-key") }
    protected fun Rect?.inContent(what: String): Rect { assertNotNull("$what: nothing is marked", this); assertTrue("$what: $this", this!!.right < 1792); return this }

    protected val up = KeyEvent.KEYCODE_DPAD_UP; protected val down = KeyEvent.KEYCODE_DPAD_DOWN
    protected val left = KeyEvent.KEYCODE_DPAD_LEFT; protected val right = KeyEvent.KEYCODE_DPAD_RIGHT

    protected fun movies(n: Int) = (0 until n).map { VodItem("s", "m$it", "Movie $it", categoryId = "v", streamUrl = "${server.base}/movie/$it") }
    protected fun open(section: MainSection, name: String = section.name) { vm.setSection(section); look(name) }
}

class PlaceEveryScreenTest : PlaceBase() {
    @Test fun everyScreenOpensWithSomethingMarked() {
        run(300)
        vm._ui.value = vm.ui.value.let { s -> s.copy(favorites = setOf(ch(1).uniqueKey), recentChannelKeys = listOf(ch(2).uniqueKey), sportsOnlyWithEpg = false, vodItems = movies(3),
            seriesItems = listOf(SeriesItem("s", "x", "Show"))) }
        for (section in MainSection.entries) {
            open(section); val at = marked().inContent(section.name)
            // To the menu: at the button of this screen, and back to the same place
            if (section == MainSection.HOME || section == MainSection.LIVE_TV || section == MainSection.SEARCH) continue // a text field keeps the arrows of the simulator
            repeat(8) { if (marked()!!.right < 1792) press(right) }
            val menu = marked()!!; assertTrue("$section menu: $menu", menu.right > 1792)
            assertEquals(section, vm.ui.value.section)
            press(left); look(section.name); assertEquals("$section", at.top, marked().inContent("$section again").top)
        }
        // The marked item disappears
        open(MainSection.HISTORY); vm._ui.value = vm.ui.value.copy(recentChannelKeys = emptyList()); look("gone"); marked().inContent("after removing")
    }
}

class PlaceMovieTest : PlaceBase() {
    @Test fun movieReturnsToItsPlace() {
        run(300); vm._ui.value = vm.ui.value.copy(vodItems = movies(60)); open(MainSection.VOD)
        press(down, 5); val before = marked().inContent("movie"); look("movie-before")
        vm.playVod(movies(60)[25]); awaitPlaying("movie"); run(300)
        assertNull("the list is not there in full screen", vm.ui.value.vodDetailsItem); vm.onBack(); look("movie-after"); assertEquals(before, marked())
        // Also after another screen
        open(MainSection.SETTINGS); open(MainSection.VOD); assertEquals(before.top, marked().inContent("again").top)
        vm._ui.value = vm.ui.value.copy(vodItems = movies(9), vodCategoryId = "other"); look("movie-other"); marked().inContent("another category")
    }
}

class PlaceLiveTest : PlaceBase() {
    @Test fun liveReturnsToTheChannelThatPlayed() {
        vm.playChannel(ch(1)); awaitPlaying("live"); run(300)
        vm.playChannel(ch(3)); awaitPlaying("next"); run(300); vm.setFullscreen(false); look("live")
        val at = marked().inContent("channel"); assertEquals("Channel 3", vm.ui.value.selectedChannel!!.name)
        press(down); assertEquals("Sport 5", ch(5).name); assertEquals("Channel 4", vm.ui.value.selectedChannel!!.name); assertTrue(marked()!!.top > at.top)
        // Leaving and coming in again
        open(MainSection.SETTINGS); vm.setSection(MainSection.LIVE_TV); look("live-again"); assertEquals("Channel 4", vm.ui.value.selectedChannel!!.name); marked().inContent("channel again")
    }
}
