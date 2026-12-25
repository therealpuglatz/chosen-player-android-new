package com.chosenplayer.tv

import android.app.AlarmManager
import android.content.Context
import android.os.Looper
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.player.StreamRecorder
import com.chosenplayer.tv.recording.RecordingCenter
import com.chosenplayer.tv.recording.RecordingService
import com.chosenplayer.tv.storage.AppStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** A broadcast in about real speed. Every channel sends its own number. */
class SlowServer {
    val asked = CopyOnWriteArrayList<String>()
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val base = "http://127.0.0.1:${server.localPort}"
    init {
        thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                val s = server.accept()
                thread(isDaemon = true) { runCatching { s.use {
                    val r = s.getInputStream().bufferedReader(); val path = r.readLine().split(' ')[1]
                    while (r.readLine().isNotEmpty()) Unit
                    asked.add(path)
                    val out = s.getOutputStream()
                    if (path == "/list.m3u") {
                        val body = "#EXTM3U\n#EXTINF:-1 group-title=\"News\",One\n$base/live/1\n#EXTINF:-1 group-title=\"News\",Two\n$base/live/2\n".toByteArray()
                        out.write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray()); out.write(body); return@use
                    }
                    out.write("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nConnection: close\r\n\r\n".toByteArray())
                    val part = ByteArray(188 * 40) { if (it % 188 == 0) 0x47 else path.last().code.toByte() }
                    while (true) { out.write(part); Thread.sleep(20) }
                } } }
            }
        }
    }
    fun close() = server.close()
}

private fun waitFor(what: String, limitMs: Long = 12_000, test: () -> Boolean) {
    val end = System.nanoTime() + limitMs * 1_000_000
    while (!test()) { if (System.nanoTime() > end) fail("timeout: $what"); shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecorderTest {
    private val server = SlowServer()
    private val messages = CopyOnWriteArrayList<String>()
    private val recorder by lazy { StreamRecorder(RuntimeEnvironment.getApplication(), CoroutineScope(SupervisorJob() + Dispatchers.Default)).apply { freeBytes = { 10_000_000_000 }; onStatusMessage = { t, d -> messages.add("$t|$d") } } }
    @Before fun local() = listOf("http", "https").forEach { System.clearProperty("$it.proxyHost") }
    @After fun end() { recorder.stopRecording(); server.close() }
    private fun start(n: Int) = recorder.startRecording("s|$n", "Channel $n", "${server.base}/live/$n", emptyMap())

    @Test fun newRecordingIsNotTouchedByTheOldOne() {
        start(1); waitFor("first") { recorder.active.value.bytesWritten > 0 }
        val first = File(recorder.active.value.filePath)
        repeat(4) { start(2 + it % 2); Thread.sleep(150) }
        start(4); Thread.sleep(1_500)
        val now = recorder.active.value
        assertTrue(now.isRecording); assertEquals("s|4", now.channelKey); assertNull(now.error)
        val size = File(now.filePath).length(); Thread.sleep(500)
        assertTrue("still growing", File(now.filePath).length() > size)
        assertEquals('4'.code.toByte(), File(now.filePath).readBytes()[1])
        val old = first.length(); Thread.sleep(300); assertEquals("the old one is closed", old, first.length()); assertTrue(old > 0)
        recorder.stopRecording(); assertFalse(recorder.active.value.isRecording)
        assertEquals("only the last one is reported: $messages", 1, messages.size); assertTrue(messages[0].startsWith("Recording saved|Channel 4"))
    }

    @Test fun stopsBeforeTheStorageIsFull() {
        start(1); waitFor("runs") { recorder.active.value.bytesWritten > 0 }
        recorder.freeBytes = { 100_000_000 }
        assertFalse(recorder.hasRoom())
        waitFor("stopped") { !recorder.active.value.isRecording }
        assertEquals(StreamRecorder.NO_ROOM, recorder.active.value.error)
        assertTrue("what was recorded is kept", File(recorder.active.value.filePath).length() > 0)
        assertEquals(listOf("${StreamRecorder.NO_ROOM}|Channel 1"), messages.toList())
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScheduleTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val server = SlowServer()
    private val storage by lazy { AppStorage(app) }
    private val alarms get() = shadowOf(app.getSystemService(Context.ALARM_SERVICE) as AlarmManager)
    private var center: RecordingCenter? = null
    @Before fun local() {
        listOf("http", "https").forEach { System.clearProperty("$it.proxyHost") }
        storage.saveServers(listOf(ServerProfile(id = "s", name = "Test", type = SourceType.M3U, url = "${server.base}/list.m3u")))
    }
    @After fun end() { center?.stop(); server.close() }
    private fun new() = RecordingCenter(app).also { center = it; it.recorder.freeBytes = { 10_000_000_000 } }
    private val channels by lazy { kotlinx.coroutines.runBlocking { com.chosenplayer.tv.sources.M3uProvider("s", "${server.base}/list.m3u").run { connect(); getLiveChannels("*") } } }
    private fun item(n: Int, from: Long, to: Long) = channels[n - 1].let { ScheduledRecording(serverId = "s", channelId = it.id, channelKey = it.uniqueKey, channelName = it.name, programTitle = "Show $n", startUtcMs = from, endUtcMs = to) }

    @Test fun recordsWithoutTheAppAndEndsInTime() {
        val now = System.currentTimeMillis(); val c = new()
        val show = item(1, now + 600_000, now + 1_200_000)
        assertNull(c.add(show))
        assertEquals("the alarm comes before the start", show.startUtcMs - RecordingCenter.PREPARE_MS, alarms.nextScheduledAlarm!!.triggerAtMs)
        assertEquals("the same one twice", null, c.add(show.copy(id = "again"))); assertEquals(1, c.schedule.value.size)
        assertFalse(c.isBusy(now)); assertTrue(c.isBusy(show.startUtcMs - 60_000))
        c.check(show.startUtcMs - 60_000); assertFalse(c.recorder.active.value.isRecording)
        c.check(show.startUtcMs + 1_000)
        waitFor("recording") { c.recorder.active.value.bytesWritten > 0 }
        assertTrue(c.schedule.value.single().started)
        c.check(show.endUtcMs - 1_000); assertTrue(c.recorder.active.value.isRecording)
        c.check(show.endUtcMs); assertFalse(c.recorder.active.value.isRecording)
        assertTrue(c.schedule.value.isEmpty()); assertTrue(storage.loadScheduledRecordings().isEmpty())
        assertNull("no more alarms", alarms.nextScheduledAlarm)
    }

    @Test fun afterARestartItGoesOn() {
        val now = System.currentTimeMillis()
        storage.saveScheduledRecordings(listOf(item(1, now - 60_000, now + 600_000).copy(started = true)))
        val c = new(); c.check(now)
        waitFor("goes on") { c.recorder.active.value.bytesWritten > 0 }
        c.stop(); c.check(now + 30_000); shadowOf(Looper.getMainLooper()).idle()
        assertFalse("stopped by the user", c.recorder.active.value.isRecording); assertTrue(c.schedule.value.isEmpty())
    }

    @Test fun whatWasNotRecordedIsExplained() {
        val now = System.currentTimeMillis()
        storage.saveScheduledRecordings(listOf(item(1, now - 900_000, now - 300_000)))
        val c = new(); c.check(now)
        assertEquals(RecordingCenter.WAS_OFF, c.schedule.value.single().problem)
        c.cancel(c.schedule.value.single().id); assertTrue(c.schedule.value.isEmpty())

        val first = item(1, now - 1_000, now + 600_000); val second = item(2, now + 60_000, now + 500_000)
        c.add(first); assertEquals("told at once", first.id, c.add(second)!!.id)
        waitFor("first records") { c.recorder.active.value.isRecording }
        c.check(second.startUtcMs + 1_000); assertEquals(first.channelKey, c.recorder.active.value.channelKey)
        c.check(second.endUtcMs + 1_000)
        assertEquals(RecordingCenter.BUSY, c.schedule.value.single { it.id == second.id }.problem)
        assertTrue(c.recorder.active.value.isRecording)
        c.stop()

        val gone = item(1, now, now + 60_000).copy(id = "gone", channelId = "x", channelKey = "s|x")
        c.add(gone); waitFor("tried") { !c.recorder.active.value.isRecording && server.asked.count { it == "/list.m3u" } >= 3 }
        Thread.sleep(300); shadowOf(Looper.getMainLooper()).idle()
        c.check(now + 61_000); assertEquals(RecordingCenter.NO_CHANNEL, c.schedule.value.single { it.id == "gone" }.problem)
        c.check(now + 4L * 86_400_000); assertTrue("old notes go away", c.schedule.value.isEmpty())
    }

    @Test fun serviceStaysOnlyWhileSomethingIsRecorded() {
        val now = System.currentTimeMillis(); val c = ChosenApp.recordings(app).also { center = it }; c.recorder.freeBytes = { 10_000_000_000 }
        c.add(item(1, now - 1_000, now + 600_000)); waitFor("recording") { c.recorder.active.value.isRecording }
        assertEquals(RecordingService::class.java.name, shadowOf(app).nextStartedService.component!!.className)
        val service = Robolectric.buildService(RecordingService::class.java).create().startCommand(0, 1)
        val shadow = shadowOf(service.get()); assertNotNull(shadow.lastForegroundNotification); assertFalse(shadow.isStoppedBySelf)
        c.stop(); shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(6)); assertTrue(shadow.isStoppedBySelf)
        service.destroy()
    }
}

class ExitWhileRecordingTest : PlaybackBase() {
    @Test fun recordingGoesOnAfterTheAppIsClosed() {
        server.liveSeconds = 20.0
        val c = ChosenApp.recordings(RuntimeEnvironment.getApplication()); c.recorder.freeBytes = { 10_000_000_000 }
        vm.playChannel(ch(1)); awaitPlaying("first")
        vm.startRecordingChannel(ch(1)); await("records") { c.recorder.active.value.isRecording && vm.player.isBeingRecorded }
        val before = server.count("/live/1")
        activity.pause().stop().destroy()
        await("own connection") { server.count("/live/1") > before && c.recorder.active.value.bytesWritten > 0 }
        assertTrue(c.recorder.active.value.isRecording); assertNull(c.openApp)
        c.stop(); assertFalse(c.recorder.active.value.isRecording); assertTrue(c.recorder.files.value.isNotEmpty())
        note("recorded ${c.recorder.files.value.first().sizeBytes} bytes")
    }
}

class PinTest : PlaybackBase() {
    private val asked get() = vm.ui.value.showPinDialog
    private fun pin(p: String) { vm.submitPin(p); run(40) }
    @Test fun nothingLockedOpensWithoutTheCode() {
        vm.toggleLockCategory("s", ch(5).categoryId); assertEquals("a code is chosen first", "set_pin", vm.ui.value.pinDialogMode)
        pin("1234"); assertFalse(asked); vm.toggleLockVod(); vm.toggleLockChannel(ch(2))
        assertEquals(1, vm.ui.value.appSettings.lockedCategories.size); assertTrue(vm.ui.value.appSettings.parentalLockVod)
        vm.lockNow()

        val shown = vm.ui.value.nowPlaying   // the first channel of the list opens by itself
        fun refused(what: String, act: () -> Unit) { act(); assertTrue(what, asked); assertSame(what, shown, vm.ui.value.nowPlaying); vm.closePinDialog(); assertFalse(asked) }
        refused("channel of a locked group") { vm.playChannel(ch(5)) }
        refused("locked channel") { vm.playChannel(ch(2), goFullscreen = false) }
        refused("movie") { vm.playVod(movie()) }
        refused("movie details") { vm.openVodDetails(movie()); assertNull(vm.ui.value.vodDetailsItem) }
        val series = SeriesItem(serverId = "s", id = "x", name = "X")
        refused("series") { vm.openSeriesDetails(series); assertNull(vm.ui.value.seriesDetailsItem) }
        refused("episode") { vm.playEpisode(series, EpisodeItem(serverId = "s", seriesId = "x", seasonNumber = 1, episodeNumber = 1, id = "e", title = "E")) }
        refused("recording") { vm.startRecordingChannel(ch(5)) }
        refused("archive") { vm.openCatchupForChannel(ch(5)); assertFalse(vm.ui.value.showCatchupDialog) }
        refused("unlocking") { vm.toggleLockChannel(ch(2)) }; refused("removing the code") { vm.clearParentalPin() }; refused("new code") { vm.openSetPinDialog(); assertEquals("unlock", vm.ui.value.pinDialogMode) }
        refused("movies section") { vm.setSection(MainSection.VOD); assertEquals(MainSection.LIVE_TV, vm.ui.value.section) }
        assertEquals("1234", AppStorage(org.robolectric.RuntimeEnvironment.getApplication()).loadSettings().parentalPin)

        // Zapping passes over the locked one
        vm.playChannel(ch(1)); assertFalse(asked); vm.zapChannel(1); assertEquals("Channel 3", vm.ui.value.playingChannel!!.name); assertFalse(asked)

        // Guessing gets slower, also after the app was closed
        vm.playVod(movie()); repeat(4) { pin("000$it"); assertEquals("קוד PIN שגוי", vm.ui.value.pinError) }
        shoot("pin"); pin("0009"); assertTrue(vm.ui.value.pinError, vm.ui.value.pinError.contains("1")); pin("1234"); assertTrue("right, but too early", asked)
        assertTrue(AppStorage(org.robolectric.RuntimeEnvironment.getApplication()).loadSettings().pinBlockedUntilMs > System.currentTimeMillis())
        vm.updatePlayerSettings { it.copy(pinBlockedUntilMs = System.currentTimeMillis() - 1) }
        pin("1234"); assertFalse(asked); awaitPlaying("the movie that was asked for"); assertEquals("Movie m", vm.ui.value.nowPlaying!!.title)
        assertEquals(0, vm.ui.value.appSettings.pinFailures)

        // Leaving locks again, and what was playing does not come back by itself
        run(3_000); activity.pause().stop(); run(200); activity.restart().start().resume(); run(200)
        assertTrue(asked); assertNull(vm.ui.value.nowPlaying); assertFalse(vm.ui.value.isFullscreen)
        pin("1234"); awaitPlaying("back"); assertEquals("Movie m", vm.ui.value.nowPlaying!!.title); assertTrue(vm.ui.value.isFullscreen)
        vm.setFullscreen(false); vm.clearParentalPin(); assertFalse(asked)
        assertTrue(vm.ui.value.appSettings.run { parentalPin.isEmpty() && lockedCategories.isEmpty() && lockedChannels.isEmpty() && !parentalLockVod })
    }
}
