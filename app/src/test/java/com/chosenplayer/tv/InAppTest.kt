package com.chosenplayer.tv

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.lifecycle.ViewModelProvider
import com.chosenplayer.tv.backup.BackupStep
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.storage.AppStorage
import com.chosenplayer.tv.storage.SecretStore
import com.chosenplayer.tv.updates.ApkUpdateService
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.time.Duration

class InAppHebrewTest : InAppBase() { @Test fun roundInHebrew() = fullRound("he") }
class InAppEnglishTest : InAppBase() { @Test fun roundInEnglish() = fullRound("en") }
class InAppOldTest : InAppBase() { @Test fun oldBackupAndUnreadablePassword() = oldRound(); @Test fun updateFileIsChecked() = updateCheck() }

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
abstract class InAppBase {
    private val shots = shotsFolder
    private val app get() = RuntimeEnvironment.getApplication()

    @Before
    fun noInternet() {
        System.setProperty("http.proxyHost", "127.0.0.1"); System.setProperty("http.proxyPort", "9")
        System.setProperty("https.proxyHost", "127.0.0.1"); System.setProperty("https.proxyPort", "9")
    }

    private fun settle(ms: Long = 160) = repeat((ms / 16).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)); Thread.sleep(2) }
    private fun await(what: String, test: () -> Boolean) {
        repeat(600) { if (test()) return; shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1)); Thread.sleep(20) }
        fail("timeout: $what")
    }
    private fun shoot(view: View, name: String) {
        val b = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(b)); File(shots, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun seed(lang: String) = AppStorage(app).apply {
        saveSettings(AppSettings(language = lang, languageChosenByUser = true, autoSyncEpg = false, lastChannelByServer = mapOf("b" to "7")))
        saveServers(listOf(
            ServerProfile(id = "a", name = "Stalker A", type = SourceType.STALKER, url = "http://127.0.0.1:1/c/", protectedMac = SecretStore.protect("00:1A:79:AA:BB:CC")),
            ServerProfile(id = "b", name = "Xtream B", url = "http://127.0.0.1:1", username = "u", protectedPassword = SecretStore.protect("pw-b"))))
        saveFavorites(setOf("a|1")); saveWatchlist(listOf(WatchlistEntry(mediaKey = "b|vod|3", title = "Film")))
        saveEpgOverrides(mapOf("a|1" to EpgOverride("x.il", 30)))
    }

    private fun launch(): Pair<MainActivity, AppViewModel> {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val vm = ViewModelProvider(activity)[AppViewModel::class.java]
        vm.dismissSplash(); settle(); return activity to vm
    }

    private fun dialog(name: String) { settle(300); shoot(ShadowDialog.getLatestDialog().window!!.decorView, name) }

    fun fullRound(lang: String) {
        val storage = seed(lang)
        val (activity, vm) = launch()
        vm.setSection(MainSection.SETTINGS); settle(300); shoot(activity.window.decorView, "$lang-settings")
        vm.backup.startCreate(); dialog("$lang-1-create")
        vm.backup.create("good password")
        dialog("$lang-1b-busy")
        await("backup") { vm.backup.state.value.step == BackupStep.SAVED && !vm.backup.state.value.busy }
        dialog("$lang-2-saved")
        vm.backup.close(); settle()
        val file = storage.listBackupFiles().single()
        assertFalse(file.readText().contains("pw-b")); assertFalse(file.readText().contains("Stalker"))

        // As after a new installation
        app.filesDir.listFiles()!!.filter { it.name.endsWith(".json") }.forEach { assertTrue(it.name, it.delete()) }
        storage.saveSettings(AppSettings(language = lang, languageChosenByUser = true, autoSyncEpg = false))
        val (_, vm2) = launch()
        assertEquals(emptyList<Any>(), vm2.ui.value.servers.map { it.profile })
        vm2.backup.startRestore(); dialog("$lang-3-source")
        vm2.backup.receiveFromPhone(); dialog("$lang-4-receive")
        vm2.backup.startRestore(); vm2.backup.openFile(file)
        await("open") { vm2.backup.state.value.step == BackupStep.UNLOCK && !vm2.backup.state.value.busy }
        vm2.backup.unlock("bad password")
        await("refused") { vm2.backup.state.value.error.isNotEmpty() && !vm2.backup.state.value.busy }
        dialog("$lang-5-wrong")
        assertTrue(storage.loadServers().isEmpty())
        vm2.backup.unlock("good password")
        await("restored") { vm2.backup.state.value.step == null }
        assertEquals("Backup restored", vm2.backup.state.value.message)
        val saved = storage.loadServers()
        assertEquals("00:1A:79:AA:BB:CC", SecretStore.unprotect(saved[0].protectedMac))
        assertEquals("pw-b", SecretStore.unprotect(saved[1].protectedPassword))
        assertEquals("7", storage.loadSettings().lastChannelByServer["b"])
        assertEquals(setOf("a|1"), vm2.ui.value.favorites)
        assertEquals("Film", storage.loadWatchlist().single().title)
        assertEquals(30, storage.loadEpgOverrides()["a|1"]!!.offsetMinutes)
        assertEquals("a", vm2.ui.value.activeServerId)
        assertFalse(File(app.filesDir, "servers.json.tmp").exists())
    }


    fun oldRound() {
        val storage = seed("he")
        val (_, vm) = launch()
        val old = File(storage.backupsDir, "old.json")
        old.writeText("""{"version":2,"settings":{"language":"he","languageChosenByUser":true,"autoSyncEpg":false},"servers":[{"id":"z","name":"Z","type":"XTREAM","url":"http://127.0.0.1:1","protectedPassword":"ENC:AAAA"}]}""")
        vm.backup.startRestore(); vm.backup.openFile(old)
        await("old") { vm.backup.state.value.step == BackupStep.CONFIRM_OLD && !vm.backup.state.value.busy }
        dialog("he-6-old")
        vm.backup.confirmOld(); await("done") { vm.backup.state.value.step == null }
        assertEquals("1", vm.backup.state.value.detail)
        // A server restored by Android itself, with a password from another installation
        storage.saveServers(listOf(ServerProfile(id = "q", name = "Q", url = "http://127.0.0.1:1", protectedPassword = "ENC:AAAA")))
        val (_, vm2) = launch(); vm2.connectServer("q"); settle()
        assertFalse(vm2.ui.value.servers.single().busy)
        assertTrue(vm2.ui.value.statusBanner, vm2.ui.value.statusBanner.contains("אי אפשר לקרוא"))
        vm2.backup.startRestore(); val junk = File(storage.backupsDir, "junk.json").apply { writeText("{\"Servers\":[]}") }
        vm2.backup.openFile(junk); await("junk") { vm2.backup.state.value.error.isNotEmpty() }
        assertEquals("q", storage.loadServers().single().id)
    }

    fun updateCheck() {
        val check = ApkUpdateService::class.java.declaredMethods.single { it.name.startsWith("checkApk") }.apply { isAccessible = true }
        fun result(f: File) = try { check.invoke(ApkUpdateService, app, f); "accepted" } catch (e: InvocationTargetException) { e.targetException.message }
        val junk = File.createTempFile("junk", ".apk").apply { writeText("junk") }
        assertEquals("The downloaded file is not a valid app", result(junk))
    }
}