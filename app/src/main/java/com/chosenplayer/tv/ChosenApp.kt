package com.chosenplayer.tv

import android.app.Application
import android.content.Context
import android.os.Build
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.chosenplayer.tv.player.FaultLog
import com.chosenplayer.tv.recording.RecordingCenter
import com.chosenplayer.tv.storage.SecretStore
import com.chosenplayer.tv.telegram.RealTelegramLibrary
import com.chosenplayer.tv.telegram.TelegramClient
import com.chosenplayer.tv.telegram.TelegramLibrary
import com.chosenplayer.tv.telegram.TelegramSetup
import java.io.File
import java.util.Locale

class ChosenApp : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        FaultLog.open(filesDir, BuildConfig.VERSION_NAME)
        val usual = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                FaultLog.addFault(error, "in ${thread.name}, ${memoryText()}")
                FaultLog.saveNow()
            }
            usual?.uncaughtException(thread, error)
        }
        LastClosing.look(this)
    }

    /** Logos and posters: a list shows many of them at once, on a device that also has to show a picture. */
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.12).build() }
        .diskCache { DiskCache.Builder().directory(File(cacheDir, "pictures")).maxSizeBytes(80L * 1024 * 1024).build() }
        // Many servers forbid keeping a logo, and then each of them is brought again whenever the list is scrolled
        .respectCacheHeaders(false)
        .bitmapFactoryMaxParallelism(2)
        .allowRgb565(true)
        .build()

    private var memoryLevel = 0

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // The levels of an app that is seen
        if (level !in 5..15 || level == memoryLevel) return
        memoryLevel = level
        FaultLog.add("the TV is short of memory ($level): ${memoryText(this)}")
        FaultLog.save()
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
