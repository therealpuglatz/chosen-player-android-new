package com.chosenplayer.tv

import android.app.Application
import android.content.Context
import com.chosenplayer.tv.recording.RecordingCenter

class ChosenApp : Application() {
    /** One for the whole app: the screens, the recording service and the alarms share it. */
    val recordings by lazy { RecordingCenter(this) }

    companion object {
        fun recordings(context: Context): RecordingCenter = (context.applicationContext as ChosenApp).recordings
    }
}
