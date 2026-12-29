package com.chosenplayer.tv

import com.chosenplayer.tv.backup.BackupTransferServer
import com.chosenplayer.tv.player.FaultLog
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

/** The report goes to strangers, so what is hidden in it matters more than what is shown. */
class FaultLogHidingTest {
    @Before fun known() = FaultLog.hide(listOf("dani55", "s3cret!x", "00:1A:79:11:22:33", "12"), listOf("line.provider.com", "tv.other.co.il"))
    private fun hidden(text: String) = FaultLog.clean(text).also { out ->
        for (word in listOf("dani55", "s3cret", "00:1A:79", "provider", "other.co.il", "abcdef0123456789")) assertFalse("$word in $out", out.contains(word, true))
    }

    @Test fun addresses() {
        assertEquals("http://[server]:8080/live/*/*/123.ts", hidden("http://line.provider.com:8080/live/dani55/s3cret!x/123.ts"))
        // A short name and a password that nobody told about are hidden by their place
        assertEquals("http://[server]/live/*/*/123.ts", hidden("http://line.provider.com/live/12/34/123.ts"))
        assertEquals("http://1.2.3.4/*/*/55", hidden("http://1.2.3.4/unknown/pass/55"))
        assertEquals("https://edge7.[server]/hls/*/index.m3u8?token=*&extension=ts", hidden("https://edge7.provider.com/hls/abcdef0123456789abcdef/index.m3u8?token=abcdef0123456789&extension=ts"))
        assertEquals("http://[server]/player_api.php?username=*&password=*", hidden("http://dani55:s3cret!x@line.provider.com/player_api.php?username=dani55&password=s3cret!x"))
        assertEquals("https://kan.example.org/live/index.m3u8", hidden("https://kan.example.org/live/index.m3u8"))
        assertEquals("cleaning again changes nothing", hidden("http://line.provider.com/live/a/b/1.ts"), FaultLog.clean(hidden("http://line.provider.com/live/a/b/1.ts")))
    }

    @Test fun answers() {
        val list = FaultLog.describeBytes("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-KEY:METHOD=AES-128,URI=\"https://k.provider.com/key/dani55?t=abcdef0123456789\"\n#EXTINF:6.0,\n/live/dani55/s3cret!x/1_22.ts?k=9\nhttps://line.provider.com/x/y/part3.ts\n".toByteArray())
        hidden(list); assertTrue(list, list.contains("#EXT-X-VERSION:3") && list.contains("METHOD=AES-128") && list.contains("part3.ts") && !list.contains("dani55"))
        val page = FaultLog.describeBytes("""{"error":"user dani55 blocked","ip":"80.1.2.3","url":"http:\/\/line.provider.com\/a"}""".toByteArray())
        hidden(page); assertFalse(page, page.contains("80.1.2.3")); assertTrue(page, page.contains("blocked"))
        assertEquals("nothing", FaultLog.describeBytes(ByteArray(0)))
        assertEquals("16 bytes that are not text", FaultLog.describeBytes(ByteArray(16) { it.toByte() }))
        val stream = ByteArray(2048) { if (it % 188 == 40) 0x47 else 0 }
        assertEquals("transport stream from byte 40, packets of 188", FaultLog.describeBytes(stream))
    }

    @Test fun nothingIsLeftAtTheCut() {
        val cut = FaultLog.describeBytes("<p>Hello</p> see http://line.prov".toByteArray(), isCut = true)
        assertFalse(cut, cut.contains("prov")); assertTrue(cut, cut.contains("Hello"))
        FaultLog.hidePartsOf("http://9.9.9.9/live/tester1/longword/5.ts?x=1")
        assertEquals("*** and *** live", FaultLog.clean("tester1 and longword live"))
    }

    @Test fun textOfErrorsStaysReadable() {
        val error = "ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED < UnrecognizedInputFormatException: None of the available extractors (TsExtractor, FragmentedMp4Extractor)"
        assertEquals(error, FaultLog.clean(error))
        assertEquals("http://1.2.3.4/live/*/*/9.ts", FaultLog.cleanUrl("http://1.2.3.4/live/u/p/9.ts"))
    }

    @Test fun thePhoneGetsTheReport() {
        val server = BackupTransferServer("he", null, "line one <b>\nline two") { true }
        fun get(url: String, body: ByteArray? = null) = (URL(url).openConnection() as HttpURLConnection).run {
            if (body != null) { requestMethod = "POST"; doOutput = true; outputStream.use { it.write(body) } }
            responseCode to (if (responseCode < 400) inputStream.use { String(it.readBytes()) } else "")
        }
        try {
            val url = server.start("127.0.0.1")
            assertTrue(get(url).second.contains("line one &lt;b>\nline two"))
            assertEquals("line one <b>\nline two", get("$url/file").second)
            assertEquals(404, get("$url/file", "x".toByteArray()).first)
            assertEquals(404, get(url.substringBeforeLast('/') + "/wrong1/file").first)
        } finally { server.stop() }
    }
}

/** What the report says about channels that were really opened. */
class FaultLogPlaybackTest : PlaybackBase() {
    private fun secret(i: Int) = ch(i).copy(streamUrl = "${server.base}/live/myuser77/mypass88/$i.ts")
    private fun report() = FaultLog.text().substringAfterLast("====").also { text ->
        println(text.lines().joinToString("\n") { "RESULT LOG $it" })
        assertFalse(text.contains("myuser77") || text.contains("mypass88")); assertFalse("the server", text.contains("127.0.0.1"))
    }

    @Test fun tellsWhatHappened() {
        server.asPlaylist = { it.path.endsWith("/3.ts") }
        vm.playChannel(secret(3)); awaitPlaying("a list", 20_000); run(3_000)
        report().let { for (word in listOf("Channel 3", "sent on to", "mpegurl", "#EXTM3U", "PARSING_CONTAINER_UNSUPPORTED", "as application/x-mpegURL", "transport stream from byte 0", "ready after", "audio/mp4a-latm")) assertTrue(word, it.contains(word)) }

        server.bodies = mapOf("/live/myuser77/mypass88/2" to "<html>myuser77 is not allowed</html>")
        vm.playChannel(secret(2)); await("told", 30_000) { pState.errorMessage != null }
        report().let { for (word in listOf("is not allowed", "told the viewer")) assertTrue(word, it.contains(word)) }

        server.code = mapOf("/live/myuser77/mypass88/1.ts" to 403)
        vm.playChannel(secret(1)); await("told", 60_000) { pState.errorMessage != null }
        assertTrue(report().contains("HTTP 403"))

        vm.setFullscreen(false); vm.setSection(MainSection.SETTINGS); vm.openFaultReport()
        await("the report") { vm.ui.value.faultReport != null }; run(500); shoot("fault-report")
        assertTrue(vm.ui.value.faultReport!!.lastLines.isNotEmpty())
        vm.closeFaultReport(); assertNull(vm.ui.value.faultReport)
    }
}
