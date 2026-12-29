package com.chosenplayer.tv

import androidx.lifecycle.ViewModelProvider
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.player.NowPlaying
import com.chosenplayer.tv.storage.AppStorage
import com.chosenplayer.tv.ui.theme.AppThemePreset
import com.chosenplayer.tv.ui.theme.activeThemePreset
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private const val MINUTE = 60_000L

/** An Xtream server with an archive, and an app that is closed and opened again. */
abstract class ArchivePlaceBase : PlaybackBase() {
    protected val storage get() = AppStorage(RuntimeEnvironment.getApplication())
    protected val place get() = storage.loadArchivePlace()
    protected val now get() = vm.ui.value.nowPlaying
    // On a whole minute: the links do not know seconds
    protected val program = (System.currentTimeMillis() / MINUTE * MINUTE - 5 * 60 * MINUTE).let { EpgProgram(it, it + 60 * MINUTE, "Evening News") }

    protected fun openServer() {
        server.bodies = linkedMapOf(
            "/player_api.php?username=u&password=p&action=get_live_streams" to
                (1..3).joinToString(",", "[", "]") { """{"stream_id":$it,"name":"Channel $it","category_id":"1","tv_archive":1,"tv_archive_duration":3}""" },
            "/player_api.php?username=u&password=p&action=get_live_categories" to """[{"category_id":"1","category_name":"News"}]""",
            "/player_api.php?username=u&password=p&action=" to "[]",
            "/player_api.php" to """{"user_info":{"auth":1,"status":"Active"},"server_info":{}}"""
        )
        vm.stopPlayback()
        storage.saveServers(listOf(ServerProfile(id = "x", name = "Test", type = SourceType.XTREAM, url = server.base, username = "u", protectedPassword = com.chosenplayer.tv.storage.SecretStore.protect("p"))))
        storage.saveSettings(storage.loadSettings().copy(lastServerId = "x"))
        reopen()
        assertTrue("the first channel opens by itself: $now", now is NowPlaying.Live)
    }
    protected fun close() { activity.pause().stop().destroy(); run(300) }
    protected fun reopen() {
        close()
        activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        vm = ViewModelProvider(activity.get())[AppViewModel::class.java]
        await("connected") { vm.ui.value.servers.single().connected }; run(300)
        assertNull("nothing plays under the opening screen", now)
        vm.dismissSplash(); run(100)
    }
    protected fun watched() = (now as NowPlaying.Catchup).let { it.channel.name to it.program.title }
}

class ArchivePlaceTest : ArchivePlaceBase() {
    @Test fun theAppOpensWhereTheProgramWasStopped() {
        openServer(); vm.playChannel(ch(1)); awaitPlaying("live")
        vm.playCatchupProgram(ch(2), program); awaitPlaying("archive"); vm.player.seekBy(20 * MINUTE); awaitPlaying("after the jump"); run(6_000)
        val stopped = pos
        vm.onBack(); run(200); assertNull(now); assertFalse(vm.ui.value.isFullscreen)
        assertTrue("$stopped $place", place.positionMs in stopped - 1_000..stopped + 1_000)

        reopen(); awaitPlaying("goes on"); shoot("archive-resumed")
        assertEquals("Channel 2" to "Evening News", watched()); assertTrue(vm.ui.value.isFullscreen)
        note("stopped at ${stopped / 1000}s, opened at ${pos / 1000}s, banner=${vm.ui.value.statusBanner}")
        assertTrue("$stopped $pos", pos in stopped - 3_000..stopped + 5_000)

        // Closed without stopping it first, for example with the Home button and then by the system
        run(8_000); val left = pos; reopen(); awaitPlaying("goes on again")
        assertTrue("$left $pos", pos in left - 6_000..left + 5_000)

        // A channel that was watched later is what opens, as before
        vm.onBack(); vm.playChannel(ch(3)); awaitPlaying("live 3"); assertEquals(ArchivePlace(), place)
        reopen(); awaitPlaying("live opens"); assertEquals("Channel 3", vm.ui.value.playingChannel?.name)
    }
}

class ArchiveWithoutJumpsTest : ArchivePlaceBase() {
    private fun start(minutes: Int) = SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(program.startUtcMs + minutes * MINUTE))

    @Test fun theLinkItselfBeginsLater() {
        openServer(); server.archiveSeeks = false
        storage.saveArchivePlace(ArchivePlace("x", "2", program, 20 * MINUTE + 30_000))
        reopen(); await("a link that begins later") { (now as? NowPlaying.Catchup)?.skippedMs == 20 * MINUTE }; awaitPlaying("goes on")
        val links = server.hits.map { it.path }.filter { it.startsWith("/timeshift") }
        note("links: $links"); assertTrue(links.last(), links.last().contains("/40/${start(20)}/2.ts"))
        run(80_000); vm.onBack(); run(200); val first = place.positionMs
        assertTrue("$first", first in 20 * MINUTE + 30_000..22 * MINUTE)
        reopen(); await("later again") { (now as? NowPlaying.Catchup)?.skippedMs == first / MINUTE * MINUTE }; awaitPlaying("goes on again")
        assertEquals(first / MINUTE, (now as NowPlaying.Catchup).skippedMs / MINUTE)
    }
}

class ArchivePlaceLimitsTest : ArchivePlaceBase() {
    private fun opens(what: String, saved: ArchivePlace, channel: String) {
        storage.saveArchivePlace(saved); reopen(); assertEquals(what, channel, vm.ui.value.playingChannel?.name)
    }
    @Test fun whenTheLastChannelOpensInstead() {
        openServer(); vm.playChannel(ch(3)); awaitPlaying("live")
        opens("older than the archive", ArchivePlace("x", "2", program.copy(startUtcMs = program.startUtcMs - 80 * 60 * MINUTE, endUtcMs = program.endUtcMs - 80 * 60 * MINUTE), MINUTE), "Channel 3")
        opens("of another server", ArchivePlace("y", "2", program, MINUTE), "Channel 3")
        opens("a channel that is gone", ArchivePlace("x", "77", program, MINUTE), "Channel 3")

        // Watched to the end
        vm.playCatchupProgram(ch(2), program, 58 * MINUTE + 30_000); awaitPlaying("near the end"); run(6_000); assertEquals("x", place.serverId)
        await("the end", 200_000) { place == ArchivePlace() }
        reopen(); assertEquals("Channel 3", vm.ui.value.playingChannel?.name)

        // A program that does not open leaves the one that was really watched
        vm.playCatchupProgram(ch(2), program, 10 * MINUTE); awaitPlaying("watched"); run(6_000); vm.onBack(); val kept = place
        server.code = server.hits.last { it.path.startsWith("/timeshift") }.path.let { mapOf(it.replace("/2.ts", "/1.ts") to 404, it.replace("/2.ts", "/1.m3u8") to 404) }; vm.playCatchupProgram(ch(1), program.copy(title = "Other")); await("error") { pState.errorMessage != null }; run(6_000); vm.onBack(); run(200)
        assertEquals(kept, place); server.code = emptyMap()

        // A locked channel does not open by itself, and the app does not start with a question
        storage.saveSettings(storage.loadSettings().copy(parentalPin = "1234", lockedChannels = setOf("x|2")))
        reopen(); run(500); assertNull(now); assertFalse(vm.ui.value.showPinDialog); assertEquals("Channel 2", vm.ui.value.selectedChannel?.name)
    }
}

class DefaultThemeTest : PlaceBase() {
    @Test fun obsidianUnlessAnotherWasChosen() {
        val storage = AppStorage(RuntimeEnvironment.getApplication())
        assertEquals("Obsidian (Deep Dark)", AppThemePreset.OBSIDIAN.titleEn)
        assertEquals("obsidian", vm.ui.value.themeId); assertEquals(AppThemePreset.OBSIDIAN, activeThemePreset)
        fun saved(text: String) = storage.dataDir.resolve("settings.json").writeText(text).let { storage.loadSettings().themeId }
        assertEquals("the default of older versions", "obsidian", saved("""{"language":"he","themeId":"coronation"}"""))
        assertEquals("lakers", saved("""{"language":"he","themeId":"lakers"}"""))
        vm.setTheme("coronation"); assertEquals("coronation", storage.loadSettings().themeId); assertEquals(AppThemePreset.CORONATION, activeThemePreset)
        vm.setTheme("obsidian"); vm.setFullscreen(false); open(MainSection.SETTINGS); press(down); press(android.view.KeyEvent.KEYCODE_DPAD_CENTER); look("theme-settings")
    }
}
