package com.chosenplayer.tv

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.view.KeyEvent
import androidx.lifecycle.ViewModelProvider
import com.chosenplayer.tv.epg.GuideMemory
import com.chosenplayer.tv.epg.XmltvParser
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.player.FaultLog
import com.chosenplayer.tv.storage.AppStorage
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** The app fell while the last channel was playing, and is opened again. One test in a class: each needs a process of its own. */
abstract class AfterFaultBase : PlaceBase() {
    protected val app get() = RuntimeEnvironment.getApplication()
    protected val lists get() = server.count("/list.m3u")

    protected fun fallAndOpen(): Int {
        vm.playChannel(ch(2)); awaitPlaying("channel"); run(500)
        FaultLog.addFault(IllegalStateException("the outer one", IllegalArgumentException("the first reason")), "in main")
        FaultLog.saveNow()
        activity.pause().stop().destroy(); run(500)
        AppStorage(app).saveArchivePlace(ArchivePlace("s", "x", EpgProgram(1L, 2L, "Old"), 60_000L))
        val before = lists
        FaultLog.open(app.filesDir, "the next one"); LastClosing.look(app)
        activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        look("closed", 10); run(3_000)
        assertEquals("nothing is connected behind the screen", before, lists)
        val shown = FaultLog.aboutClosing(16, LastClosing.isFault)
        assertTrue("$shown", shown.any { "the first reason" in it } && shown.size == 16)
        return before
    }
    protected fun goneOn() {
        run(300); vm = ViewModelProvider(activity.get())[AppViewModel::class.java]
        assertNull(LastClosing.reason); assertEquals(ArchivePlace(), AppStorage(app).loadArchivePlace())
    }
}

class AfterFaultGoOnTest : AfterFaultBase() {
    @Test fun goesOnWithoutPlaying() {
        val before = fallAndOpen()
        key(KeyEvent.KEYCODE_DPAD_CENTER); goneOn()
        await("connected") { vm.ui.value.servers.single().connected }; assertTrue(lists > before)
        vm.dismissSplash(); look("closed-after"); run(2_000)
        assertNull("nothing plays by itself", vm.ui.value.nowPlaying); assertEquals(MainSection.LIVE_TV, vm.ui.value.section)
        // And the time after that it is as usual
        activity.pause().stop().destroy(); run(500)
        FaultLog.open(app.filesDir, "the third one"); LastClosing.look(app); assertNull(LastClosing.reason)
    }
}

class AfterFaultWithoutServerTest : AfterFaultBase() {
    @Test fun settingsAreReachedWithoutTheServer() {
        val before = fallAndOpen()
        press(left); key(KeyEvent.KEYCODE_DPAD_CENTER); goneOn()
        vm.dismissSplash(); run(70_000)
        assertEquals("not connected", before, lists); assertFalse(vm.ui.value.servers.single().busy); assertEquals(MainSection.SERVERS, vm.ui.value.section)
        vm.setSection(MainSection.SETTINGS); vm.openFaultReport(); await("the report") { vm.ui.value.faultReport != null }; vm.closeFaultReport()
        val text = faultReportText(app, vm.ui.value.appSettings, vm.ui.value.servers)
        assertTrue(text, text.contains("the first reason") && text.contains("are free on the device")); assertFalse(text.contains("127.0.0.1"))
        vm.connectServer("s"); await("connected when asked") { vm.ui.value.servers.single().connected }
    }
}

class FailingButtonTest : PlaceBase() {
    @Test fun aButtonThatFailsDoesNotCloseTheApp() {
        vm.programButton("${KeyEvent.KEYCODE_PROG_RED}", RemoteAction.PIP); vm.playChannel(ch(1)); awaitPlaying("channel")
        vm.onRequestPip = { throw IllegalStateException("no such place") }
        MainActivity.failsLoudly = false
        key(KeyEvent.KEYCODE_PROG_RED); awaitPlaying("goes on")
        assertTrue(FaultLog.text().contains("no such place"))
    }
}

/** What Android tells about the closings of the app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LastClosingTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val now = System.currentTimeMillis()

    private fun closed(code: Int, importance: Int = 100, atMs: Long = now, trace: String? = null) {
        val info = ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder().setReason(code).setImportance(importance).setTimestamp(atMs).setPss(300_000L).setDescription("told by the test")
        if (trace != null) info.setTraceInputStream(trace.byteInputStream())
        shadowOf(app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).addApplicationExitInfo(info.build())
    }
    private fun again(): String? { FaultLog.open(app.filesDir, "test"); LastClosing.look(app); return LastClosing.reason }

    @Test fun usualClosingsAreNotTold() {
        closed(ApplicationExitInfo.REASON_USER_REQUESTED); closed(ApplicationExitInfo.REASON_LOW_MEMORY, importance = 400); closed(ApplicationExitInfo.REASON_CRASH, atMs = now - 5 * 86_400_000L)
        assertNull(again())
        closed(ApplicationExitInfo.REASON_LOW_MEMORY); assertTrue(again()!!.contains("memory was full"))
    }

    @Test fun isToldUntilItWasSeen() {
        closed(ApplicationExitInfo.REASON_ANR, trace = "----- pid 5\n\"other\" prio=5\n  at not.this\n\n\"main\" prio=5\n  at com.example.Slow.work\n\n\"third\"\n  at nor.this")
        assertTrue(again()!!.contains("busy"))
        val lines = FaultLog.aboutClosing(16, LastClosing.isFault).joinToString("\n")
        assertTrue(lines, lines.contains("told by the test") && lines.contains("Slow.work")); assertFalse(lines, lines.contains("nor.this"))
        assertNotNull("the TV started the app without a screen", again()); assertTrue(FaultLog.aboutClosing(16, false).isNotEmpty())
        LastClosing.onScreen(app, true); LastClosing.onScreen(app, false); assertNotNull("left with Back", again())
        LastClosing.goOn(app, StartMode.NOTHING_PLAYS); assertEquals(StartMode.NOTHING_PLAYS, LastClosing.takeStartMode()); assertEquals(StartMode.USUAL, LastClosing.takeStartMode())
        assertNull(again())
    }

    @Test fun screenThatFailsIsNotShownAgain() {
        closed(ApplicationExitInfo.REASON_CRASH_NATIVE); assertNotNull(again()); LastClosing.onScreen(app, true)
        closed(ApplicationExitInfo.REASON_CRASH, atMs = now + 1_000L); assertNull(again()); assertNull(again())
        closed(ApplicationExitInfo.REASON_CRASH, atMs = now + 2_000L); assertNotNull(again())
    }

    @Test fun namesAreReadInANativeTrace() {
        val bytes = byteArrayOf(8, 1, 18) + "/system/lib/libstagefright.so".toByteArray() + byteArrayOf(0, 1) + "short".toByteArray() + byteArrayOf(2) + "nothing special".toByteArray() + byteArrayOf(3) + "Abort message: no memory".toByteArray()
        assertEquals(listOf("/system/lib/libstagefright.so", "Abort message: no memory"), LastClosing.wordsOf(bytes))
    }

    @After fun memoryIsRealAgain() { GuideMemory.usedForTests = null }

    @Test fun guideIsCutWhenTheMemoryIsFull() {
        val time = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val guide = buildString {
            append("<tv>")
            for (i in 0 until 5_000) append("<programme channel=\"c${i % 10}\" start=\"${time.format(Date(now + i / 10 * 300_000L))} +0000\" stop=\"${time.format(Date(now + (i / 10 + 1) * 300_000L))} +0000\"><title>P$i</title></programme>")
            append("</tv>")
        }.toByteArray()
        fun count() = XmltvParser.parseStream(guide.inputStream(), "test", "", 0).values.sumOf { it.programs.size }
        assertEquals(5_000, count())
        GuideMemory.usedForTests = 0.95f; val cut = count(); assertTrue("$cut", cut in 1_000..2_500)
    }
}
