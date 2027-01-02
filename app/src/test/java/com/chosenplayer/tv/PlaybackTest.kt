package com.chosenplayer.tv

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.KeyEvent
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.Player
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.player.NowPlaying
import com.chosenplayer.tv.storage.AppStorage
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** 4096 bytes of payload = exactly the PCM size of one AAC frame, so the pass-through test decoder keeps real time. 44100 Hz stereo. */
private const val FRAME = 4096 + 7
private const val FPS = 44100.0 / 1024
private const val PART_MS = 4_000L
private val frame = ByteArray(FRAME).also {
    it[0] = 0xFF.toByte(); it[1] = 0xF1.toByte(); it[2] = 0x50
    it[3] = (0x80 or (FRAME shr 11)).toByte(); it[4] = ((FRAME shr 3) and 0xFF).toByte()
    it[5] = (((FRAME and 7) shl 5) or 0x1F).toByte(); it[6] = 0xFC.toByte()
}

/** The same sound in an MPEG transport stream, as servers really send their archive. Every frame takes [SIZE] bytes, so any place in an hour can be made when it is asked for. */
private object Broadcast {
    private const val PACKETS = 25
    const val SIZE = PACKETS * 188
    const val LENGTH = (3600 * FPS).toLong() * SIZE
    private const val PMT = 0x100; private const val SOUND = 0x101
    private val payload = byteArrayOf(0, 0, 1, 0xC0.toByte(), 0, 0, 0x80.toByte(), 0x80.toByte(), 5, 0, 0, 0, 0, 0) + frame

    private fun crc(b: ByteArray): ByteArray { var c = -1; for (x in b) { c = c xor (x.toInt() shl 24); repeat(8) { c = if (c < 0) (c shl 1) xor 0x04C11DB7 else c shl 1 } }; return ByteArray(4) { (c shr (24 - 8 * it)).toByte() } }
    private fun table(id: Int, body: ByteArray): ByteArray { val s = byteArrayOf(id.toByte(), 0xB0.toByte(), (body.size + 4).toByte()) + body; return byteArrayOf(0) + s + crc(s) }
    private val pat = table(0, byteArrayOf(0, 1, 0xC1.toByte(), 0, 0, 0, 1, (0xE0 or (PMT shr 8)).toByte(), PMT.toByte()))
    private val pmt = table(2, byteArrayOf(0, 1, 0xC1.toByte(), 0, 0, (0xE0 or (SOUND shr 8)).toByte(), SOUND.toByte(), 0xF0.toByte(), 0, 0x0F, (0xE0 or (SOUND shr 8)).toByte(), SOUND.toByte(), 0xF0.toByte(), 0))
    private fun head(o: ByteArray, at: Int, pid: Int, flags: Int, count: Long) { o[at] = 0x47; o[at + 1] = (0x40.takeIf { flags and 0x40 != 0 } ?: 0).or(pid shr 8).toByte(); o[at + 2] = pid.toByte(); o[at + 3] = ((flags and 0x30) or (count % 16).toInt()).toByte() }

    fun block(n: Long): ByteArray {
        val o = ByteArray(SIZE) { -1 }; val pts = n * 1024 * 90_000 / 44_100
        head(o, 0, 0, 0x50, n); pat.copyInto(o, 4); head(o, 188, PMT, 0x50, n); pmt.copyInto(o, 192)
        val data = payload.copyOf()
        data[9] = (0x21 or ((pts shr 29).toInt() and 0x0E)).toByte(); data[10] = (pts shr 22).toByte(); data[11] = (((pts shr 14).toInt() and 0xFE) or 1).toByte(); data[12] = (pts shr 7).toByte(); data[13] = (((pts shl 1).toInt() and 0xFE) or 1).toByte()
        var from = 0
        for (i in 0 until PACKETS - 2) {
            val at = (i + 2) * 188; val left = data.size - from
            // The clock goes in the first packet, and the last one is filled up to its size
            val extra = if (i == 0) 8 else maxOf(0, 184 - left)
            head(o, at, SOUND, (if (i == 0) 0x40 else 0) or (if (extra > 0) 0x30 else 0x10), n * (PACKETS - 2) + i)
            if (extra > 0) { o[at + 4] = (extra - 1).toByte(); if (extra > 1) o[at + 5] = if (i == 0) 0x10 else 0 }
            if (i == 0) { o[at + 6] = (pts shr 25).toByte(); o[at + 7] = (pts shr 17).toByte(); o[at + 8] = (pts shr 9).toByte(); o[at + 9] = (pts shr 1).toByte(); o[at + 10] = (((pts and 1).toInt() shl 7) or 0x7E).toByte(); o[at + 11] = 0 }
            data.copyInto(o, at + 4 + extra, from, from + 184 - extra); from += 184 - extra
        }
        check(from == data.size); return o
    }
}

/** Pictures of the screens made by the tests, to look at by eye. */
val shotsFolder = File(System.getenv("SHOTS") ?: "build/test-shots").apply { mkdirs() }

class FakeServer {
    class Hit(val path: String, val range: Long, val socket: Socket) { @Volatile var open = true }
    val hits = CopyOnWriteArrayList<Hit>()
    @Volatile var down = false            // refuses everything by closing the socket
    @Volatile var code = mapOf<String, Int>()
    @Volatile var bodies = mapOf<String, String>()   // answers by the beginning of the path
    @Volatile var freeze = false          // keeps connections open without data
    @Volatile var liveSeconds = Double.MAX_VALUE  // closes a broadcast cleanly after that much material
    @Volatile var archiveSeconds: ((String) -> Double)? = null  // how much material there is behind a link of the archive
    @Volatile var archiveSeeks = true     // false: the archive comes without its length, so nobody can jump inside it
    @Volatile var asPlaylist: (Hit) -> Boolean = { false }  // an address of a channel that brings a list of parts (HLS)
    @Volatile var playlistHead = "HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\n"
    @Volatile var partBody: ((Long) -> ByteArray)? = null  // instead of parts with sound only
    @Volatile var archiveIsBroadcast = false  // the real format, where finding a place takes many requests
    @Volatile var archiveDelayMs = 0L         // how long the archive thinks before every answer
    @Volatile var silent: (Hit) -> Boolean = { false }  // connections that never get an answer
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val base = "http://127.0.0.1:${server.localPort}"
    val movieFrames = (3600 * FPS).toInt()

    init {
        thread(isDaemon = true) { while (!server.isClosed) runCatching { val s = server.accept(); s.sendBufferSize = 32_768; thread(isDaemon = true) { runCatching { serve(s) }; runCatching { s.close() } } } }
    }
    fun count(path: String) = hits.count { it.path.startsWith(path) }
    fun openNow(path: String) = hits.count { it.path.startsWith(path) && it.open }
    fun cut() { hits.forEach { h -> if (h.open) runCatching { h.socket.setSoLinger(true, 0); h.socket.close() } } }
    fun close() { runCatching { server.close() }; cut() }

    private fun serve(s: Socket) {
        val lines = generateSequence { s.getInputStream().readLine0() }.takeWhile { it.isNotEmpty() }.toList()
        val path = lines.first().split(' ')[1]
        val range = lines.firstOrNull { it.startsWith("Range:", true) }?.substringAfter("bytes=")?.substringBefore('-')?.toLong() ?: 0L
        val hit = Hit(path, range, s); hits.add(hit)
        val out = s.getOutputStream()
        try {
            if (down) return
            code[path]?.let { out.write("HTTP/1.1 $it X\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return }
            bodies.entries.firstOrNull { path.startsWith(it.key) }?.let { val b = it.value.toByteArray(); out.write("HTTP/1.1 200 OK\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray()); out.write(b); out.flush(); return }
            if (silent(hit)) { while (!s.isClosed && s.getInputStream().read() >= 0) Unit; return }
            if (asPlaylist(hit)) {
                // The provider sends the viewer on to another place, and the parts are written relative to it
                out.write("HTTP/1.1 302 Found\r\nLocation: $base/elsewhere/index\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return
            }
            if (path == "/elsewhere/index") {
                val first = android.os.SystemClock.uptimeMillis() / PART_MS
                val b = buildString {
                    append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:$first\n")
                    for (i in first until first + 6) append("#EXTINF:${PART_MS / 1000.0},\npart$i.ts\n")
                }.toByteArray()
                out.write("${playlistHead}Content-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray()); out.write(b); out.flush(); s.shutdownOutput(); Thread.sleep(100); return
            }
            if (path.startsWith("/elsewhere/part")) {
                val n = path.substringAfter("part").substringBefore('.').toLong()
                partBody?.let { val b = it(n); out.write("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray()); out.write(b); out.flush(); s.shutdownOutput(); Thread.sleep(100); return }
                val blocks = (n * PART_MS * FPS / 1000).toLong() until ((n + 1) * PART_MS * FPS / 1000).toLong()
                out.write("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nContent-Length: ${(blocks.last - blocks.first + 1) * Broadcast.SIZE}\r\nConnection: close\r\n\r\n".toByteArray())
                for (b in blocks) out.write(Broadcast.block(b)); out.flush(); s.shutdownOutput(); Thread.sleep(100); return
            }
            if (archiveIsBroadcast && path.startsWith("/timeshift")) { sendBroadcast(s, range); return }
            when {
                path == "/list.m3u" -> {
                    val body = buildString {
                        append("#EXTM3U\n")
                        for (i in 1..4) append("#EXTINF:-1 group-title=\"News\",Channel $i\n$base/live/$i\n")
                        append("#EXTINF:-1 group-title=\"Sport\",Sport 5\n$base/live/5\n#EXTINF:-1 group-title=\"Radio\" radio=\"true\",Radio 6\n$base/radio/6\n#EXTINF:-1 group-title=\"Files\",File 7\n$base/file/7\n")
                    }.toByteArray()
                    out.write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray()); out.write(body)
                }
                path.startsWith("/movie") || path.startsWith("/file") || archiveSeeks && path.startsWith("/timeshift") -> {
                    val frames = archiveSeconds?.takeIf { path.startsWith("/timeshift") }?.let { (it(path) * FPS).toInt() }
                    val total = (frames ?: if (path.startsWith("/file")) 200 else movieFrames).toLong() * FRAME
                    out.write(("HTTP/1.1 ${if (range > 0) "206 P" else "200 OK"}\r\nContent-Type: audio/aac\r\nAccept-Ranges: bytes\r\nContent-Range: bytes $range-${total - 1}/$total\r\n" +
                        "Content-Length: ${total - range}\r\nConnection: close\r\n\r\n").toByteArray())
                    var pos = range
                    while (pos < total) {
                        if (freeze) { Thread.sleep(5); if (s.isClosed) return; continue }
                        val o = (pos % FRAME).toInt(); out.write(frame, o, FRAME - o); pos += FRAME - o
                    }
                }
                else -> {
                    out.write("HTTP/1.1 200 OK\r\nContent-Type: audio/aac\r\nConnection: close\r\n\r\n".toByteArray())
                    var sent = 0
                    val seconds = archiveSeconds?.takeIf { path.startsWith("/timeshift") }?.invoke(path) ?: liveSeconds
                    while (sent / FPS < seconds) { if (freeze) { Thread.sleep(5); if (s.isClosed) return; continue }; out.write(frame); sent++ }
                }
            }
            out.flush(); s.shutdownOutput(); Thread.sleep(300)
        } finally { hit.open = false }
    }
    private fun sendBroadcast(s: Socket, range: Long) {
        val answerAt = android.os.SystemClock.uptimeMillis() + archiveDelayMs
        while (android.os.SystemClock.uptimeMillis() < answerAt) { Thread.sleep(1); if (s.isClosed) return }
        val out = s.getOutputStream(); val from = if (archiveSeeks) range else 0L
        out.write(("HTTP/1.1 ${if (from > 0) "206 P" else "200 OK"}\r\nContent-Type: video/mp2t\r\nConnection: close\r\n" +
            (if (archiveSeeks) "Accept-Ranges: bytes\r\nContent-Range: bytes $from-${Broadcast.LENGTH - 1}/${Broadcast.LENGTH}\r\nContent-Length: ${Broadcast.LENGTH - from}\r\n" else "") + "\r\n").toByteArray())
        var pos = from
        while (pos < Broadcast.LENGTH) { val o = (pos % Broadcast.SIZE).toInt(); out.write(Broadcast.block(pos / Broadcast.SIZE), o, Broadcast.SIZE - o); pos += Broadcast.SIZE - o }
        out.flush(); s.shutdownOutput(); Thread.sleep(300)
    }
    private fun java.io.InputStream.readLine0(): String? {
        val b = StringBuilder(); while (true) { val c = read(); if (c < 0) return if (b.isEmpty()) null else b.toString(); if (c == 10) return b.toString().trimEnd('\r'); b.append(c.toChar()) }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
abstract class PlaybackBase {
    @get:Rule val codecs = ShadowMediaCodecConfig.forAllSupportedMimeTypes()
    private val app get() = RuntimeEnvironment.getApplication()
    protected val server = FakeServer()
    protected lateinit var activity: ActivityController<MainActivity>
    protected lateinit var vm: AppViewModel
    protected val clock get() = android.os.SystemClock.uptimeMillis()
    protected val pState get() = vm.player.state.value
    protected val pos get() = vm.player.exoPlayer.currentPosition

    protected var step = 20L
    @Before fun start() {
        MainActivity.failsLoudly = true
        // Otherwise every animation frame moves the clock, and a spinner makes minutes pass in one step
        android.provider.Settings.Global.putFloat(app.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        // The library's test decoder drops audio, so time would never move: pass the bytes through instead
        val decoder = androidx.media3.exoplayer.mediacodec.MediaCodecUtil.getDecoderInfo("audio/mp4a-latm", false, false)!!.name
        org.robolectric.shadows.ShadowMediaCodec.addDecoder(decoder, org.robolectric.shadows.ShadowMediaCodec.CodecConfig(50_000, 50_000) { i, o -> o.put(i) })
        listOf("http", "https").forEach { System.setProperty("$it.proxyHost", "127.0.0.1"); System.setProperty("$it.proxyPort", "9") }
        val storage = AppStorage(app)
        storage.saveSettings(AppSettings(language = "he", languageChosenByUser = true, autoSyncEpg = false))
        storage.saveServers(listOf(ServerProfile(id = "s", name = "Test", type = SourceType.M3U, url = "${server.base}/list.m3u")))
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false); activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        vm = ViewModelProvider(activity.get())[AppViewModel::class.java]
        vm.dismissSplash()
        vm.connectServer("s")
        await("connected") { vm.ui.value.servers.single().connected }
        vm.setSection(MainSection.LIVE_TV); run(200)
    }
    @After fun end() { runCatching { vm.player.exoPlayer.stop() }; server.close() }

    /** Lets the app live for that long, faster than real time but slowly enough for the network threads. */
    protected fun run(ms: Long) { var left = ms; while (left > 0) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(step)); left -= step; trace(); Thread.sleep(2) } }
    private val history = ArrayDeque<String>(); private var last = ""
    private fun trace() {
        if (!::vm.isInitialized) return
        val e = vm.player.exoPlayer; val now = "exo=${e.playbackState} pwr=${e.playWhenReady} playing=${e.isPlaying} buf=${pState.isBuffering} rec=${pState.isReconnecting} err=${pState.errorMessage} n=${server.hits.size}"
        if (now != last) { last = now; history.add("${clock} pos=${e.currentPosition} $now"); if (history.size > 60) history.removeFirst() }
    }
    protected fun await(what: String, limitMs: Long = 60_000, test: () -> Boolean): Long {
        val from = clock
        while (!test()) { if (clock - from > limitMs) { println("RESULT TRACE for $what at $clock pos=$pos\n" + history.joinToString("\n") { "RESULT   $it" }); fail("timeout: $what") }; run(20) }
        return clock - from
    }
    protected fun awaitPlaying(what: String, limitMs: Long = 60_000) = await(what, limitMs) { vm.player.exoPlayer.isPlaying && vm.player.exoPlayer.playbackState == Player.STATE_READY }
    protected fun ch(i: Int) = vm.ui.value.servers.single().liveChannels[i - 1]
    protected fun note(s: String) = println("RESULT ${javaClass.simpleName}: $s")
    protected fun shoot(name: String) {
        val v = activity.get().window.decorView; val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b)); File(shotsFolder, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    protected fun key(code: Int) { activity.get().dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)); activity.get().dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code)); run(100) }
    protected fun movie(id: String = "m") = VodItem(serverId = "s", id = id, name = "Movie $id", streamUrl = "${server.base}/movie/$id")
    protected fun saved(id: String = "m") = AppStorage(app).loadWatchProgress()["s|vod|$id"]?.positionMs ?: -1L
}

class LiveCloseTest : PlaybackBase() {
    @Test fun serverClosesTheBroadcast() {
        server.liveSeconds = 12.0
        vm.playChannel(ch(2)); awaitPlaying("first")
        vm.onChannelFocused(ch(4))                       // only highlighted in the side list
        await("second connection") { server.count("/live/2") >= 2 }
        val t = awaitPlaying("plays again")
        note("reopened, +${t}ms, hits=${server.hits.map { it.path }}")
        assertEquals(0, server.count("/live/4"))
        assertEquals("Channel 2", vm.ui.value.playingChannel!!.name)
        // Zapping starts from what plays, and also works while another category is listed
        vm.zapChannel(1); assertEquals("Channel 3", vm.ui.value.playingChannel!!.name)
        vm.selectCategory("Sport"); vm.getDisplayedLiveChannels(); run(300)
        vm.zapChannel(1); assertEquals("Channel 4", vm.ui.value.playingChannel!!.name)
        vm.onChannelFocused(ch(1)); vm.setFullscreen(false)
        assertEquals("Channel 4", vm.ui.value.selectedChannel!!.name)
    }
}

class LiveOutageTest : PlaybackBase() {
    @Test fun serverIsDownForAWhile() {
        vm.playChannel(ch(1)); awaitPlaying("first"); run(10_000)
        server.down = true; server.cut()
        await("noticed", 250_000) { pState.isReconnecting }
        run(300); shoot("reconnecting")
        val before = server.count("/live/1"); run(20_000)
        val tries = server.count("/live/1") - before
        note("requests during 20s of outage: $tries"); assertTrue("$tries", tries in 1..12)
        assertNull(pState.errorMessage)
        server.down = false
        note("back after ${awaitPlaying("back", 45_000)}ms"); assertFalse(pState.isReconnecting)
        // The sleep timer or leaving must also stop a pending reconnect
        server.down = true; server.cut(); await("again", 250_000) { pState.isReconnecting }
        vm.setSection(MainSection.HOME); vm.setFullscreen(false); run(300)
        val n = server.count("/live"); server.down = false; run(40_000)
        assertEquals(n, server.count("/live")); assertNull(vm.ui.value.nowPlaying)
    }
}

class LiveFreezeTest : PlaybackBase() {
    @Test fun serverStopsSendingButKeepsTheConnection() {
        vm.playChannel(ch(1)); awaitPlaying("first"); run(3_000)
        server.freeze = true
        run(2_000); val kept = vm.player.exoPlayer.bufferedPosition - pos; val from = clock
        await("buffer is empty", 900_000) { vm.player.exoPlayer.playbackState == Player.STATE_BUFFERING }
        note("kept ${kept}ms in memory, empty after ${clock - from}ms at position $pos")
        val n = server.count("/live/1")
        val t = await("new connection", 30_000) { server.count("/live/1") > n }
        server.freeze = false
        note("frozen picture noticed after ${t}ms, plays after +${awaitPlaying("again")}ms")
        assertTrue("$t", t in 11_000..20_000)
    }
}

class LiveGiveUpTest : PlaybackBase() {
    @Test fun tellsTheViewerAndOkTriesAgain() {
        server.code = mapOf("/live/3" to 404)
        vm.playChannel(ch(3)); val quick = await("dead channel", 30_000) { pState.errorMessage != null }
        note("dead channel reported after ${quick}ms with ${server.count("/live/3")} requests"); assertTrue(server.count("/live/3") <= 24)
        vm.playChannel(ch(1)); awaitPlaying("good one"); run(9_000)
        server.down = true; server.cut()
        await("noticed", 250_000) { pState.isReconnecting }; step = 100L; val t = await("gives up", 900_000) { pState.errorMessage != null }; step = 20L
        note("gave up after ${t / 1000}s, message=${pState.errorMessage}, requests=${server.count("/live/1")}")
        assertTrue("$t", t in 540_000..660_000)
        run(500); shoot("lost")
        server.down = false; key(KeyEvent.KEYCODE_DPAD_CENTER)
        awaitPlaying("after OK"); assertEquals("Channel 1", vm.ui.value.playingChannel!!.name)
    }
}

class MovieTest : PlaybackBase() {
    @Test fun movieContinuesFromTheSamePlace() {
        vm.playVod(movie(), startPositionMs = 1_200_000L); awaitPlaying("resumed")
        assertTrue("$pos", pos in 1_190_000..1_215_000); run(6_000)
        assertTrue("range ${server.hits.last().range}", server.hits.last().range > 1_000_000)
        vm.player.seekBy(600_000L); awaitPlaying("after seek"); run(8_000)
        val before = pos
        server.down = true; server.cut()
        await("noticed", 250_000) { pState.isReconnecting }
        val stoppedAt = pos; run(9_000); server.down = false
        awaitPlaying("back", 60_000); run(6_000)
        note("cut near ${before / 1000}s, stopped ${stoppedAt / 1000}s, continues at ${pos / 1000}s, saved ${saved() / 1000}s")
        assertTrue("$stoppedAt $pos", pos in stoppedAt - 3_000..stoppedAt + 15_000)
        assertTrue("${saved()}", saved() >= before - 6_000)
        // Watching a recording afterwards must not touch the movie
        val rec = File(vm.recorder.recordingsDir, "rec.aac"); rec.outputStream().use { o -> repeat(4000) { o.write(frameCopy()) } }
        vm.setFullscreen(false); val kept = saved()
        vm.playRecording(RecordingFileItem(rec.absolutePath, rec.name, "Rec", rec.length(), 0L)); awaitPlaying("recording")
        // How far it gets in a fixed time depends on how busy the computer of the build is
        await("the recording goes on", 60_000) { pos > 11_000 }; assertTrue("${vm.ui.value.nowPlaying}", vm.ui.value.nowPlaying is NowPlaying.Recording)
        vm.setFullscreen(false); assertEquals(kept, saved())
    }
    private fun frameCopy() = ByteArray(FRAME).also { b -> b[0] = 0xFF.toByte(); b[1] = 0xF1.toByte(); b[2] = 0x50; b[3] = (0x80 or (FRAME shr 11)).toByte(); b[4] = ((FRAME shr 3) and 0xFF).toByte(); b[5] = (((FRAME and 7) shl 5) or 0x1F).toByte(); b[6] = 0xFC.toByte() }
}

class MovieRefusedTest : PlaybackBase() {
    @Test fun refusedLinkKeepsThePlace() {
        server.code = mapOf("/movie/m" to 403)
        vm.playVod(movie(), startPositionMs = 1_500_000L)
        await("refused", 20_000) { server.count("/movie/m") >= 3 }
        server.code = emptyMap(); awaitPlaying("opened"); run(6_000)
        note("opened at ${pos / 1000}s after ${server.count("/movie/m")} requests, saved ${saved() / 1000}s")
        assertTrue("$pos", pos in 1_490_000..1_520_000); assertTrue(saved() >= 1_490_000)
        vm.setFullscreen(false)
        // A radio station that fails must never open a TV channel
        server.code = mapOf("/radio/6" to 405); vm.onChannelFocused(ch(2)); vm.setSection(MainSection.RADIO); val liveBefore = server.count("/live")
        vm.playRadioStation(ch(6)); await("radio error", 60_000) { pState.errorMessage != null }
        assertEquals(liveBefore, server.count("/live")); note("radio: ${pState.errorMessage}")
        server.code = emptyMap(); vm.playRadioStation(ch(6)); awaitPlaying("radio works")
        // A plain file inside the list ends and does not start over forever
        vm.setSection(MainSection.LIVE_TV); vm.playChannel(ch(7)); awaitPlaying("file")
        await("file ended") { vm.player.exoPlayer.playbackState == Player.STATE_ENDED }; val n = server.count("/file/7"); run(30_000)
        assertEquals(n, server.count("/file/7")); assertNull(pState.errorMessage)
    }
}

class ReturnTest : PlaybackBase() {
    private fun leave() { activity.pause().stop(); assertEquals(androidx.lifecycle.Lifecycle.State.CREATED, activity.get().lifecycle.currentState); run(500) }
    private fun back() { activity.restart().start().resume(); run(200) }
    @Test fun leavingAndComingBack() {
        vm.playChannel(ch(3)); awaitPlaying("live"); run(2_000); val n = server.count("/live/3")
        leave(); await("connection closed", 5_000) { server.openNow("/live/3") == 0 }
        run(60_000); assertEquals(n, server.count("/live/3")); assertFalse(vm.player.exoPlayer.isPlaying)
        back(); val t = awaitPlaying("live again"); assertEquals(n + 1, server.count("/live/3")); assertTrue(vm.ui.value.isFullscreen)
        note("live returned after ${t}ms")

        vm.playVod(movie(), startPositionMs = 300_000L); awaitPlaying("movie"); run(5_000)
        val p = pos; leave(); run(30_000); assertFalse(vm.player.exoPlayer.isPlaying); val away = pos
        assertTrue(saved() >= p - 500); back(); awaitPlaying("movie again"); assertTrue("$p $away $pos", pos - away < 3_000)
        // Paused by the viewer: stays paused
        vm.player.togglePlayPause(); run(200); leave(); back(); run(3_000)
        assertFalse(vm.player.exoPlayer.isPlaying); assertNull(pState.errorMessage)
        vm.player.togglePlayPause(); awaitPlaying("play")
        // Left while the movie was still opening
        server.freeze = true; vm.playVod(movie("x"), startPositionMs = 900_000L); run(300); leave(); server.freeze = false; run(20_000)
        assertFalse(vm.player.exoPlayer.isPlaying); back(); awaitPlaying("movie x"); assertTrue("$pos", pos in 890_000..910_000)
        note("movie x opened at ${pos / 1000}s")
        // The server cut the paused movie while the app was hidden
        run(3_000); leave(); server.cut(); run(60_000); back(); awaitPlaying("after cut", 90_000); assertTrue("$pos", pos > 890_000)
    }
}

class SleepTimerTest : PlaybackBase() {
    @Test fun timerEndsPlaybackAndReturningStaysQuiet() {
        vm.playVod(movie(), startPositionMs = 300_000L); awaitPlaying("movie"); run(3_000)
        vm.setSleepTimerMinutes(1)
        assertTrue(vm.ui.value.sleepTimerEndMs - System.currentTimeMillis() in 55_000L..60_000L)
        run(3_000); assertNotNull(vm.ui.value.nowPlaying)
        // The timer follows the wall clock, which the simulated device does not move: bring its end closer
        val field = AppViewModel::class.java.getDeclaredField("_ui").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") val state = field.get(vm) as kotlinx.coroutines.flow.MutableStateFlow<AppUiState>
        state.value = state.value.copy(sleepTimerEndMs = System.currentTimeMillis() + 200L)
        await("timer finished", 60_000) { vm.ui.value.nowPlaying == null }
        assertFalse(vm.player.exoPlayer.isPlaying); assertFalse(vm.ui.value.isFullscreen); assertTrue(saved() >= 300_000L)
        val c = server.hits.size
        activity.pause().stop(); run(500); activity.restart().start().resume(); run(5_000)
        assertEquals(c, server.hits.size); assertNull(vm.ui.value.nowPlaying); assertFalse(vm.player.exoPlayer.isPlaying)
        note("stopped, and stayed quiet after returning")
    }
}

class MovieMissingTest : PlaybackBase() {
    @Test fun saysSoWithoutALongWait() {
        server.code = mapOf("/movie/gone" to 404)
        vm.playVod(movie("gone")); val ms = await("told", 20_000) { pState.errorMessage != null }
        note("told after ${ms}ms and ${server.count("/movie/gone")} requests"); assertEquals("The server does not have this file (404)", pState.errorMessage)
        assertTrue("${server.count("/movie/gone")}", server.count("/movie/gone") <= 4)
    }
}
