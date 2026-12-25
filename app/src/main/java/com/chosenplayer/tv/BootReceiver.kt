package com.chosenplayer.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.chosenplayer.tv.storage.AppStorage

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        // Creating it sets the alarm of the next scheduled recording again
        ChosenApp.recordings(context)
        val settings = AppStorage(context).loadSettings()
        if (!settings.autoStartOnBoot) return
        val launch = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(launch) }
    }
}
