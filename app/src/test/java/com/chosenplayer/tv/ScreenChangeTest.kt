package com.chosenplayer.tv

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import com.chosenplayer.tv.player.ScreenRate
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.shadows.ShadowDisplayManager

class ScreenChangeTest : PlaybackBase() {
    private fun wanted() = activity.get().window.attributes.preferredDisplayModeId
    private fun display() = (activity.get().getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).getDisplay(Display.DEFAULT_DISPLAY)
    private fun mode(id: Int, width: Int, height: Int, hz: Float) =
        Display.Mode::class.java.getConstructor(Int::class.java, Int::class.java, Int::class.java, Float::class.java).newInstance(id, width, height, hz)
    /** The test videos have only sound, so the rate is put in the place where the measured one goes. */
    @Suppress("UNCHECKED_CAST") private fun video(fps: Float) {
        val field = vm.player.javaClass.getDeclaredField("_frameRate").apply { isAccessible = true }
        (field.get(vm.player) as MutableStateFlow<Float>).value = fps; run(200)
    }

    @org.junit.After fun usual() { ScreenRate.forbiddenForTests = null }

    @Test fun theTvFollowsTheVideoAndGoesBack() {
        assertTrue("the simulated TV forbids it", "forbid" in ScreenRate.note(activity.get())); ScreenRate.forbiddenForTests = false
        val now = display().mode; assertEquals(60, Math.round(now.refreshRate))
        assertTrue(ScreenRate.note(activity.get()), "only one" in ScreenRate.note(activity.get()))
        ShadowDisplayManager.setSupportedModes(Display.DEFAULT_DISPLAY, now, mode(77, now.physicalWidth, now.physicalHeight, 50f), mode(78, 640, 480, 50f))
        assertTrue(ScreenRate.note(activity.get()), "goes black" in ScreenRate.note(activity.get()))

        vm.playChannel(ch(1)); awaitPlaying("off by default"); video(50f); run(4_000); assertEquals(0, wanted())
        vm.updatePlayerSettings { it.copy(enableAfr = true) }; run(200)
        vm.playChannel(ch(2), goFullscreen = false); awaitPlaying("small"); video(50f); run(4_000); assertEquals("not beside the list", 0, wanted())
        vm.setFullscreen(true); run(500); assertTrue(vm.ui.value.screenNotice, "50" in vm.ui.value.screenNotice); shoot("f-screen-notice"); assertEquals("said first", 0, wanted())
        run(2_500); assertEquals(77, wanted()); assertEquals("", vm.ui.value.screenNotice)

        // The sound disappears for a moment together with the picture
        activity.get().sendBroadcast(android.content.Intent(android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY)); await("stopped", 3_000) { !vm.player.exoPlayer.playWhenReady }
        awaitPlaying("goes on by itself", 5_000)
        run(9_000); activity.get().sendBroadcast(android.content.Intent(android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY)); run(3_000); assertFalse("later it is a real reason to stop", vm.player.exoPlayer.playWhenReady)
        vm.player.togglePlayPause(); awaitPlaying("play")

        // Kept beside the list and until the next channel is measured
        vm.setFullscreen(false); run(500); assertEquals(77, wanted()); vm.playChannel(ch(3)); run(1_000); assertEquals(77, wanted())
        vm.setFullscreen(false); vm.setSection(MainSection.HOME); run(500); assertNull(vm.ui.value.nowPlaying); assertEquals("given back", 0, wanted())
        // A TV that did not do what was asked is not asked again on every channel
        vm.setSection(MainSection.LIVE_TV); vm.playChannel(ch(1)); awaitPlaying("refused"); video(50f); run(3_000); assertEquals(77, wanted())
        vm.playChannel(ch(2)); awaitPlaying("another"); video(50f); run(500); assertEquals("no second notice", "", vm.ui.value.screenNotice)
        vm.stopPlayback(); vm.setFullscreen(false); run(500); assertEquals(0, wanted())
        // Leaving before the change cancels it
        vm.setSection(MainSection.LIVE_TV); vm.playChannel(ch(1)); awaitPlaying("again"); video(50f); vm.setFullscreen(false); run(4_000); assertEquals(0, wanted()); assertEquals("", vm.ui.value.screenNotice)
    }
}

class ScreenRateSettingTest : PlaceBase() {
    @Test fun theSettingSaysWhatWillHappen() {
        ScreenRate.forbiddenForTests = false
        vm.updatePlayerSettings { it.copy(enableAfr = true) }; open(MainSection.SETTINGS); press(down, 2); look("afr-setting"); marked().inContent("playback page")
        ScreenRate.forbiddenForTests = null
    }
}

class ScreenChangeLeavingTest : PlaybackBase() {
    @Test fun leavingDuringTheChangeStaysQuiet() {
        vm.playVod(movie()); awaitPlaying("movie"); run(500); vm.player.onScreenChange()
        activity.get().sendBroadcast(android.content.Intent(android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY)); await("stopped", 900) { !vm.player.exoPlayer.playWhenReady }
        activity.pause().stop(); run(4_000); assertFalse(vm.player.exoPlayer.playWhenReady)
    }
}
