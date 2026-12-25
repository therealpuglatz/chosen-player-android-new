package com.chosenplayer.tv

import android.view.KeyEvent
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.player.ChosenExoPlayer
import com.chosenplayer.tv.player.NowPlaying
import com.chosenplayer.tv.sources.SourceProvider
import com.chosenplayer.tv.sources.XtreamProvider
import com.chosenplayer.tv.storage.AppStorage
import com.chosenplayer.tv.ui.playerNote
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** The code 458: the provider refuses, mostly because the subscription is used elsewhere. */
class RefusedLiveTest : PlaybackBase() {
    private fun hits(path: String) = server.count(path)
    @Test fun asksSlowlyAndExplains() {
        server.code = mapOf("/live/2" to 458)
        vm.playChannel(ch(2)); await("first refusal") { hits("/live/2") >= 1 }
        run(1_000); assertEquals("not at once again", 1, hits("/live/2")); assertFalse("a short refusal is not announced", pState.isRefused)
        await("told", 15_000) { pState.isRefused }; assertNull(pState.errorMessage); assertTrue(pState.isBuffering)
        vm._ui.value = vm.ui.value.copy(servers = vm.ui.value.servers.map { it.copy(account = AccountInfo("Active", 1, 1)) })
        run(300); shoot("w-refused-waiting"); run(12_000); val early = hits("/live/2"); note("requests in the first 20s: $early"); assertTrue("$early", early in 2..5)
        server.code = emptyMap(); awaitPlaying("free again", 30_000); assertFalse(pState.isRefused); assertNull(pState.errorMessage)

        // The same while something plays: the server still counts the connection that was cut
        run(9_000); server.code = mapOf("/live/2" to 458); server.cut(); val before = hits("/live/2")
        await("refused later", 250_000) { hits("/live/2") > before + 1 }; run(3_000); assertNull(pState.errorMessage)
        server.code = emptyMap(); awaitPlaying("again", 45_000)
    }
}

class RefusedGiveUpTest : PlaybackBase() {
    @Test fun stopsAfterAWhileAndOkTriesAgain() {
        server.code = mapOf("/movie/m" to 458)
        vm.playVod(movie(), startPositionMs = 1_500_000L)
        val t = await("gives up", 200_000) { pState.errorMessage != null }
        note("gave up after ${t / 1000}s with ${server.count("/movie/m")} requests"); assertEquals(ChosenExoPlayer.SERVER_REFUSED, pState.errorMessage)
        assertTrue("$t", t in 80_000..130_000); assertTrue("${server.count("/movie/m")}", server.count("/movie/m") <= 10)
        run(300); shoot("w-refused-end"); val n = server.count("/movie/m"); run(40_000); assertEquals(n, server.count("/movie/m"))
        server.code = emptyMap(); key(KeyEvent.KEYCODE_DPAD_CENTER); awaitPlaying("after OK"); assertTrue("$pos", pos in 1_490_000..1_520_000)
        // Leaving stops the attempts
        vm.setFullscreen(false); server.code = mapOf("/movie/m" to 458); vm.playVod(movie()); run(9_000); vm.setFullscreen(false)
        val left = server.count("/movie/m"); run(40_000); assertEquals(left, server.count("/movie/m"))
    }
}

class AccountTest : PlaybackBase() {
    @Test fun readsTheConnectionsOfTheSubscription() {
        fun read(user: String) = runBlocking { server.bodies = mapOf("/player_api.php" to user); XtreamProvider("x", server.base, "u", "p").readAccount() }
        assertEquals(AccountInfo("Active", 1, 2), read("""{"user_info":{"status":"Active","active_cons":"1","max_connections":"2"}}"""))
        assertEquals(AccountInfo("Expired", 0, 1), read("""{"user_info":{"status":"Expired","active_cons":0,"max_connections":1}}"""))
        assertEquals(AccountInfo("Active", null, null), read("""{"user_info":{"status":"Active","active_cons":"3","max_connections":null}}"""))
        assertNull(read("{}"))
        val refused = com.chosenplayer.tv.player.PlayerUiState(errorMessage = ChosenExoPlayer.SERVER_REFUSED)
        assertEquals("השרת מסרב לנגן (458)\nכנראה המנוי בשימוש במכשיר אחר\nחיבורים תפוסים: 1 מתוך 1", playerNote(refused, AccountInfo("Active", 1, 1), "he"))
        assertEquals("The server refuses to play (458)\nThe subscription is probably in use on another device", playerNote(refused, null, "en"))
        assertFalse(playerNote(refused, AccountInfo("Expired", 0, 1), "en")!!.contains("another device")); assertFalse(playerNote(refused, AccountInfo("Active", 0, 1), "en")!!.contains("another device"))
        // Through the app: the numbers arrive while it waits
        server.bodies = mapOf("/player_api.php" to """{"user_info":{"status":"Active","active_cons":"1","max_connections":"1"}}"""); server.code = mapOf("/live/2" to 458)
        vm.providers["s"] = object : SourceProvider by vm.providers["s"]!! { override suspend fun readAccount() = XtreamProvider("x", server.base, "u", "p").readAccount() }
        vm.playChannel(ch(2)); await("numbers", 10_000) { vm.ui.value.playingAccount?.maxConnections == 1 }
        vm.setFullscreen(false); vm.setSection(MainSection.SERVERS); run(500); shoot("w-servers"); run(200); shoot("w-servers")
    }
}

class WatchlistTest : PlaceBase() {
    private val show = SeriesItem("s", "x", "My Show")
    private fun ep(season: Int, n: Int) = EpisodeItem("s", "x", season, episodeNumber = n, id = "$season$n", title = "Part $n", streamUrl = "${server.base}/movie/e$season$n")
    private val list get() = vm.getWatchlist()
    private val ok = KeyEvent.KEYCODE_DPAD_CENTER

    @Test fun seriesStaysAndGoesOn() {
        vm.providers["s"] = object : SourceProvider by vm.providers["s"]!! {
            override suspend fun getSeasons(series: SeriesItem) = listOf(SeasonItem("2", 2, "Season 2", preloadedEpisodes = listOf(ep(2, 1))), SeasonItem("1", 1, "Season 1"))
            override suspend fun getEpisodes(series: SeriesItem, season: SeasonItem) = listOf(ep(1, 2), ep(1, 1))
            override suspend fun resolveEpisodeUrl(episode: EpisodeItem) = episode.streamUrl to emptyMap<String, String>()
        }
        run(300); vm._ui.value = vm.ui.value.copy(seriesItems = listOf(show), vodItems = movies(3)); open(MainSection.SERIES)
        // Stopped in the middle, then the radio, then back
        vm.playEpisode(show, ep(1, 1), startPositionMs = 1_000_000L); awaitPlaying("episode"); run(12_000); vm.setFullscreen(false)
        assertEquals("My Show", list.single().title); vm.openWatchlistSeries(list.single()); awaitPlaying("goes on"); assertTrue("$pos", pos > 1_005_000); run(6_000); vm.setFullscreen(false)
        vm.setSection(MainSection.RADIO); vm.playRadioStation(ch(6)); awaitPlaying("radio"); step = 100L; run(600_000); step = 20L
        vm._ui.value = vm.ui.value.copy(seriesSearchQuery = "something else", vodSearchQuery = "something else")
        open(MainSection.SERIES); vm.toggleSeriesWatchlistMode(); look("w-list-series"); assertEquals("", vm.ui.value.seriesSearchQuery); marked().inContent("series list")
        open(MainSection.VOD); vm.toggleVodWatchlistMode(); look("w-list-movies"); assertEquals("", vm.ui.value.vodSearchQuery); assertTrue(vm.ui.value.vodWatchlistOnly); marked().inContent("movies list")
        assertEquals("the same list in both", "My Show", list.single().title)

        // Watched to the end: it stays, and leads to the next one
        vm.playEpisode(show, ep(1, 1), startPositionMs = 3_400_000L); awaitPlaying("end"); run(12_000); vm.setFullscreen(false)
        val done = vm.watchProgressOf(list.single())!!; assertTrue("${done.progressFraction}", done.isFinishedEpisode); assertTrue("s|ep|x|1|1" in vm.ui.value.watchedEpisodes)
        look("w-list-finished", 12); marked().inContent("the finished episode"); key(ok); run(300)
        assertEquals(2, vm.ui.value.watchMenu!!.nextEpisode!!.episodeNumber); shootDialog("w-menu-finished")
        vm.playNextEpisode(); awaitPlaying("next"); assertEquals(ep(1, 2), (vm.ui.value.nowPlaying as NowPlaying.Episode).episode); assertTrue("from the start $pos", pos < 5_000)
        run(300); key(ok); run(400); shoot("w-clock"); await("watched a little") { pos > 11_000 }; vm.setFullscreen(false)
        assertEquals("only the last place is kept", 1, vm.ui.value.watchProgress.size); assertEquals(2, vm.watchProgressOf(list.single())!!.episodeNumber)
        // A finished episode that is chosen again starts from the beginning
        vm.playEpisode(show, ep(1, 2), 3_400_000L); awaitPlaying("end of 2"); run(6_000); vm.setFullscreen(false); assertTrue(vm.watchProgressOf(list.single())!!.isFinishedEpisode)
        vm.playEpisode(show, ep(1, 2)); awaitPlaying("again"); assertTrue("$pos", pos < 5_000); vm.player.seekBy(3_400_000L); awaitPlaying("end of 2 again"); run(6_000); vm.setFullscreen(false)
        // The next season, and pressing before the answer arrived
        vm.openWatchMenu(list.single()); vm.playNextEpisode(); awaitPlaying("season 2"); assertEquals(ep(2, 1), (vm.ui.value.nowPlaying as NowPlaying.Episode).episode)
        vm.player.seekBy(3_400_000L); awaitPlaying("end of all"); run(6_000); vm.setFullscreen(false)
        vm.openWatchMenu(list.single()); run(300); assertEquals("This is the last episode", vm.ui.value.watchMenu!!.nextNote); shootDialog("w-menu-last"); vm.closeWatchMenu()

        // Home: removing a place, with a long press
        vm.playEpisode(show, ep(1, 1), 1_000_000L); awaitPlaying("middle"); run(12_000); vm.setFullscreen(false); vm.toggleWatchlistSeries(show)
        vm.playVod(movie(), 900_000L); awaitPlaying("a movie"); run(12_000); vm.setFullscreen(false)
        open(MainSection.HOME, "w-home"); press(down); val card = marked().inContent("continue"); assertTrue("$card", card.height() > 250)
        hold(ok); assertEquals("Movie m", vm.ui.value.watchMenu!!.title); run(300); shootDialog("w-menu-home"); assertNull("the release of the long press does nothing", vm.ui.value.nowPlaying); assertNotNull(vm.ui.value.watchMenu)
        vm.removeFromMenu(); look("w-home-removed"); assertFalse("s|vod|m" in vm.ui.value.watchProgress); val beside = marked().inContent("after removing"); assertEquals("the one that took its place", card.top.toFloat(), beside.top.toFloat(), 6f); assertTrue("$beside", beside.height() > 250)
        // The watch list: the bookmark and all the places of the series
        open(MainSection.SERIES); assertTrue("the list stays open", vm.ui.value.seriesWatchlistOnly); assertEquals(1, list.size); vm.openWatchMenu(list.single()); vm.removeFromMenu(); look("w-list-empty", 12); assertTrue(list.isEmpty()); marked().inContent("empty list")
        val saved = AppStorage(activity.get().application); assertTrue(saved.loadWatchlist().isEmpty() && saved.loadWatchProgress().isEmpty()); assertTrue("what was watched stays", saved.loadWatchedEpisodes().size == 3)
    }

    private fun shootDialog(name: String) { run(200); val v = org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView
        val b = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888); v.draw(android.graphics.Canvas(b)); java.io.File(shotsFolder, "$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } }
    private fun hold(code: Int) {
        val at = clock
        for (i in 0..8) { activity.get().dispatchKeyEvent(KeyEvent(at, clock, KeyEvent.ACTION_DOWN, code, i)); run(100) }
        // From here the window of the dialog gets the keys
        val target = org.robolectric.shadows.ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }
        val release = KeyEvent(at, clock, KeyEvent.ACTION_UP, code, 0); if (target != null) target.dispatchKeyEvent(release) else activity.get().dispatchKeyEvent(release); run(200)
    }
}

class PlaceMenuRoundTest : PlaceBase() {
    @Test fun menuGoesRound() {
        open(MainSection.HOME); repeat(6) { if (marked()!!.right < 1792) press(right) }
        val home = marked()!!; assertTrue("$home", home.right > 1792)
        press(up); val settings = marked()!!; assertTrue("up from the first: $settings", settings.top > home.top + 500 && settings.right > 1792 && settings.bottom <= 1080); shoot("w-menu-round")
        press(down); assertEquals("down from the last", home, marked())
        press(down); assertTrue(marked()!!.top in home.top + 20..home.top + 200); press(up); assertEquals(home, marked())
        // The same in the narrow menu
        open(MainSection.SETTINGS); press(right); val last = marked()!!; press(down); assertTrue("${marked()}", marked()!!.top < last.top - 500 && marked()!!.right > 1792); press(up); assertEquals(last, marked())
    }
}
