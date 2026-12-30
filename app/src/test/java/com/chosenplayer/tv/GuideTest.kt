package com.chosenplayer.tv

import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.MimeTypes
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.source.MediaSource
import com.chosenplayer.tv.epg.EpgEngine
import com.chosenplayer.tv.epg.XmltvParser
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.player.BufferControl
import com.chosenplayer.tv.player.DelayedAudioSink
import com.chosenplayer.tv.player.softwareFirst
import com.chosenplayer.tv.sources.M3uProvider
import com.chosenplayer.tv.storage.AppStorage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.text.SimpleDateFormat
import java.time.Duration
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

private const val HOUR = 3_600_000L

/** Answers with the text that belongs to the address. */
class TextServer {
    val pages = java.util.concurrent.ConcurrentHashMap<String, String>()
    val asked = CopyOnWriteArrayList<String>()
    @Volatile var cutInTheMiddle = false
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val base = "http://127.0.0.1:${server.localPort}"

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                server.accept().use { s ->
                    val reader = s.getInputStream().bufferedReader()
                    val path = reader.readLine().split(' ')[1]
                    while (reader.readLine().isNotEmpty()) Unit
                    asked.add(path)
                    val body = pages[path]?.toByteArray()
                    val out = s.getOutputStream()
                    if (body == null) out.write("HTTP/1.1 404 X\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    else {
                        out.write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        out.write(body, 0, if (cutInTheMiddle) body.size / 2 else body.size)
                    }
                    out.flush()
                }
            }
        }
    }
    fun close() = server.close()
}

private fun stamp(ms: Long) = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms)) + " +0000"

/** Six one-hour programs, the fourth of them is on the air now: "<title> 3". */
private fun guide(id: String, title: String, now: Long = System.currentTimeMillis()): String = buildString {
    append("<tv><channel id=\"$id\"><display-name>$title</display-name></channel>")
    for (i in 0..5) append("<programme channel=\"$id\" start=\"${stamp(now - 30 * 60_000 + (i - 3) * HOUR)}\" stop=\"${stamp(now + 30 * 60_000 + (i - 3) * HOUR)}\"><title>$title $i</title><desc>about</desc></programme>")
    append("</tv>")
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GuideTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val server = TextServer()
    @Before fun local() = listOf("http", "https").forEach { System.clearProperty("$it.proxyHost") }
    @After fun end() = server.close()

    private fun channel(server: String, tvg: String = "", name: String = "Some Channel") =
        ChannelItem(serverId = server, id = "1", name = name, categoryId = "c", tvgId = tvg)
    private fun EpgResolution.now() = programs.singleOrNull { it.isLiveAt(System.currentTimeMillis()) }?.title

    @Test fun shiftedGuideIsShiftedEverywhere() = runBlocking {
        server.pages["/own.xml"] = guide("one", "News")
        val engine = EpgEngine(AppStorage(app), emptyList())
        engine.setServerGuide("s", listOf("${server.base}/own.xml"))
        val ch = channel("s", tvg = "one")
        assertEquals("News 3", engine.resolve(0, ch).now())
        val plain = engine.resolve(0, ch).programs[3]

        val moved = engine.resolve(60, ch)
        assertEquals("News 2", moved.now())
        assertEquals(plain.startUtcMs + HOUR, moved.programs[3].startUtcMs)
        assertEquals(plain.endUtcMs + HOUR, moved.programs[3].endUtcMs)
        assertEquals("the archive is asked by the times of the guide", plain, moved.programs[3].original())
        assertEquals("back to no shift", "News 3", engine.resolve(0, ch).now())

        // A search gives the same times as the list
        val found = engine.search("s", 60, listOf(ch), com.chosenplayer.tv.epg.SearchQuery("news 2"), past = true).values.single()
        assertEquals(moved.programs[2].startUtcMs, found.startUtcMs)

        // A shift for one channel, without choosing another guide for it
        engine.setManualOverride(ch.uniqueKey, "", -60)
        assertEquals("News 4", engine.resolve(0, ch).now())
        engine.setManualOverride(ch.uniqueKey, "one", 60)
        assertEquals("News 1", engine.resolve(60, ch).now())
    }

    @Test fun everyServerHasItsOwnGuide() = runBlocking {
        server.pages["/a.xml"] = guide("1", "Alpha")
        server.pages["/b.xml"] = guide("1", "Beta")
        val engine = EpgEngine(AppStorage(app), emptyList())
        engine.setServerGuide("a", listOf("${server.base}/a.xml"))
        engine.setServerGuide("b", listOf("${server.base}/b.xml"))
        assertEquals("Alpha 3", engine.resolve(0, channel("a", tvg = "1")).now())
        assertEquals("Beta 3", engine.resolve(0, channel("b", tvg = "1")).now())
        assertNull(engine.resolve(0, channel("c", tvg = "1")).now())
        assertEquals("the guides of the servers are counted", 2, engine.totalIndexedChannels)
        engine.setServerGuide("a", emptyList())
        assertEquals(1, engine.totalIndexedChannels)
        assertNull(engine.resolve(0, channel("a", tvg = "1")).now())
    }

    @Test fun addressFromTheSettingsIsAlwaysLoaded() = runBlocking {
        // Ten quick feeds used to push it out
        for (i in 1..12) server.pages["/epgshare01/$i.xml.gz"] = guide("f$i", "Feed$i")
        server.pages["/mine.xml"] = guide("mine", "Mine")
        val bundled = (1..12).map { EpgSourceConfig(Name = "F$it", Url = "${server.base}/epgshare01/$it.xml.gz", Priority = 5) }
        val engine = EpgEngine(AppStorage(app), bundled)
        engine.setCustomXmltvUrls(listOf("${server.base}/mine.xml"))
        engine.syncEnabledSources()
        assertEquals("Mine 3", engine.resolve(0, channel("s", tvg = "mine")).now())
        assertEquals(11, engine.loadedSourceCount)
        assertFalse(engine.isSyncDue())
        engine.setCustomXmltvUrls(emptyList())
        assertNull(engine.resolve(0, channel("s", tvg = "mine")).now())
    }

    @Test fun brokenDownloadDoesNotReplaceTheGuide() = runBlocking {
        val url = "${server.base}/g.xml"
        server.pages["/g.xml"] = guide("one", "Old")
        val storage = AppStorage(app)
        val source = listOf(EpgSourceConfig(Name = "G", Url = url))
        val engine = EpgEngine(storage, source)
        server.cutInTheMiddle = true
        engine.syncEnabledSources()
        assertEquals("half a guide is not used", 0, engine.loadedSourceCount)
        assertTrue(engine.isSyncDue() || soon(engine))
        server.cutInTheMiddle = false
        engine.syncEnabledSources()
        assertEquals("Old 3", engine.resolve(0, channel("s", tvg = "one")).now())

        server.cutInTheMiddle = true; server.pages["/g.xml"] = guide("one", "New")
        engine.syncEnabledSources(force = true)
        assertEquals("Old 3", engine.resolve(0, channel("s", tvg = "one")).now())
        assertEquals("Old 3", EpgEngine(storage, source).also { it.syncEnabledSources() }.resolve(0, channel("s", tvg = "one")).now())
        assertEquals("no leftovers", 1, File(storage.cacheDir, "epg").listFiles()!!.size)

        // Old files are read again only when there is something new
        val n = server.asked.size; engine.syncEnabledSources(); assertEquals(n, server.asked.size)
    }

    @Test fun onlyTheGuidesOfOurCountriesAreLoaded() = runBlocking {
        for (c in listOf("IL", "US", "ALL")) server.pages["/$c"] = guide(c, "From $c")
        val engine = EpgEngine(AppStorage(app), listOf("IL", "US", "ALL").map { EpgSourceConfig(Name = it, Url = "${server.base}/$it", CountryCode = it) })
        engine.countries = setOf("IL"); engine.syncEnabledSources()
        assertEquals(setOf("/IL", "/ALL"), server.asked.toSet()); assertEquals(2, engine.loadedSourceCount)
        // Another channel asks for the guide of its country by itself
        engine.resolve(0, channel("s", tvg = "US").copy(countryHint = "US"))
        repeat(200) { if (engine.loadedSourceCount < 3) Thread.sleep(20) }; assertEquals(3, engine.loadedSourceCount)
        assertEquals("From US 3", engine.resolve(0, channel("s", tvg = "US").copy(countryHint = "US")).now())
    }

    @Test fun aListDoesNotWaitForTheGuide() = runBlocking {
        server.pages["/1"] = guide("one", "First"); server.pages["/2"] = guide("one", "Second")
        val engine = EpgEngine(AppStorage(app), emptyList()); val ch = channel("s", tvg = "one")
        engine.setServerGuide("s", listOf("${server.base}/1"))
        assertNull("not looked for yet", engine.known(0, ch))
        assertEquals("First 3", engine.find(0, ch).now()); assertEquals("First 3", engine.known(0, ch)!!.now())
        assertNull("another shift", engine.known(60, ch))
        engine.setServerGuide("s", listOf("${server.base}/2"))
        assertNull("the old one is forgotten", engine.known(0, ch)); assertEquals("Second 3", engine.find(0, ch).now())
    }

    @Test fun timesOfTheGuideAreReadRight() {
        val zone = TimeZone.getTimeZone("UTC"); val c = java.util.GregorianCalendar(zone)
        fun real(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int): Long { c.clear(); c.set(y, mo - 1, d, h, mi, s); return c.timeInMillis }
        for (year in 1999..2032) for (month in 1..12) for (day in listOf(1, 28)) {
            assertEquals(real(year, month, day, 23, 59, 7), XmltvParser.parseXmltvTime(String.format(Locale.US, "%04d%02d%02d235907", year, month, day)))
        }
        val noon = real(2024, 2, 29, 12, 0, 0)
        assertEquals(noon, XmltvParser.parseXmltvTime("20240229120000 +0000")); assertEquals(noon, XmltvParser.parseXmltvTime(" 202402291200"))
        assertEquals(noon - 2 * HOUR, XmltvParser.parseXmltvTime("20240229120000 +0200")); assertEquals(noon + 3 * HOUR + HOUR / 2, XmltvParser.parseXmltvTime("20240229120000 -0330"))
        assertEquals(noon - 2 * HOUR, XmltvParser.parseXmltvTime("202402291200 +0200")); assertEquals(0L, XmltvParser.parseXmltvTime("2024")); assertEquals(0L, XmltvParser.parseXmltvTime(null))
    }

    @Test fun settingsSavedLaterAreSeenAtOnce() {
        val storage = AppStorage(app); val file = File(app.filesDir, "settings.json")
        repeat(50) { storage.saveSettingsSoon(storage.loadSettings().copy(lastServerId = "s$it")); assertEquals("s$it", AppStorage(app).loadSettings().lastServerId) }
        repeat(200) { if (!file.exists() || !file.readText().contains("\"s49\"")) Thread.sleep(10) }; assertTrue(file.readText().contains("\"s49\""))
        storage.saveSettingsSoon(storage.loadSettings().copy(lastServerId = "early")); storage.saveSettings(storage.loadSettings().copy(lastServerId = "late"))
        Thread.sleep(200); assertEquals("late", AppStorage(app).loadSettings().lastServerId); assertTrue(file.readText().contains("\"late\""))
    }

    private fun soon(e: EpgEngine): Boolean {
        val at = EpgEngine::class.java.getDeclaredField("nextSyncAtMs").apply { isAccessible = true }.getLong(e)
        return at - System.currentTimeMillis() < HOUR
    }

    @Test fun guideWithOneBrokenLineIsStillUsed() = runBlocking {
        server.pages["/x.xml"] = guide("one", "News").replace("</tv>", "<programme channel=\"one\"><title>A & B < C</title></tv>")
        server.pages["/short.xml"] = guide("one", "Short").replace(Regex("(\\d{12})00 \\+0000"), "$1 +0000")
        val engine = EpgEngine(AppStorage(app), emptyList())
        engine.setServerGuide("s", listOf("${server.base}/x.xml")); assertEquals("News 3", engine.resolve(0, channel("s", tvg = "one")).now())
        engine.setServerGuide("s", listOf("${server.base}/short.xml")); assertNotNull(engine.resolve(0, channel("s", tvg = "one")).now())
    }

    // ---------- list ----------

    private fun list(vararg names: String) = "#EXTM3U url-tvg=\"${server.base}/list.xml\"\n" + names.joinToString("") { "#EXTINF:-1 tvg-id=\"$it\" group-title=\"G\",$it\nhttp://127.0.0.1:1/$it\n" }

    @Test fun channelKeepsItsIdWhenTheListChanges() = runBlocking {
        suspend fun ids(text: String): Map<String, String> {
            server.pages["/l"] = text
            return M3uProvider("s", "${server.base}/l").also { it.connect() }.getLiveChannels().associate { it.id to it.name }
        }
        val before = ids(list("A", "B", "C", "B")); val after = ids(list("New", "C", "A", "B", "B"))
        assertEquals(4, before.size); assertEquals(5, after.size)
        before.forEach { (id, name) -> assertEquals(name, after[id]) }
    }

    private fun settle(ms: Long = 200) { var t = 0L; while (t < ms) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20)); t += 20; Thread.sleep(3) } }
    private fun await(what: String, test: () -> Boolean) { repeat(600) { if (test()) return; settle(20) }; fail("timeout: $what") }

    @Test fun everythingSavedFollowsTheNewIds() {
        android.provider.Settings.Global.putFloat(app.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        server.pages["/l"] = list("A", "B", "C"); server.pages["/list.xml"] = guide("B", "Bee")
        val storage = AppStorage(app)
        storage.saveServers(listOf(ServerProfile(id = "s", name = "S", type = SourceType.M3U, url = "${server.base}/l")))
        storage.saveFavorites(setOf("s|m3u_2", "other|m3u_2")); storage.saveHiddenChannels(setOf("s|m3u_3"))
        storage.saveCustomGroups(listOf(CustomGroup("g", "Mine", listOf("s|m3u_3", "s|m3u_1"))))
        storage.saveEpgOverrides(mapOf("s|m3u_2" to EpgOverride("", 30)))
        storage.saveReminders(listOf(ProgramReminder(channelKey = "s|m3u_1", channelId = "m3u_1", startUtcMs = Long.MAX_VALUE)))
        storage.saveSettings(AppSettings(autoSyncEpg = true, recentChannelKeys = listOf("s|m3u_2"), lastChannelByServer = mapOf("s" to "m3u_3", "other" to "m3u_3")))
        // The bundled feeds are on the internet
        listOf("http", "https").forEach { System.setProperty("$it.proxyHost", "127.0.0.1"); System.setProperty("$it.proxyPort", "9") }
        System.setProperty("http.nonProxyHosts", "127.0.0.1")
        val vm = ViewModelProvider(Robolectric.buildActivity(MainActivity::class.java).setup().get())[AppViewModel::class.java]
        vm.connectServer("s", autoOpenLastChannel = false)
        await("connected") { vm.ui.value.servers.single().connected }
        val key = vm.ui.value.servers.single().liveChannels.associate { it.name to it.uniqueKey }
        assertFalse(key.values.any { it.contains("m3u_") })
        assertEquals(setOf(key["B"], "other|m3u_2"), storage.loadFavorites()); assertEquals(listOf("B"), vm.getFavoriteChannels().map { it.name })
        assertEquals(setOf(key["C"]), storage.loadHiddenChannels())
        assertEquals(listOf(key["C"], key["A"]), storage.loadCustomGroups().single().channelKeys)
        assertEquals(setOf(key["B"]), storage.loadEpgOverrides().keys)
        assertEquals(key["A"], storage.loadReminders().single().channelKey)
        assertEquals(mapOf("s" to key["C"]!!.substringAfter('|'), "other" to "m3u_3"), storage.loadSettings().lastChannelByServer)
        assertEquals("C", vm.ui.value.selectedChannel!!.name)

        // The guide the list names is loaded, moved by the 30 minutes of the override
        await("guide of the list") { server.asked.contains("/list.xml") && vm.epgEngine.resolve(0, vm.getFavoriteChannels().single()).programs.isNotEmpty() }
        assertEquals(30 * 60_000L, vm.epgEngine.resolve(0, vm.getFavoriteChannels().single()).programs.first().shiftMs)

        // Changing one setting must not bring back an old language, theme or last channel
        vm.setLanguage("he"); vm.setTheme("lakers"); vm.updatePlayerSettings { it.copy(bufferSize = "large") }
        with(storage.loadSettings()) { assertEquals("he", language); assertEquals("lakers", themeId); assertEquals("large", bufferSize) }

        // A recording is planned by the hours on the screen
        val ch = vm.getFavoriteChannels().single(); val p = vm.epgEngine.resolve(0, ch).programs.last()
        vm.scheduleRecording(ch, p); assertEquals(p.startUtcMs, storage.loadScheduledRecordings().single().startUtcMs)
        System.clearProperty("http.nonProxyHosts")
    }

    // ---------- files ----------

    @Test fun damagedFileDoesNotLoseTheFavorites() {
        val storage = AppStorage(app); val file = File(app.filesDir, "favorites.json")
        storage.saveFavorites(setOf("a")); storage.saveFavorites(setOf("a", "b"))
        file.writeText("")
        assertEquals("the save before", setOf("a"), storage.loadFavorites())
        assertEquals("still there on the next start", setOf("a"), AppStorage(app).loadFavorites())
        storage.saveFavorites(setOf("a", "c")); assertEquals(setOf("a", "c"), storage.loadFavorites())
        file.writeText("[\"a\",\"c"); assertEquals(setOf("a"), storage.loadFavorites())
        assertEquals("[\"a\",\"c", File(app.filesDir, "favorites.json.damaged").readText())
        assertEquals(emptySet<String>(), storage.loadHiddenChannels())
    }

    // ---------- player settings ----------

    @Test fun bufferSizeDecidesWhenThePictureStarts() {
        val control = BufferControl()
        fun starts(size: String, bufferedMs: Long): Boolean {
            control.size = size; control.onPrepared(PlayerId.UNSET)
            return control.shouldStartPlayback(LoadControl.Parameters(PlayerId.UNSET, Timeline.EMPTY, MediaSource.MediaPeriodId(Any()), 0L, bufferedMs * 1000, 1f, true, false, androidx.media3.common.C.TIME_UNSET))
        }
        assertTrue(starts("small", 1_000)); assertFalse(starts("medium", 1_000)); assertTrue(starts("medium", 2_000))
        assertFalse(starts("large", 2_000)); assertTrue(starts("large", 4_500)); assertTrue("unknown is medium", starts("?", 2_000))
    }

    private fun asked(bufferedMs: Long, again: Boolean = false) = LoadControl.Parameters(PlayerId.UNSET, Timeline.EMPTY, MediaSource.MediaPeriodId(Any()), 0L, bufferedMs * 1000, 1f, true, again, androidx.media3.common.C.TIME_UNSET)

    @Test fun aBroadcastThatStopsAgainWaitsLonger() {
        val control = BufferControl(); control.live = true; control.onPrepared(PlayerId.UNSET)
        fun starts(ms: Long, again: Boolean = true) = control.shouldStartPlayback(asked(ms, again))
        assertTrue(starts(1_600, again = false))
        assertFalse(starts(1_600)); assertTrue(starts(2_600))
        assertFalse(starts(2_600)); assertFalse(starts(4_900)); assertTrue(starts(5_100))
        assertFalse(starts(5_100)); assertTrue(starts(8_100)); assertFalse(starts(7_000)); assertTrue(starts(8_100))
        control.onPrepared(PlayerId.UNSET); assertFalse(starts(1_600)); assertTrue("another channel", starts(2_600))
        control.live = false; control.onPrepared(PlayerId.UNSET); repeat(4) { assertFalse(starts(1_600)); assertTrue("a movie", starts(2_600)) }
    }

    @Test fun aHeavyChannelDoesNotFillTheMemory() {
        val control = BufferControl(128 * 1024); control.onPrepared(PlayerId.UNSET)
        assertTrue(control.shouldContinueLoading(asked(5_000)))
        repeat(2) { control.allocator.allocate() }
        assertFalse(control.shouldContinueLoading(asked(5_000))); assertTrue("a little is always kept", control.shouldContinueLoading(asked(3_000)))
        assertTrue("it cannot get more, so it plays", control.shouldStartPlayback(asked(5_000, again = true)))
        val mb = 1024L * 1024; assertEquals(listOf(24, 48, 100), listOf(64, 192, 1024).map { (BufferControl.capFor(it * mb) / mb).toInt() })
    }

    @Test fun soundDelayMovesTheClock() {
        var position = 5_000_000L; var delay = 200_000L
        val plain = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(AudioSink::class.java)) { _, m, _ -> if (m.name == "getCurrentPositionUs") position else null } as AudioSink
        val sink = DelayedAudioSink(plain) { delay }
        assertEquals(5_200_000L, sink.getCurrentPositionUs(false)); delay = -300_000L; assertEquals(4_700_000L, sink.getCurrentPositionUs(false))
        position = AudioSink.CURRENT_POSITION_NOT_SET; assertEquals(position, sink.getCurrentPositionUs(false))
    }

    @Test fun softwareDecoderGoesFirstOnlyForVideo() {
        fun info(name: String, soft: Boolean, mime: String) = MediaCodecInfo.newInstance(name, mime, mime, null, !soft, soft, false, false, false)
        val v = listOf(info("hw", false, MimeTypes.VIDEO_H264), info("sw", true, MimeTypes.VIDEO_H264))
        assertEquals(listOf("sw", "hw"), softwareFirst(MimeTypes.VIDEO_H264, v).map { it.name })
        assertEquals(listOf("hw", "sw"), softwareFirst(MimeTypes.AUDIO_AAC, v).map { it.name })
    }
}
