package com.chosenplayer.tv

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.view.KeyEvent
import com.chosenplayer.tv.player.NowPlaying
import com.chosenplayer.tv.telegram.*
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import java.io.ByteArrayOutputStream
import java.io.File

/** Telegram as the viewer sees it, with the remote. Each class has its own process, so they are small. */
abstract class TelegramScreenBase : PlaybackBase() {
    protected val fake = FakeTelegram().also { ChosenApp.telegramForTests = it }
    protected val app get() = RuntimeEnvironment.getApplication()
    protected val client get() = vm.telegram!!
    protected val page get() = vm.ui.value.telegramPage
    @After fun noTelegram() { ChosenApp.telegramForTests = null }

    protected val ok = KeyEvent.KEYCODE_DPAD_CENTER
    private val movieFrame = ByteArray(4096 + 7).also {
        it[0] = 0xFF.toByte(); it[1] = 0xF1.toByte(); it[2] = 0x50
        it[3] = (0x80 or (it.size shr 11)).toByte(); it[4] = ((it.size shr 3) and 0xFF).toByte()
        it[5] = (((it.size and 7) shl 5) or 0x1F).toByte(); it[6] = 0xFC.toByte()
    }

    /**
     * The marking of the first item waits in real time, and not by the clock of the test. Here nothing draws by itself,
     * and a grid has no items before it is drawn.
     */
    protected fun settle() = repeat(9) {
        val view = activity.get().window.decorView
        view.draw(Canvas(Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)))
        Thread.sleep(80); run(60)
    }

    protected fun fill() {
        fake.pageSize = 30
        fake.chat(77, "Me", "77", 0)
        fake.chat(-1, "סרטים חדשים 2025", "channel", 99); fake.chat(-2, "Series HD", "channel", 98)
        fake.chat(-3, "המשפחה", "group", 97); fake.chat(-4, "קולנוע ישראלי", "supergroup", 96)
        for (i in 5..24) fake.chat(-i.toLong(), "ערוץ מספר $i", if (i % 3 == 0) "group" else "channel", 90L - i)
        listOf(0xFF7A2E3B, 0xFF24506B, 0xFF3F6B3A, 0xFF6B5524).forEachIndexed { i, color ->
            val picture = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888).also { Canvas(it).drawColor(color.toInt()) }
            fake.pictures[100 + i] = ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        }
        val size = 60_000L * movieFrame.size
        fake.media[9] = FakeTelegram.Media(9, size) { movieFrame[(it % movieFrame.size).toInt()] }
        for (i in 1L..30L) fake.video(-1, i, "Some.Movie.$i.2021.1080p.mkv", "סרט מספר $i\nתרגום מובנה", file = 9, size = size, picture = 100 + (i % 5).toInt().coerceAtMost(3), document = i % 3 == 0L)
        fake.video(-2, 40, "Fauda.S02E05.720p.mp4", file = 9, size = size)
    }

    protected fun openTelegram() { vm.setSection(MainSection.TELEGRAM); settle() }
    protected fun signedIn() {
        fill()
        openTelegram(); key(ok)
        await("code") { client.login.value is TelegramLogin.Qr }
        fake.scan()
        await("chats") { client.login.value == TelegramLogin.Ready && client.chats.value.size == 25 && !client.chatsLoading.value }
        settle()
    }
}

class TelegramSignInTest : TelegramScreenBase() {
    private fun codeOnScreen(name: String): String {
        shoot(name)
        val picture = BitmapFactory.decodeFile(File(shotsFolder, "$name.png").path)
        val pixels = IntArray(picture.width * picture.height).also { picture.getPixels(it, 0, picture.width, 0, 0, picture.width, picture.height) }
        return QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(picture.width, picture.height, pixels)))).text
    }

    @Test fun codeOnTheScreenThenPassword() {
        fake.password = "1234"
        openTelegram()
        shoot("telegram-1-connect")
        assertEquals("nothing runs before the button", 0, fake.asked.size)
        key(ok)
        await("code") { client.login.value is TelegramLogin.Qr }; settle()
        assertEquals("tg://login?token=TEST-1", codeOnScreen("telegram-2-code"))
        // "Cancel" is marked, and not the menu
        key(ok)
        await("cancelled") { client.login.value == TelegramLogin.Off }; settle()
        key(ok)
        await("code after cancelling") { client.login.value == TelegramLogin.Qr("tg://login?token=TEST-2") }; run(300)
        fake.newCode()
        await("next") { client.login.value == TelegramLogin.Qr("tg://login?token=TEST-3") }; run(300)
        assertEquals("tg://login?token=TEST-3", codeOnScreen("telegram-2-code-b"))
        // Going to another screen closes the way in
        vm.setSection(MainSection.HOME)
        await("closed") { client.login.value == TelegramLogin.Off }
        assertEquals(2, fake.count("destroy"))
        openTelegram(); key(ok)
        await("code again") { client.login.value is TelegramLogin.Qr }
        fake.scan()
        await("password") { client.login.value is TelegramLogin.Password }; settle()
        client.sendPassword("0000")
        await("wrong") { (client.login.value as? TelegramLogin.Password)?.wrong == true }; run(300)
        shoot("telegram-3-password")
        client.sendPassword("1234")
        await("ready") { client.login.value == TelegramLogin.Ready }
        vm.setSection(MainSection.HOME); run(300)
        assertEquals("stays connected on other screens", TelegramLogin.Ready, client.login.value)
        assertEquals(2, fake.count("destroy"))
    }
}

class TelegramRemoteTest : TelegramScreenBase() {
    @Test fun marksTheChatsAfterTheCode() {
        signedIn()
        shoot("telegram-remote")
        // Two to the side of "all the videos": saved messages, and then the first channel
        key(KeyEvent.KEYCODE_DPAD_LEFT); key(KeyEvent.KEYCODE_DPAD_LEFT); run(300); key(ok)
        await("page") { page != null }
        assertEquals(-1L, page!!.chatId)
    }
}

class TelegramPlayTest : TelegramScreenBase() {
    @Test fun fromTheChannelToThePicture() {
        fake.ads = """{"@type":"sponsoredMessages","messages":[{"@type":"sponsoredMessage","message_id":900,"is_recommended":false,"title":"חנות הספרים","button_text":"לפרטים","sponsor":{"@type":"advertisementSponsor","url":"https://t.me/example"},"content":{"@type":"messageText","text":{"@type":"formattedText","text":"ספרים חדשים בכל שבוע"}}}]}"""
        signedIn()
        shoot("telegram-4-chats")
        vm.openTelegramChat(client.chats.value.single { it.id == -1L })
        await("videos", 10_000) { page?.videos?.isNotEmpty() == true && page?.loading == false }
        assertEquals(-1L, page!!.chatId)
        await("ad") { page?.ad != null }; settle()
        shoot("telegram-5-videos")
        assertEquals("messageSourceChatHistory", fake.last("viewMessages").obj("source")!!.text("@type"))
        assertEquals((30L downTo 7L).toList(), page!!.videos.take(24).map { it.messageId })
        key(ok)
        awaitPlaying("movie")
        val movie = vm.ui.value.nowPlaying as NowPlaying.Movie
        assertEquals("Some Movie 30 2021 1080p", movie.item.name)
        assertEquals("Some Movie 30", movie.item.originalName)
        assertTrue(movie.item.posterUrl, movie.item.posterUrl.startsWith("file://") && movie.item.posterUrl.endsWith("picture100.jpg"))
        await("position", 120_000) { pos > 20_000 }
        // Far ahead, where nothing was brought yet
        val asks = fake.count("downloadFile")
        vm.player.seekBy(20 * 60_000L); run(300)
        awaitPlaying("after a jump"); await("moved") { pos > 1_232_000L }
        assertTrue(fake.count("downloadFile") > asks)
        // Away from the TV
        activity.pause().stop(); run(300)
        assertEquals("networkTypeNone", fake.last("setNetworkType").obj("type")!!.text("@type"))
        activity.start().resume(); run(300)
        assertEquals("networkTypeOther", fake.last("setNetworkType").obj("type")!!.text("@type"))
        awaitPlaying("back")
        val deleted = fake.deleted
        vm.onBack(); settle()
        assertNull(vm.ui.value.nowPlaying)
        await("file deleted") { fake.deleted > deleted }
        val key = movie.item.uniqueKey
        val saved = vm.ui.value.watchProgress[key]!!
        assertTrue("saved ${saved.positionMs}", saved.positionMs > 1_225_000L)
        shoot("telegram-6-after")

        // From the home screen, without opening Telegram
        vm.setSection(MainSection.HOME); run(500)
        shoot("telegram-7-home")
        vm.resumeFromEntry(saved)
        awaitPlaying("resumed"); assertTrue("at $pos", pos >= saved.positionMs - 1_000)
        vm.openCurrentInExternalPlayer(); run(100)
        assertNotNull("plays on", vm.ui.value.nowPlaying)
        vm.onBack(); run(300)

        // Back from the videos to the chats, and to the same channel
        vm.setSection(MainSection.TELEGRAM); settle()
        assertEquals(-1L, page?.chatId)
        vm.onBack(); settle()
        assertNull(page); assertEquals(MainSection.TELEGRAM, vm.ui.value.section)
        shoot("telegram-8-back")
        key(ok); run(300)
        assertEquals("the same channel is marked", -1L, page?.chatId)
    }
}

class TelegramRefuseTest : TelegramScreenBase() {
    @Test fun problemsAndLeaving() {
        signedIn()
        vm.openTelegramChat(null); await("all") { page?.loading == false }; settle()
        assertEquals(31, page!!.videos.size + if (page!!.hasMore) 31 - page!!.videos.size else 0)
        shoot("telegram-9-all")
        vm.searchTelegram("fauda"); await("search") { page?.loading == false && page?.videos?.size == 1 }
        // The subtitles look for the series, and not for a movie that was chosen before
        vm.playTelegram(page!!.videos.single()); awaitPlaying("episode")
        vm.openSubtitlesSearch(); run(100)
        assertEquals("Fauda · S02E05", vm.ui.value.subtitleHeaderContext)
        vm.closeSubtitlesDialog()
        await("position") { pos > 12_000 }
        vm.onBack(); run(300)
        assertTrue(vm.ui.value.watchProgress.values.any { it.serverId == "telegram" })

        // Deleted at Telegram meanwhile
        fake.gone = setOf(40L)
        vm.playTelegram(page!!.videos.single())
        await("reason") { pState.errorMessage != null }; run(200)
        assertTrue("${pState.errorMessage}", pState.errorMessage!!.contains("כבר לא נמצא בטלגרם"))
        shoot("telegram-10-gone")
        vm.onBack(); run(300)
        vm.searchTelegram("nothing like this"); await("empty") { page?.loading == false }; run(300)
        shoot("telegram-11-empty")

        vm.askToDisconnectTelegram(); run(300)
        assertEquals(TelegramLogin.Ready, client.login.value)
        vm.confirmDelete()
        await("off") { client.login.value == TelegramLogin.Off }; run(500)
        assertTrue(vm.ui.value.watchProgress.values.none { it.serverId == "telegram" })
        assertNull(page)
        assertFalse(File(app.noBackupFilesDir, "telegram").exists())
        shoot("telegram-12-left")

        // Behind the code of the parents, like the movies
        vm.submitPinForTests("4321"); vm.toggleLockVod(); vm.lockNow()
        vm.setSection(MainSection.TELEGRAM); run(100)
        assertTrue(vm.ui.value.showPinDialog)
        assertNotEquals(MainSection.TELEGRAM, vm.ui.value.section)
    }

    private fun AppViewModel.submitPinForTests(pin: String) { openSetPinDialog(); submitPin(pin) }
}
