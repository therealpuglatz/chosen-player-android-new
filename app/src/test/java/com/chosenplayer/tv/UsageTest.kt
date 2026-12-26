package com.chosenplayer.tv

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.KeyEvent
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.storage.AppStorage
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowDialog
import java.io.File

class UsageTest : PlaybackBase() {
    private fun dialog(name: String) {
        run(400); val v = ShadowDialog.getLatestDialog().window!!.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); v.draw(Canvas(b))
        File(shotsFolder, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun back() { activity.get().onBackPressedDispatcher.onBackPressed(); run(100) }

    @Test fun backDeletingAndHiding() {
        // Back goes home first, and only from there out
        vm.setSection(MainSection.SETTINGS); run(200); back(); assertEquals(MainSection.HOME, vm.ui.value.section); assertFalse(vm.ui.value.showExitDialog)
        back(); assertTrue(vm.ui.value.showExitDialog); vm.dismissExitDialog()

        // Nothing is deleted without a question
        val profile = vm.ui.value.servers.single().profile
        vm.askToDeleteServer(profile); dialog("u-delete"); assertEquals(1, vm.ui.value.servers.size); vm.cancelDelete(); vm.confirmDelete(); assertEquals(1, vm.ui.value.servers.size)

        vm.setSection(MainSection.LIVE_TV); run(300)
        val gone = ch(2); vm.toggleHideChannel(gone); run(100)
        assertFalse(gone.uniqueKey in vm.getDisplayedLiveChannels().map { it.uniqueKey }); assertTrue(vm.ui.value.statusBanner, vm.ui.value.statusBanner.contains("Channel 2"))
        vm.unhideAllCategoriesAndChannels()

        for (large in listOf(false, true)) {
            vm.updatePlayerSettings { it.copy(largeText = large) }
            for (s in listOf(MainSection.HOME, MainSection.LIVE_TV, MainSection.EPG_GRID, MainSection.SETTINGS, MainSection.SERVERS, MainSection.RECORDINGS)) { vm.setSection(s); run(400); shoot("u-${if (large) "large-" else ""}${s.name.lowercase()}") }
        }
        vm.updatePlayerSettings { it.copy(largeText = false) }; run(100)
        vm.openManageGroupsDialog(); dialog("u-groups"); vm.closeManageGroupsDialog()
        vm.openChannelContextMenu(ch(1)); dialog("u-menu"); vm.closeChannelContextMenu()
        vm.openSetPinDialog(); dialog("u-pin"); vm.closePinDialog(); run(100)
        vm.confirmDelete(); vm.askToDeleteServer(profile); vm.confirmDelete(); assertTrue(vm.ui.value.servers.isEmpty()); assertNull(vm.ui.value.nowPlaying)
    }
}

class ArrowTest : PlaceBase() {
    /** The list marks its channel after a pause that is measured in real time, while the clock of the test runs faster. */
    private fun openList(arrow: Int, name: String) {
        key(arrow); val until = System.nanoTime() + 10_000_000_000L
        do { run(100); shoot(name) } while ((marked()?.width() ?: 1920) > 1000 && System.nanoTime() < until)
        assertTrue("$name: ${marked()}", marked()!!.width() < 1000)
    }

    @Test fun arrowsFollowTheScreenAndTimeDoesNot() {
        vm.playChannel(ch(1)); awaitPlaying("live"); run(300)
        openList(KeyEvent.KEYCODE_DPAD_RIGHT, "u-drawer-he")          // Hebrew: the list is on the right
        assertEquals("the list opened and the channel stayed", "Channel 1", vm.ui.value.playingChannel!!.name)
        key(KeyEvent.KEYCODE_DPAD_DOWN); run(200); key(KeyEvent.KEYCODE_DPAD_CENTER); run(400)
        assertEquals("chosen from the list", "Channel 2", vm.ui.value.playingChannel!!.name); run(300)
        key(KeyEvent.KEYCODE_DPAD_LEFT); run(300); assertEquals("the other arrow: previous channel", "Channel 1", vm.ui.value.playingChannel!!.name)
        vm.setLanguage("en"); run(400); openList(KeyEvent.KEYCODE_DPAD_LEFT, "u-drawer-en")
        key(KeyEvent.KEYCODE_DPAD_RIGHT); run(300); assertEquals("only closed the list", "Channel 1", vm.ui.value.playingChannel!!.name)
        vm.setLanguage("he")

        vm.playVod(movie(), startPositionMs = 1_200_000L); awaitPlaying("movie"); run(500)
        val before = pos; key(KeyEvent.KEYCODE_DPAD_RIGHT); awaitPlaying("after the arrow"); assertTrue("${pos - before}", pos - before in 14_000..25_000); run(300); shoot("u-movie-he")
    }

}

class EpisodeFromHomeTest : PlaybackBase() {
    @Test fun episodeContinuesFromHome() {
        val entry = WatchProgressEntry(mediaKey = "s|ep|x|1|2", serverId = "s", mediaType = "episode", itemId = "e", seriesId = "x", title = "Show", subtitle = "S01E02 · Second", positionMs = 900_000, durationMs = 3_600_000, seasonNumber = 1, episodeNumber = 2, streamUrl = "${server.base}/movie/e")
        vm.resumeFromEntry(entry); awaitPlaying("episode")
        assertTrue("$pos", pos in 890_000..915_000); assertTrue(vm.ui.value.nowPlaying is com.chosenplayer.tv.player.NowPlaying.Episode)
        vm.setFullscreen(false); vm.resumeFromEntry(entry.copy(serverId = "off")); assertTrue(vm.ui.value.statusBanner.contains("Show")); assertNull(vm.ui.value.nowPlaying)
    }
}
