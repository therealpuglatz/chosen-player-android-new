package com.chosenplayer.tv

import android.view.KeyEvent
import android.view.View
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.sources.M3uArchive
import com.chosenplayer.tv.sources.M3uArchiveRule
import com.chosenplayer.tv.sources.XtreamProvider
import com.chosenplayer.tv.ui.noChannelsText
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

// What a viewer of 2.31 asked for: an archive that opens, no keyboard by mistake, favorites near the channels and a true count

class M3uArchiveLinkTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val start = 1_798_754_400_000L // 2026-12-31 22:00 UTC
    private val end = start + 3_600_000L
    private val now = start + 7_200_000L
    private fun link(stream: String, type: String, source: String = "") = M3uArchive.link(stream, M3uArchiveRule(type, source), start, end, now, utc)

    @Test fun everyWayOfTheLists() {
        val s = start / 1000; val e = end / 1000; val n = now / 1000
        assertEquals("http://a/1.m3u8?utc=$s&lutc=$n", link("http://a/1.m3u8", "shift"))
        assertEquals("http://a/1?token=x&utc=$s&lutc=$n", link("http://a/1?token=x", ""))
        assertEquals("http://a/1?from=$s&to=$e", link("http://a/1", "append", "?from={utc}&to={utcend}"))
        assertEquals("http://b/$s/60/$n", link("http://a/1", "default", "http://b/\${start}/{duration:60}/\${timestamp}"))
        assertEquals("http://b/2026-12-31/22-00-00/120", link("http://a/1", "default", "http://b/{Y}-{m}-{d}/{H}-{M}-{S}/{offset:60}"))
        assertEquals("http://b/20261231220000", link("http://a/1", "default", "http://b/{utc:YmdHMS}"))
        assertEquals("http://a/ch/archive-$s-3600.m3u8?token=x", link("http://a/ch/index.m3u8?token=x", "flussonic"))
        assertEquals("http://a/ch/timeshift_abs-$s.ts", link("http://a/ch/mpegts", "fs"))
    }

    @Test fun whenAListPromisesAnArchive() {
        fun rule(type: String, source: String, days: Int?, stream: String = "http://a/1") = M3uArchive.rule(type, source, days, stream)
        assertNull(rule("", "", null)); assertNull(rule("", "", 0)); assertNull(rule("none", "", 7))
        assertEquals("append", rule(" Append ", "?utc={utc}", null)?.type)
        assertEquals("", rule("", "", 3)?.type)
        assertEquals("the server is an Xtream one", "xc", rule("", "", 3, "http://a:80/live/u/p/55.ts")?.type)
        assertEquals("55", M3uArchive.xtream("http://a:80/u/p/55")?.id)
        assertNull(M3uArchive.xtream("http://a:80/movie/u/p/55.mkv")); assertNull(M3uArchive.xtream("http://a/live/index.m3u8"))
    }

    @Test fun theClockOfTheServer() {
        val at = 1_798_754_400L // winter
        fun hours(name: String, clock: String) = XtreamProvider.zoneOf(name, clock, at)?.getOffset(at * 1000)?.div(3_600_000.0)
        assertEquals(2.0, hours("Asia/Jerusalem", "2027-01-01 00:00:03")!!, 0.0)
        assertEquals("summer is known by the name", 3 * 3_600_000, XtreamProvider.zoneOf("Asia/Jerusalem", "2027-01-01 00:00:03", at)!!.getOffset(1_782_864_000_000L))
        assertEquals("the clock is right and not the name", 1.0, hours("UTC", "2026-12-31 23:00:00")!!, 0.0)
        assertEquals(5.5, hours("Nowhere/Land", "2027-01-01 03:30:00")!!, 0.0)
        assertEquals(2.0, hours("Asia/Jerusalem", "")!!, 0.0)
        assertNull(hours("", ""))
    }
}

/** A list that an Xtream server gave as M3U: nothing in it tells about the archive, and there are movies between the channels. */
class M3uFromXtreamTest : ArchivePlaceBase() {
    private val names get() = vm.ui.value.servers.single().liveChannels.map { it.name }

    @Test fun archivePlaysAndMoviesAreNotChannels() {
        server.bodies = linkedMapOf(
            "/get.php" to (listOf("#EXTM3U") + (1..3).flatMap { listOf("""#EXTINF:-1 tvg-id="" group-title="News",Channel $it""", "${server.base}/u/p/$it") } + listOf(
                """#EXTINF:-1 group-title="Cinema",Movie 8""", "${server.base}/movie/u/p/8.mkv",
                """#EXTINF:-1 group-title="Shows",Show S01E01""", "${server.base}/series/u/p/9.mp4"
            )).joinToString("\n"),
            "/player_api.php?username=u&password=p&action=get_live_streams" to """[{"stream_id":2,"name":"Two","tv_archive":1,"tv_archive_duration":"5"},{"stream_id":3,"name":"Three","tv_archive":0}]""",
            "/player_api.php?username=u&password=p&action=" to "[]",
            "/player_api.php" to """{"user_info":{"auth":1,"status":"Active"},"server_info":{"timezone":"Asia/Jerusalem"}}"""
        )
        vm.stopPlayback()
        storage.saveServers(listOf(ServerProfile(id = "x", name = "List", type = SourceType.M3U, url = "${server.base}/get.php?username=u&password=p&type=m3u_plus")))
        storage.saveSettings(storage.loadSettings().copy(lastServerId = "x"))
        reopen()
        assertEquals(listOf("Channel 1", "Channel 2", "Channel 3"), names)
        assertEquals(listOf("News"), vm.ui.value.servers.single().liveCategories.map { it.name })
        val movies = runBlocking { vm.providers.getValue("x").getVodItems() }.first
        assertEquals(listOf("Movie 8" to "Cinema", "Show S01E01" to "Shows"), movies.map { it.name to it.categoryName })
        assertEquals(listOf(0, 120, 0), (1..3).map { ch(it).archiveHours })

        vm.playCatchupProgram(ch(2), program); awaitPlaying("the archive of a list")
        val start = SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US).apply { timeZone = TimeZone.getTimeZone("Asia/Jerusalem") }.format(Date(program.startUtcMs))
        assertEquals("/timeshift/u/p/60/$start/2.ts", server.hits.last { it.path.startsWith("/timeshift") }.path)
    }
}

class ArchiveOtherAddressTest : ArchivePlaceBase() {
    @Test fun asksAlsoForTheListOfParts() {
        openServer(); val start = SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(program.startUtcMs))
        val link = "/timeshift/u/p/60/$start/2"; server.code = mapOf("$link.ts" to 404, "$link.m3u8" to 404)
        vm.playCatchupProgram(ch(2), program); await("error", 30_000) { pState.errorMessage != null }
        assertEquals(listOf("$link.ts", "$link.m3u8"), server.hits.map { it.path }.filter { it.startsWith("/timeshift") }.distinct())
    }
}

class SearchFieldTest : PlaceBase() {
    /** Whether the system would open a keyboard now. */
    private fun typing() = (compose() as View).onCheckIsTextEditor()

    @Test fun theKeyboardOpensOnlyWithOk() {
        run(300)
        for (section in listOf(MainSection.SEARCH, MainSection.LIVE_SPORTS)) {
            open(section)
            if (section == MainSection.LIVE_SPORTS) press(up, 3)
            val field = marked().inContent("$section")
            if (section == MainSection.SEARCH) {
                assertTrue("at the field $field", field.top < 200)
                assertFalse("only marked", typing())
                press(KeyEvent.KEYCODE_DPAD_CENTER); await("the keyboard") { typing() }
                press(right); await("left the field") { !typing() }
            } else assertFalse("passing over it", typing())
        }
    }
}

class FavoritesInLiveTest : PlaceBase() {
    private fun shown() = vm.getDisplayedLiveChannels().map { it.name }

    @Test fun favoritesAreACategoryAndHiddenChannelsAreNotCounted() {
        run(300); vm.toggleFavorite(ch(3)); vm.toggleFavorite(ch(5)); vm.selectCategory(FAVORITES_CATEGORY); look("favorites")
        assertEquals(listOf("Channel 3", "Sport 5"), shown())
        vm.onChannelFocused(ch(3)); vm.toggleFavorite(ch(3)); look("favorites-less"); assertEquals(listOf("Sport 5"), shown())
        vm.toggleFavorite(ch(5)); look("favorites-none", 12); assertEquals(emptyList<String>(), shown())
        marked().inContent("no favorites left"); assertTrue(noChannelsText(vm.ui.value), noChannelsText(vm.ui.value).contains("OK"))

        vm.selectCategory("*"); val all = shown().size
        vm.toggleHideChannel(ch(1)); vm.toggleHideCategory("s", ch(5).categoryId); look("hidden")
        val state = vm.ui.value; assertEquals(all - 2, state.shownLiveChannels(state.servers.single()).size); assertEquals(all - 2, shown().size)
    }
}
