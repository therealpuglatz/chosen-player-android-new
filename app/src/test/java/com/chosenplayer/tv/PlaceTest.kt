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
    protected fun compose() = views(activity.get().window.decorView).first { it.javaClass.name.contains("AndroidComposeView") }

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
    protected fun open(section: MainSection, name: String = section.name) { vm.setSection(section); look(name); settle(name) }
    /** The screen looks for the place from before in real time, and the clock of the test runs faster than that. */
    private fun settle(name: String) {
        val from = System.nanoTime(); fun waited() = (System.nanoTime() - from) / 1_000_000
        fun isThere() = marked().let { it != null && it.right < 1792 }
        if (isThere()) return
        while (!isThere() && waited() < 1_200) { run(40); shoot("f-late") }
        note("$name was marked ${waited()}ms late: ${marked()}")
    }
}

class PlaceEveryScreenTest : PlaceBase() {
    init { ChosenApp.telegramForTests = FakeTelegram() } // with the entry of Telegram, like the real app
    @org.junit.After fun noTelegram() { ChosenApp.telegramForTests = null }

    @Test fun everyScreenOpensWithSomethingMarked() {
        run(300)
        vm._ui.value = vm.ui.value.let { s -> s.copy(favorites = setOf(ch(1).uniqueKey), recentChannelKeys = listOf(ch(2).uniqueKey), sportsOnlyWithEpg = false, vodItems = movies(3),
            seriesItems = listOf(SeriesItem("s", "x", "Show"))) }
        for (section in MainSection.entries) {
            open(section); val at = marked().inContent(section.name)
            // To the menu: at the button of this screen, and back to the same place
            if (section == MainSection.HOME || section == MainSection.LIVE_TV) continue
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
        fun name(): String? { key(KeyEvent.KEYCODE_DPAD_CENTER); run(200); return vm.ui.value.vodDetailsItem?.name.also { vm.closeVodDetails(); look("closed", 2) } }
        val movie = name(); assertNotNull(movie)
        // Also after another screen, and after the one where the menu is wide and fewer movies fit in a row
        open(MainSection.SETTINGS); assertTrue("the menu stays narrow", marked()!!.right > 1650); open(MainSection.VOD); marked().inContent("again"); assertEquals(movie, name())
        open(MainSection.HOME); open(MainSection.VOD); marked().inContent("after home"); assertEquals(movie, name())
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

class GuideHoursTest {
    private val half = 30 * 60_000L
    private val start = System.currentTimeMillis() / half * half
    private fun programs(vararg minutes: Int): List<EpgProgram> {
        var t = start
        return minutes.mapIndexed { i, m -> EpgProgram(t, t + m * 60_000L, "P$i").also { t = it.endUtcMs } }
    }

    @Test fun programsLieByTheirHours() {
        val list = programs(30, 5, 85, 120)
        val blocks = com.chosenplayer.tv.ui.guideBlocks(list + EpgProgram(start - 90_000_000L, start, "old"), start, 6 * half)
        assertEquals(listOf("P0", "P1", "P2", "P3"), blocks.map { it.program.title })
        assertEquals(listOf(0f, 30f, 35f, 120f), blocks.map { it.from * 180 }.map { Math.round(it).toFloat() }); assertEquals(1f, blocks.last().to)
        // One that lasts too long in the guide does not cover the next one
        val wrong = listOf(EpgProgram(start, start + 4 * half, "long"), EpgProgram(start + half, start + 2 * half, "next"), EpgProgram(start + half, start, "broken"))
        assertEquals(listOf(1f, 2f), com.chosenplayer.tv.ui.guideBlocks(wrong, start, 6 * half).map { Math.round(it.to * 6).toFloat() })
        for (ahead in listOf(1L, 90L, 180L, 200L, 600L)) { // the next program is always inside the three hours, and not at their very end
            val left = ahead - 60L * com.chosenplayer.tv.ui.hoursToShow(start + ahead * 60_000L, start); assertTrue("$ahead -> $left", left in -59L..120L)
        }
    }
}

class PlaceGuideTest : PlaceBase() {
    @Test fun arrowsMoveOnInTime() {
        run(300); val hour = 3_600_000L; val start = System.currentTimeMillis() / (hour / 2) * (hour / 2)
        val list = (0 until 5).map { EpgProgram(start + it * hour, start + (it + 1) * hour, "P$it") }
        for (i in 1..4) vm.epgEngine.setProviderPrograms("s", ch(i).id, list)
        vm._ui.value = vm.ui.value.copy(epgRevision = 1); open(MainSection.EPG_GRID)
        val channel = marked().inContent("channel"); assertTrue("at the first channel $channel", channel.right > 1700)
        press(left); val first = marked().inContent("first program"); assertTrue("$first", first.right <= channel.left + 12)
        press(left); val second = marked().inContent("second"); assertEquals("same length", first.width().toFloat(), second.width().toFloat(), 3f); assertTrue(second.right <= first.left)
        press(left); assertEquals(0, vm.ui.value.epgGridOffsetHours)
        press(left); look("guide-later"); assertTrue("the hours moved", vm.ui.value.epgGridOffsetHours in 1..3)
        val fourth = marked().inContent("fourth"); assertEquals(first.width().toFloat(), fourth.width().toFloat(), 3f)
        press(down); assertTrue(marked().inContent("next channel").top > fourth.top)
        press(right, 6); look("guide-menu"); assertTrue("the menu", marked()!!.right > 1792)
        press(left); marked().inContent("back in the guide")
    }
}

class PlaceMenuTest : PlaceBase() {
    init { ChosenApp.telegramForTests = FakeTelegram() } // with the entry of Telegram, like the real app
    @org.junit.After fun noTelegram() { ChosenApp.telegramForTests = null }

    @Test fun menuFitsAndSettingsHavePages() {
        open(MainSection.SETTINGS); val page = marked().inContent("page")
        press(right); val last = marked()!!; assertTrue("settings are the last entry and are seen: $last", last.right > 1792 && last.bottom <= 1080)
        press(left); assertEquals(page.top, marked().inContent("page again").top)
        press(up, 9); look("servers-page"); assertTrue(marked().inContent("first page").top < 60); assertEquals(page.right.toFloat(), marked()!!.right.toFloat(), 8f); press(left); look("servers-page"); marked().inContent("a button of the servers")
        press(right); assertEquals("back at the chosen page", true, marked().inContent("servers").top < 60)
        // The servers open directly, and the rest of the settings from there
        press(down, 4); vm.setSection(MainSection.HOME); look("home")
        open(MainSection.SERVERS); assertEquals("not the last page", MainSection.SERVERS, vm.ui.value.section); assertTrue(marked().inContent("servers directly").top < 60); press(down); run(200); assertEquals(MainSection.SETTINGS, vm.ui.value.section)
        // With a locked settings screen only the servers open
        vm.openSetPinDialog(); vm.submitPin("1234"); vm.toggleLockSettings(); open(MainSection.SERVERS); vm.lockNow(); look("locked")
        press(up, 9); press(down); run(200); assertEquals(MainSection.SERVERS, vm.ui.value.section); assertFalse(vm.ui.value.showPinDialog)
        key(KeyEvent.KEYCODE_DPAD_CENTER); run(200); assertTrue(vm.ui.value.showPinDialog); assertEquals(MainSection.SERVERS, vm.ui.value.section)
    }
}

class PlaceLiveButtonsTest : PlaceBase() {
    @Test fun buttonsOfTheLiveScreenAreReached() {
        open(MainSection.LIVE_TV); val channel = marked().inContent("channel")
        press(left); val button = marked().inContent("button"); assertTrue("above: $button", button.bottom < channel.top)
        press(down); assertEquals(channel.top, marked().inContent("channel again").top)
        press(right); val category = marked().inContent("category"); assertTrue("$category", category.left > channel.left)
        assertEquals("*", vm.ui.value.selectedCategoryId)
        vm.toggleLiveWideEpgMode(); look("classic"); assertFalse(vm.ui.value.liveWideEpgMode); marked().inContent("classic")
        vm.toggleSidebarPinned(); look("pinned"); val saved = com.chosenplayer.tv.storage.AppStorage(activity.get().application).loadSettings(); assertTrue(saved.liveAsList && saved.menuAlwaysOpen)
    }
}
