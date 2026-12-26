package com.chosenplayer.tv

import com.chosenplayer.tv.telegram.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files

/**
 * Runs only in the build at GitHub, with the real library of Telegram and with the keys of the app. It goes up to the QR code
 * on the test servers of Telegram and leaves: nobody is signed in. The keys are never printed.
 */
class TelegramRealTest {
    @Test fun reachesTheCode() {
        assumeTrue(System.getenv("TELEGRAM_TEST_LIBRARY") != null)
        val folder = Files.createTempDirectory("telegram").toFile()
        val setup = TelegramSetup(
            apiId = System.getenv("TELEGRAM_TEST_API_ID").trim().toInt(),
            apiHash = System.getenv("TELEGRAM_TEST_API_HASH").trim(),
            folder = folder.resolve("telegram"),
            language = "he", device = "Test", appVersion = BuildConfig.VERSION_NAME, testServers = true
        )
        val client = TelegramClient(setup) { RealTelegramLibrary() }
        runBlocking {
            client.start(signIn = true)
            val state = withTimeoutOrNull(90_000) { client.login.first { it is TelegramLogin.Qr || it is TelegramLogin.Failed } }
            if (state is TelegramLogin.Failed) fail("Telegram answered: ${state.text}")
            assertTrue("Telegram did not answer, the state is ${client.login.value}", state is TelegramLogin.Qr)
            assertTrue((state as TelegramLogin.Qr).link.startsWith("tg://login?token="))
            client.cancelSignIn()
            assertNotNull("closing", withTimeoutOrNull(20_000) { client.login.first { it == TelegramLogin.Off } })
        }
        assertFalse(setup.folder.exists())
        folder.deleteRecursively()
    }
}
