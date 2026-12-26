package com.chosenplayer.tv

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.KeyEvent
import com.chosenplayer.tv.media.SubtitleService
import com.chosenplayer.tv.media.SubtitleSites
import com.chosenplayer.tv.model.SubtitleItem
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.io.File

private const val LANGUAGES = "%7B%22languages%22%3A%5B%22he%22%2C%22en%22%5D%2C%22maxSubtitles%22%3A30%7D"
private const val SRT = "1\n00:00:01,000 --> 00:00:02,000\nשלום\n"

internal fun TextServer.sites() = SubtitleSites(base, "$base/lists", "$base/ktuvit", "$base/sense", listOf("$base/os", "$base/os2"))

internal fun TextServer.subtitlesOf(movie: String) {
    pages["/api/search?action=by_id&imdb=$movie"] = """[{"id":5,"versioname":"Movie.2010.BluRay","score":0}]"""
    pages["/ktuvit/subtitles/movie/$movie.json"] = """{"subtitles":[{"id":"[KTUVIT]Movie.2010.WEB","lang":"heb","url":"$base/k.srt"},{"id":"[KTUVIT]Movie.2010.HDTV","lang":"heb","url":"$base/missing.srt"}]}"""
    pages["/sense/$LANGUAGES/subtitles/movie/$movie.json"] = """{"subtitles":[
        {"id":"1","lang":"eng","url":"$base/e.srt","source":"subdl","fileName":"Movie.English.srt"},
        {"id":"2","lang":"heb","url":"$base/ai.srt","source":"ai","releaseName":"Movie AI"},
        {"id":"3","lang":"heb","url":"$base/g.srt","source":"gestdown","releaseName":"0TV"},
        {"id":"4","lang":"heb","url":"$base/o.srt","source":"opensubtitles","fileName":"Movie.2010.DVDRip.srt"}]}"""
    pages["/os/subtitles/movie/$movie.json"] = """{"subtitles":[
        ${(1..5).joinToString(",") { """{"id":"s$it","lang":"spa","url":"$base/s$it","subtitleFileName":"Movie.Spanish.$it.srt"}""" }},
        {"id":"h","lang":"heb","url":"$base/other","subtitleFileName":"Movie.2010.DVDRip.srt"},
        {"id":"p","lang":"pob","url":"$base/p","movieReleaseName":"Movie Brazil"}]}"""
    pages["/k.srt"] = SRT
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SubtitlesTest {
    private val web = TextServer()
    private val service by lazy { SubtitleService(RuntimeEnvironment.getApplication().filesDir, web.sites()) }
    @Before fun local() = listOf("http", "https").forEach { System.clearProperty("$it.proxyHost") }
    @After fun end() = web.close()

    @Test fun hebrewIsFirstAndWizdomIsFirstOfAll() = runBlocking {
        web.subtitlesOf("tt0000001")
        val steps = ArrayList<List<SubtitleItem>>()
        val all = service.search("tt0000001") { steps.add(it) }
        assertEquals(
            listOf("Wizdom he", "Ktuvit he", "Ktuvit he", "OpenSubtitles he", "SubSense he", "SubDL en", "OpenSubtitles es", "OpenSubtitles es", "OpenSubtitles es", "OpenSubtitles pt-BR"),
            all.map { "${it.source} ${it.language}" }
        )
        assertEquals("Movie.2010.WEB", all[1].title); assertEquals(listOf("Movie AI"), all.filter { it.isMachine }.map { it.title })
        assertEquals("each site is shown when it answers", listOf(1, 3, 6, 10), steps.map { it.size }); assertEquals(all, steps.last())
        assertEquals(all.size, all.map { it.id }.toSet().size)
    }

    @Test fun episodeAndSitesThatFail() = runBlocking {
        // Only the second address of OpenSubtitles answers, and one site sends a page instead of a list
        web.pages["/ktuvit/subtitles/series/tt0000002:1:2.json"] = "<html>busy</html>"
        web.pages["/os2/subtitles/series/tt0000002:1:2.json"] = """{"subtitles":[{"id":"1","lang":"heb","url":"${web.base}/x","subtitleFileName":"Show.S01E02.srt"},{"id":"2","lang":"en","url":"${web.base}/y","subtitleFileName":"Second one.srt"}]}"""
        assertEquals(listOf("Show.S01E02", "S01E02 · Second one"), service.search("tt0000002", "", 1, 2).map { it.title })
    }

    private fun load(body: String, language: String = "he"): String {
        web.pages["/f"] = body
        return runBlocking { service.downloadToUtf8Srt(SubtitleItem("1", "t", language, "s", "${web.base}/f")) }.readText()
    }

    @Test fun filesAreCheckedAndTurnedIntoSrt() {
        assertEquals(SRT, load(SRT))
        assertEquals(
            "1\n00:00:01,500 --> 00:00:02,000\nשלום\nעולם\n\n2\n01:00:03,000 --> 01:00:04,000\nסוף\n\n",
            load("WEBVTT\n\nNOTE made by\n\n00:01.500 --> 00:02.000 line:90%\nשלום\nעולם\n\n7\n01:00:03.000 --> 01:00:04.000\nסוף")
        )
        assertTrue("busy", runCatching { load("{\"error\":\"busy\"}") }.isFailure)
        assertTrue("not Hebrew", runCatching { load("1\n00:00:01,000 --> 00:00:02,000\nHello\n") }.isFailure)
        assertTrue("English is fine", "Hello" in load("1\n00:00:01,000 --> 00:00:02,000\nHello\n", "en"))
    }
}

class SubtitlesDialogTest : PlaceBase() {
    private val web = TextServer()
    @After fun closeSites() = web.close()

    @Test fun anotherFileIsChosenWhenOneFails() {
        web.subtitlesOf("tt0000001")
        vm.subtitleService = SubtitleService(RuntimeEnvironment.getApplication().filesDir, web.sites())
        val item = movie().copy(name = "Movie")
        vm._ui.value = vm.ui.value.copy(selectedVod = item, selectedImdbForKey = item.uniqueKey, selectedImdb = com.chosenplayer.tv.model.ImdbMeta(imdbId = "tt0000001"))
        vm.openSubtitlesSearch(); await("found") { !vm.ui.value.subtitlesLoading && vm.ui.value.subtitleResults.size == 10 }
        look("subtitles", 2); shootDialog("f-subtitles")
        val list = vm.ui.value.subtitleResults
        // The third line is a file that the site does not give, and the mark stays there
        hit(KeyEvent.KEYCODE_DPAD_DOWN, 3); hit(KeyEvent.KEYCODE_DPAD_CENTER); await("failed") { "אתר" in vm.ui.value.subtitleMessage }
        shootDialog("f-subtitles-failed"); assertTrue(vm.ui.value.showSubtitlesDialog); assertEquals(list, vm.ui.value.subtitleResults)
        hit(KeyEvent.KEYCODE_DPAD_UP); hit(KeyEvent.KEYCODE_DPAD_CENTER); await("loaded") { !vm.ui.value.showSubtitlesDialog }
        assertTrue(vm.ui.value.statusBanner, list[1].title in vm.ui.value.statusBanner)
    }

    private fun window() = ShadowDialog.getLatestDialog().window!!
    private fun hit(code: Int, times: Int = 1) = repeat(times) {
        for (a in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) window().decorView.dispatchKeyEvent(KeyEvent(a, code)); run(200); shootDialog("f-key")
    }
    private fun shootDialog(name: String) {
        run(300); val v = window().decorView; val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b)); File(shotsFolder, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
