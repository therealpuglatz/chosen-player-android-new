package com.chosenplayer.tv.backup

import com.chosenplayer.tv.model.AppSettings
import com.chosenplayer.tv.model.BackupBundle
import com.chosenplayer.tv.model.ServerProfile
import com.chosenplayer.tv.model.SourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class BackupTest {
    // Stands for the Keystore: each device reads only what it encrypted itself
    private class Device(val name: String) {
        fun protect(plain: String) = if (plain.isEmpty()) "" else "$name:$plain"
        fun unprotect(stored: String) = if (stored.startsWith("$name:")) stored.substringAfter(':') else ""
    }

    private val tv = Device("tv")
    private val newTv = Device("new")
    private val stalker = ServerProfile(id = "a", name = "שרת א", type = SourceType.STALKER, url = "http://a.test/c/", protectedMac = tv.protect("00:1A:79:00:00:01"))
    private val xtream = ServerProfile(id = "b", name = "B", url = "http://b.test", username = "user", protectedPassword = tv.protect("secret-pass"))
    private val m3u = ServerProfile(id = "c", type = SourceType.M3U, url = "http://c.test/list?password=in-address")
    private val bundle = BackupBundle(
        version = 3,
        exportedAtMs = 1234L,
        settings = AppSettings(language = "he", lastServerId = "b"),
        servers = listOf(stalker, xtream, m3u),
        favorites = setOf("a|1", "b|2")
    )

    private fun locked(password: String = "סיסמה טובה"): String =
        BackupFormat.lock(BackupFormat.withPortableSecrets(bundle, tv::unprotect), password)

    private fun box(text: String) = (BackupFormat.read(text) as BackupContent.Locked).box

    @Test
    fun pbkdf2MatchesPublishedVectors() {
        fun hex(iterations: Int) = BackupVault.pbkdf2Sha256("password".toByteArray(), "salt".toByteArray(), iterations)
            .joinToString("") { "%02x".format(it) }
        assertEquals("120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b", hex(1))
        assertEquals("c5e478d59288c841aa530db6845c4c8d962893a001ce4e11a4963873aa98134a", hex(4096))
    }

    @Test
    fun anotherDeviceGetsEverythingBack() {
        val opened = BackupFormat.unlock(box(locked()), "סיסמה טובה")!!
        val restored = BackupFormat.serversForThisDevice(opened, emptyList(), newTv::protect, newTv::unprotect)
        assertEquals(0, restored.missingSecrets)
        assertEquals("00:1A:79:00:00:01", newTv.unprotect(restored.servers[0].protectedMac))
        assertEquals("secret-pass", newTv.unprotect(restored.servers[1].protectedPassword))
        assertEquals(m3u, restored.servers[2])
        assertEquals(bundle.favorites, opened.favorites)
        assertEquals(bundle.settings, opened.settings)
        assertEquals("שרת א", restored.servers[0].name)
    }

    @Test
    fun fileShowsNothingWithoutThePassword() {
        val text = locked()
        listOf("secret-pass", "00:1A:79", "a.test", "in-address", "user", "favorites").forEach {
            assertFalse(it, text.contains(it))
        }
    }

    @Test
    fun wrongPasswordAndChangedFileAreRefused() {
        val good = box(locked())
        assertNull(BackupFormat.unlock(good, "wrong password"))
        assertNull(BackupFormat.unlock(good, ""))
        assertNull(BackupFormat.unlock(good.copy(createdAtMs = 9L), "סיסמה טובה"))
        assertNull(BackupFormat.unlock(good.copy(data = "A" + good.data.drop(1).reversed()), "סיסמה טובה"))
        assertNull(BackupFormat.unlock(good.copy(iterations = Int.MAX_VALUE), "סיסמה טובה"))
        assertNull(BackupFormat.unlock(good.copy(salt = "*"), "סיסמה טובה"))
    }

    @Test
    fun otherFilesAreNotBackups() {
        listOf("", "hello", "[]", "{}", "{\"Servers\":[],\"Settings\":{}}", "{\"format\":\"other\"}", "{\"format\":{}}", "{\"version\":2}").forEach {
            assertNull(it, BackupFormat.read(it))
        }
    }

    private val oldFile = "\uFEFF{\"version\":2,\"settings\":{},\"servers\":[" +
        "{\"id\":\"a\",\"type\":\"STALKER\",\"protectedMac\":\"tv:00:1A\"}," +
        "{\"id\":\"b\",\"protectedPassword\":\"tv:old\"},{\"id\":\"c\",\"type\":\"M3U\"}]}"

    private fun restoreOld(device: Device, current: List<ServerProfile>): RestoredServers {
        val old = (BackupFormat.read(oldFile) as BackupContent.Old).bundle
        return BackupFormat.serversForThisDevice(old, current, device::protect, device::unprotect)
    }

    @Test
    fun oldBackupWorksOnTheSameInstallation() {
        val r = restoreOld(tv, emptyList())
        assertEquals(0, r.missingSecrets)
        assertEquals("tv:old", r.servers[1].protectedPassword)
    }

    @Test
    fun oldBackupReportsLostPasswordsAndKeepsTheOnesThatWork() {
        assertEquals(2, restoreOld(newTv, emptyList()).missingSecrets)
        val r = restoreOld(newTv, listOf(ServerProfile(id = "b", protectedPassword = newTv.protect("typed again"))))
        assertEquals(1, r.missingSecrets)
        assertEquals("typed again", newTv.unprotect(r.servers[1].protectedPassword))
        assertEquals("", r.servers[0].protectedMac)
    }

    @Test
    fun passwordThatWasAlreadyUnreadableIsReported() {
        val portable = BackupFormat.withPortableSecrets(bundle, newTv::unprotect)
        val r = BackupFormat.serversForThisDevice(portable, emptyList(), newTv::protect, newTv::unprotect)
        assertEquals(2, r.missingSecrets)
    }

    private fun request(url: String, body: ByteArray? = null): Pair<Int, ByteArray> {
        val c = URL(url).openConnection() as HttpURLConnection
        if (body != null) {
            c.requestMethod = "POST"
            c.doOutput = true
            c.outputStream.use { it.write(body) }
        }
        val code = c.responseCode
        return code to ((if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes() } ?: ByteArray(0))
    }

    @Test
    fun phoneDownloadsTheFile() {
        val file = File.createTempFile("backup", ".json").apply { writeText(locked()) }
        val server = BackupTransferServer("he", file) { true }
        try {
            val url = server.start("127.0.0.1")
            assertTrue(String(request(url).second).contains("הורד את קובץ הגיבוי"))
            assertEquals(file.readText(), String(request("$url/file").second))
            repeat(20) { assertEquals(404, request("$url/file", ByteArray(300_000)).first) }
            val root = url.substringBeforeLast('/')
            assertEquals(404, request("$root/").first)
            assertEquals(404, request("$root/wrong1/file").first)
        } finally {
            server.stop()
            file.delete()
        }
    }

    @Test
    fun phoneUploadsTheFile() {
        var received = ""
        val server = BackupTransferServer("en", null) { text -> received = text; BackupFormat.read(text) != null }
        try {
            val url = server.start("127.0.0.1")
            assertEquals(404, request("$url/file").first)
            assertEquals(422, request("$url/file", "not a backup".toByteArray()).first)
            val previous = received
            assertEquals(422, request("$url/file", ByteArray(BackupManager.MAX_FILE_BYTES + 1)).first)
            assertEquals(previous, received)
            val big = locked() + " ".repeat(700_000)
            assertEquals(200, request("$url/file", big.toByteArray()).first)
            assertEquals(big, received)
        } finally {
            server.stop()
        }
    }
}
