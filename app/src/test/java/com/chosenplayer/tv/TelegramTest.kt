package com.chosenplayer.tv

import com.chosenplayer.tv.telegram.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** The connection to Telegram without the screen, against a small Telegram inside the test. */
class TelegramTest {
    private val folder = File(Files.createTempDirectory("telegram").toFile(), "telegram")
    private val fake = FakeTelegram()
    private fun newClient(at: FakeTelegram = fake) = TelegramClient(TelegramSetup(1, "h", folder, "he", "Test TV", "2.25", protect = { "locked:$it" }, unprotect = { it.removePrefix("locked:") })) { at }
    private val client = newClient()

    @After fun clean() { folder.parentFile!!.deleteRecursively() }

    private fun await(what: String, test: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!test()) { if (System.currentTimeMillis() > until) fail("timeout: $what, login=${client.login.value}, asked=${fake.asked.map { it.text("@type") }}"); Thread.sleep(5) }
    }

    private fun signIn() {
        client.start(signIn = true)
        await("code") { client.login.value is TelegramLogin.Qr }
        fake.scan()
        await("ready") { client.login.value == TelegramLogin.Ready && !client.chatsLoading.value }
    }

    @Test fun codePasswordAndLeaving() {
        fake.password = "secret"
        client.start(signIn = false)
        assertEquals("nothing runs before the viewer asks", 0, fake.asked.size)
        client.start(signIn = true)
        await("code") { client.login.value == TelegramLogin.Qr("tg://login?token=TEST-1") }
        fake.newCode()
        await("next code") { client.login.value == TelegramLogin.Qr("tg://login?token=TEST-2") }
        assertFalse(client.wasConnected)
        fake.scan()
        await("password") { client.login.value == TelegramLogin.Password("the cat") }
        client.sendPassword("wrong")
        await("wrong") { (client.login.value as? TelegramLogin.Password)?.wrong == true }
        client.sendPassword("secret")
        await("ready") { client.login.value == TelegramLogin.Ready }
        assertTrue(client.wasConnected)
        val setup = fake.last("setTdlibParameters")
        assertFalse(setup.flag("use_test_dc"))
        assertEquals(44, setup.text("database_encryption_key").length)
        assertTrue(File(folder, "key").readText().startsWith("locked:"))
        assertTrue(folder.walk().filter { it.isFile }.none { it.readText().contains("secret") })

        var left = 0
        client.onSignedOut = { left++ }
        client.signOut()
        await("off") { client.login.value == TelegramLogin.Off && left == 1 }
        assertFalse("nothing stays on the disk", folder.exists())
        assertTrue(client.chats.value.isEmpty())
        // And again from the beginning
        fake.password = ""
        signIn()
    }

    @Test fun cancelledCodeLeavesNothing() {
        client.start(signIn = true)
        await("code") { client.login.value is TelegramLogin.Qr }
        client.cancelSignIn()
        // Pressed again before the library finished closing
        client.start(signIn = true)
        await("closed") { fake.count("destroy") == 1 && fake.count("requestQrCodeAuthentication") == 2 && client.login.value is TelegramLogin.Qr }
        client.cancelSignIn()
        await("off") { client.login.value == TelegramLogin.Off }
        assertFalse(folder.exists())
        assertFalse(client.wasConnected)
    }

    @Test fun nextStartNeedsNoCode() {
        signIn()
        val key = fake.last("setTdlibParameters").text("database_encryption_key")
        // The app was closed and opened again
        val later = FakeTelegram().apply { signedIn = true }
        val again = newClient(later)
        assertTrue(again.wasConnected)
        runBlocking { again.ready() }
        assertEquals(TelegramLogin.Ready, again.login.value)
        assertEquals(key, later.last("setTdlibParameters").text("database_encryption_key"))
        assertEquals("no second code", 0, later.count("requestQrCodeAuthentication"))
    }

    @Test fun disconnectedFromThePhone() {
        signIn()
        var left = false
        client.onSignedOut = { left = true }
        fake.endFromPhone()
        await("off") { client.login.value == TelegramLogin.Off && left }
        assertFalse(client.wasConnected)
        try { runBlocking { client.ready() }; fail() } catch (e: TelegramError) { assertEquals(TelegramError.NOT_CONNECTED, e.text) }
    }

    @Test fun lostKeyAsksForTheCodeAgain() {
        folder.mkdirs(); File(folder, "signed-in").writeText("1"); File(folder, "key").writeText("locked:")
        fake.refuseSetup = 1
        client.start(signIn = true)
        await("code") { client.login.value is TelegramLogin.Qr }
        assertEquals(2, fake.count("setTdlibParameters"))
    }

    @Test fun missingLibraryIsSaid() {
        val broken = TelegramClient(TelegramSetup(1, "h", folder, "he", "TV", "1")) { throw UnsatisfiedLinkError("no") }
        broken.start(signIn = true)
        assertTrue(broken.login.value is TelegramLogin.Failed)
        broken.cancelSignIn()
        assertEquals(TelegramLogin.Off, broken.login.value)
    }

    @Test fun onlyChannelsGroupsAndSaved() {
        fake.chat(-1, "Movies", "channel", 50)
        fake.chat(-2, "Series", "supergroup", 90)
        fake.chat(-3, "Family", "group", 70)
        fake.chat(5, "Dana", "5", 99)
        fake.chat(-6, "Old", "channel", 10, "chatListArchive")
        fake.chat(77, "Me", "77", 0)
        signIn()
        await("chats") { client.chats.value.map { it.id } == listOf(77L, -2L, -3L, -1L, -6L) }
        assertEquals(TelegramChatKind.SAVED, client.chats.value[0].kind)
        // A new message moves a channel up at Telegram, but not under the hand of the viewer
        fake.move(-1, "chatListMain", 200)
        fake.update("""{"@type":"updateChatTitle","chat_id":-1,"title":"Movies 2"}""")
        await("title") { client.chats.value.any { it.title == "Movies 2" } }
        assertEquals(listOf(77L, -2L, -3L, -1L, -6L), client.chats.value.map { it.id })
        client.loadChats()
        await("sorted") { client.chats.value.map { it.id } == listOf(77L, -1L, -2L, -3L, -6L) }
        // The viewer left a group
        fake.move(-2, "chatListMain", 0)
        await("left") { client.chats.value.none { it.id == -2L } }
    }

    @Test fun videosAndFilesInOneOrder() {
        fake.chat(-1, "Movies", "channel", 50); fake.chat(5, "Dana", "5", 99)
        for (i in 1L..10L) fake.video(-1, i * 10, "Movie.$i.Name.mp4")
        for (i in 1L..8L) fake.video(-1, i * 10 + 5, if (i % 4 == 0L) "Film.$i.1080p.mkv" else "book$i.pdf", document = true)
        fake.video(-1, 7, "secret.mp4", more = ""","is_secret":true""")
        fake.video(5, 200, "Private.talk.mp4")
        signIn()
        runBlocking {
            val pager = TelegramPager(client, -1, "")
            val all = ArrayList<TelegramVideo>()
            while (pager.hasMore) all += pager.next(4)
            assertEquals(listOf(100L, 90, 85, 80, 70, 60, 50, 45, 40, 30, 20, 10), all.map { it.messageId })
            assertEquals(listOf(-1L), all.map { it.chatId }.distinct())
            assertEquals(listOf(85L, 45L), TelegramPager(client, -1, "film").next().map { it.messageId })
            // All the chats together, without the talks with people
            val everywhere = TelegramPager(client, 0, "")
            val found = ArrayList<TelegramVideo>()
            while (everywhere.hasMore) found += everywhere.next(5)
            assertEquals(all.map { it.messageId }, found.map { it.messageId })
        }
    }

    @Test fun names() {
        fun of(file: String, text: String = "") = TelegramNames.of(file, text).let { listOf(it.title, it.searchName, it.note) }
        assertEquals(listOf("The Matrix 1999 1080p BluRay x264", "The Matrix", "מטריקס"), of("The.Matrix.1999.1080p.BluRay.x264.mkv", "מטריקס\nתרגום מובנה"))
        assertEquals(listOf("Fauda S02E05 720p", "Fauda", ""), of("Fauda.S02E05.720p.mp4"))
        assertEquals(listOf("1917 2019 1080p", "1917", ""), of("1917.2019.1080p.mkv"))
        assertEquals(listOf("הסרט הגדול (2020)", "הסרט הגדול", ""), of("video_2024-01-02_10-20-30.mp4", "https://t.me/x\n@channel\nהסרט הגדול (2020)"))
        assertEquals(listOf("Dune Part Two", "Dune Part Two", ""), of("@MoviesChannel_Dune.Part.Two.mkv"))
        assertEquals(listOf("", "", ""), of("IMG_1234.MOV"))
        assertEquals(listOf("", "", ""), of("5f2b9c0de1a34f6789ab.mp4"))
    }

    // ==================== READING WHILE IT DOWNLOADS ====================

    private val mb = 1024L * 1024
    private fun byteAt(at: Long) = (at * 31 + at / 4096).toByte()
    private fun movie(size: Long) {
        fake.chat(-1, "Movies", "channel", 50)
        fake.media[9] = FakeTelegram.Media(9, size, ::byteAt)
        fake.video(-1, 10, "Big.mkv", file = 9, size = size, document = true)
    }
    private fun read(stream: TelegramStream, from: Long, length: Long) {
        val buffer = ByteArray(65_536)
        var at = from
        while (at < from + length) {
            val n = stream.read(at, buffer, 0, buffer.size)
            assertTrue(n > 0)
            for (i in 0 until n) if (buffer[i] != byteAt(at + i)) fail("wrong byte at ${at + i}")
            at += n
        }
    }

    @Test fun readsInAnyOrderAndKeepsTheDiskSmall() {
        val size = 150 * mb + 777
        movie(size)
        client.streams.freeBytes = { 60 * mb } // so 36 MB for the movie, and 9 MB ahead
        signIn()
        val stream = runBlocking { client.streams.prepare(TelegramLink(-1, 10)) }
        assertEquals(size, stream.size)
        read(stream, 0, 100_000)
        read(stream, size - 300_000, 300_000) // the index at the end of the file
        assertEquals(-1, stream.read(size, ByteArray(10), 0, 10))
        read(stream, 100_000, 100 * mb)
        read(stream, 20 * mb, 5 * mb) // back
        read(stream, 140 * mb, size - 140 * mb)
        assertTrue("on disk ${fake.mostOnDisk / mb} MB", fake.mostOnDisk <= 36 * mb)
        assertTrue(fake.deleted > 0)
        assertEquals(1, fake.count("viewMessages"))
        assertFalse(fake.last("viewMessages").flag("force_read"))
        val before = fake.deleted
        client.streams.release()
        await("deleted") { fake.deleted == before + 1 }
        assertTrue(File(folder, "files").listFiles().orEmpty().none { it.name.startsWith("part") })
    }

    @Test fun smallMovieIsReadOnceAndThenFromTheDisk() {
        movie(20 * mb)
        client.streams.freeBytes = { 10_000 * mb }
        signIn()
        val stream = runBlocking { client.streams.prepare(TelegramLink(-1, 10)) }
        read(stream, 0, 20 * mb)
        val asks = fake.count("downloadFile")
        read(stream, 3 * mb, 10 * mb)
        assertEquals(asks, fake.count("downloadFile"))
        assertEquals(0, fake.deleted)
    }

    @Test fun waitsForTheNetworkAndStopsWhenAsked() {
        movie(20 * mb)
        signIn()
        val stream = runBlocking { client.streams.prepare(TelegramLink(-1, 10)) }
        fake.filesFrozen = true
        var result: Any? = null
        val reader = kotlin.concurrent.thread { result = try { stream.read(0, ByteArray(10), 0, 10) } catch (e: Exception) { e } }
        Thread.sleep(400)
        assertNull("still waiting", result)
        reader.interrupt(); reader.join(2_000)
        assertTrue("$result", result is java.io.InterruptedIOException)
        // Comes back by itself
        val second = kotlin.concurrent.thread { result = try { stream.read(0, ByteArray(10), 0, 10) } catch (e: Exception) { e } }
        Thread.sleep(300)
        fake.filesFrozen = false
        second.join(9_000)
        assertEquals(10, result)
    }

    @Test fun reasonsInWords() {
        movie(20 * mb)
        signIn()
        client.streams.freeBytes = { 20 * mb }
        try { runBlocking { client.streams.prepare(TelegramLink(-1, 10)) }; fail() } catch (e: TelegramError) { assertEquals(TelegramError.NO_SPACE, e.text) }
        client.streams.freeBytes = { 10_000 * mb }
        fake.gone = setOf(10L)
        try { runBlocking { client.streams.prepare(TelegramLink(-1, 10)) }; fail() } catch (e: TelegramError) { assertEquals(TelegramError.GONE, e.text) }
        fake.silent = true
        try { runBlocking { client.ask("getMe", limitMs = 200) }; fail() } catch (e: IOException) { assertEquals(TelegramError.NO_ANSWER, e.message) }
    }
}
