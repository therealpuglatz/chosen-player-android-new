package com.chosenplayer.tv

import android.app.Application
import android.content.Context
import android.os.Build
import com.chosenplayer.tv.player.FaultLog
import com.chosenplayer.tv.recording.RecordingCenter
import com.chosenplayer.tv.storage.SecretStore
import com.chosenplayer.tv.telegram.RealTelegramLibrary
import com.chosenplayer.tv.telegram.TelegramClient
import com.chosenplayer.tv.telegram.TelegramLibrary
import com.chosenplayer.tv.telegram.TelegramSetup
import java.io.File
import java.util.Locale

class ChosenApp : Application() {
    override fun onCreate() {
        super.onCreate()
        FaultLog.open(filesDir, BuildConfig.VERSION_NAME)
        val usual = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                error.stackTraceToString().lines().take(40).forEach { FaultLog.add("closed by a fault: $it") }
                FaultLog.saveNow()
            }
            usual?.uncaughtException(thread, error)
        }
    }

    /** One for the whole app: the screens, the recording service and the alarms share it. */
    val recordings by lazy { RecordingCenter(this) }

    /** Null when the app was built without Telegram, or for a processor that has no library of it. */
    val telegram: TelegramClient? by lazy {
        val fake = telegramForTests
        val hasLibrary = File(applicationInfo.nativeLibraryDir.orEmpty(), "libtdjsonjava.so").exists()
        if (fake == null && (BuildConfig.TELEGRAM_API_ID == 0 || BuildConfig.TELEGRAM_API_HASH.isEmpty() || !hasLibrary)) return@lazy null
        TelegramClient(
            TelegramSetup(
                apiId = BuildConfig.TELEGRAM_API_ID,
                apiHash = BuildConfig.TELEGRAM_API_HASH,
                folder = File(noBackupFilesDir, "telegram"),
                language = Locale.getDefault().toLanguageTag(),
                device = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifEmpty { "Android TV" },
                appVersion = BuildConfig.VERSION_NAME,
                protect = SecretStore::protect,
                unprotect = SecretStore::unprotect
            )
        ) { fake ?: RealTelegramLibrary() }
    }

    companion object {
        internal var telegramForTests: TelegramLibrary? = null

        fun telegram(context: Context): TelegramClient? = (context.applicationContext as ChosenApp).telegram

        fun recordings(context: Context): RecordingCenter = (context.applicationContext as ChosenApp).recordings
    }
}
