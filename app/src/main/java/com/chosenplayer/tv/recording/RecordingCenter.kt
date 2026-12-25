package com.chosenplayer.tv.recording

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.ContextCompat
import com.chosenplayer.tv.model.ChannelItem
import com.chosenplayer.tv.model.ScheduledRecording
import com.chosenplayer.tv.player.ChosenExoPlayer
import com.chosenplayer.tv.player.StreamRecorder
import com.chosenplayer.tv.sources.SourceProvider
import com.chosenplayer.tv.sources.createProvider
import com.chosenplayer.tv.storage.AppStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * Recordings live here and not in the screens, so they go on after the app is closed and can start while it is closed.
 * Everything except the network runs on the main thread. Somebody has to call [check] every few seconds: the open app, or
 * [RecordingService] when the app is closed.
 */
class RecordingCenter(private val context: Context) {
    companion object {
        /** Time to connect to the server before the program starts. */
        const val PREPARE_MS = 90_000L
        private const val RETRY_MS = 20_000L
        private const val KEEP_PROBLEMS_MS = 3L * 86_400_000L
        const val MANUAL_LIMIT_MS = 6L * 3_600_000L

        // Texts are keys of Loc
        const val WAS_OFF = "The app or the TV was off"
        const val IN_PART = "Only a part was recorded"
        const val BUSY = "Another channel was being recorded"
        const val NO_CHANNEL = "The channel is no longer on the server"
    }

    /** The open app: it is already connected to the servers, and may be playing the channel that has to be recorded. */
    interface OpenApp {
        val player: ChosenExoPlayer
        fun provider(serverId: String): SourceProvider?
        /** A second connection at the same moment would spoil the first one. */
        fun isConnecting(serverId: String): Boolean
    }

    var openApp: OpenApp? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val storage = AppStorage(context)
    private val ownProviders = HashMap<String, SourceProvider>()
    private var opening: Job? = null
    private var openingId: String? = null
    private var preparing: Job? = null

    /** The scheduled recording that is running now. */
    private var runningId: String? = null
    private val retryAt = HashMap<String, Long>()
    private val lastProblem = HashMap<String, String>()

    val recorder = StreamRecorder(context, scope).apply { customDirPath = storage.loadSettings().recordingFolderPath }

    // A recording that was cut together with the app goes on from here
    private val _schedule = MutableStateFlow(storage.loadScheduledRecordings().map { it.copy(started = false) })
    val schedule: StateFlow<List<ScheduledRecording>> = _schedule

    init {
        scope.launch {
            recorder.active.map { it.isRecording }.distinctUntilChanged().collect { if (it) startService() }
        }
        planAlarm(System.currentTimeMillis())
    }

    // ==================== LIST ====================

    /** Returns another scheduled recording at the same time, if there is one. */
    fun add(item: ScheduledRecording): ScheduledRecording? {
        val list = _schedule.value
        if (list.any { it.channelKey == item.channelKey && it.startUtcMs == item.startUtcMs && it.problem.isEmpty() }) return null
        val overlap = list.firstOrNull { it.problem.isEmpty() && it.startUtcMs < item.endUtcMs && item.startUtcMs < it.endUtcMs }
        save((list + item).sortedBy { it.startUtcMs })
        check()
        return overlap
    }

    fun cancel(id: String) {
        if (id == runningId) {
            stop()
            return
        }
        if (id == openingId) opening?.cancel()
        save(_schedule.value.filterNot { it.id == id })
    }

    fun renameChannels(moved: (String) -> String) = save(
        _schedule.value.map { it.copy(channelKey = moved(it.channelKey), channelId = moved(it.channelKey).substringAfter('|')) }
    )

    private fun save(list: List<ScheduledRecording>) {
        if (list == _schedule.value) return
        _schedule.value = list
        storage.saveScheduledRecordings(list)
        planAlarm(System.currentTimeMillis())
    }

    // ==================== RECORDING ====================

    /** Records from the open player when it shows this channel, because many servers allow one connection. */
    suspend fun record(channel: ChannelItem, provider: SourceProvider, userAgent: String) {
        if (!recorder.hasRoom()) throw IOException(StreamRecorder.NO_ROOM)
        val player = openApp?.player?.takeIf { it.canAttachLiveTap(channel.uniqueKey) }
        val (url, headers) = if (player != null) player.currentUrl to emptyMap() else provider.resolveLiveUrl(channel)
        recorder.startRecording(
            channelKey = channel.uniqueKey,
            channelName = channel.name,
            streamUrl = url,
            headers = headers,
            customUserAgent = userAgent,
            livePlayer = player,
            urlRefresher = { provider.resolveLiveUrl(channel) }
        )
    }

    /** Asked by the user, instead of whatever is recorded now. */
    suspend fun recordNow(channel: ChannelItem, provider: SourceProvider, userAgent: String) {
        opening?.cancel()
        record(channel, provider, userAgent)
        val replaced = runningId ?: return
        runningId = null
        save(_schedule.value.map { if (it.id == replaced) it.copy(started = false, problem = IN_PART) else it })
    }

    /** Stopped by the user: a scheduled recording must not start again by itself. */
    fun stop() {
        opening?.cancel()
        val id = runningId
        runningId = null
        recorder.stopRecording()
        if (id != null) save(_schedule.value.filterNot { it.id == id })
    }

    fun check(now: Long = System.currentTimeMillis()) {
        val active = recorder.active.value
        val isOpening = opening?.isActive == true
        var list = _schedule.value

        val running = list.firstOrNull { it.id == runningId }
        if (running != null) {
            if (now >= running.endUtcMs) {
                runningId = null
                opening?.cancel()
                recorder.stopRecording()
            } else if (!active.isRecording && !isOpening) {
                // The broadcast broke in the middle
                runningId = null
                lastProblem[running.id] = active.error?.takeIf { it == StreamRecorder.NO_ROOM } ?: IN_PART
                retryAt[running.id] = now + RETRY_MS
                list = list.map { if (it.id == running.id) it.copy(started = false) else it }
            }
        } else if (active.isRecording && now - active.startedAtMs > MANUAL_LIMIT_MS) {
            recorder.stopRecording()
        }

        list = list.mapNotNull {
            when {
                it.endUtcMs > now -> it
                it.started -> null
                it.problem.isEmpty() -> it.copy(problem = lastProblem.remove(it.id) ?: WAS_OFF)
                else -> it.takeIf { now - it.endUtcMs < KEEP_PROBLEMS_MS }
            }
        }
        save(list)

        val due = list.firstOrNull { !it.started && it.problem.isEmpty() && it.startUtcMs <= now && it.endUtcMs > now && now >= (retryAt[it.id] ?: 0L) }
        if (due != null && !isOpening && openApp?.isConnecting(due.serverId) != true) {
            val busyWith = recorder.active.value.takeIf { it.isRecording }?.channelKey
            when (busyWith) {
                null -> open(due)
                // The user already records this channel: from now on it ends with the program
                due.channelKey -> markStarted(due)
                else -> lastProblem.putIfAbsent(due.id, BUSY)
            }
        }
        list.firstOrNull { !it.started && it.problem.isEmpty() && it.startUtcMs > now && it.startUtcMs - PREPARE_MS <= now }?.let { prepare(it.serverId) }

        if (!isBusy(now)) ownProviders.clear()
    }

    /** Something is recorded now, or will be in a moment. */
    fun isBusy(now: Long = System.currentTimeMillis()): Boolean =
        recorder.active.value.isRecording || opening?.isActive == true ||
            _schedule.value.any { it.problem.isEmpty() && it.startUtcMs - PREPARE_MS <= now && it.endUtcMs > now }

    private fun markStarted(item: ScheduledRecording) {
        runningId = item.id
        save(_schedule.value.map { if (it.id == item.id) it.copy(started = true) else it })
    }

    private fun open(item: ScheduledRecording) {
        openingId = item.id
        opening = scope.launch {
            try {
                if (!recorder.hasRoom()) throw IOException(StreamRecorder.NO_ROOM)
                val provider = provider(item.serverId)
                val channel = provider.getLiveChannels("*").firstOrNull { it.id == item.channelId } ?: throw IOException(NO_CHANNEL)
                val userAgent = storage.loadServers().firstOrNull { it.id == item.serverId }?.customUserAgent.orEmpty()
                record(channel, provider, userAgent)
                markStarted(item)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                ownProviders.remove(item.serverId)
                lastProblem[item.id] = e.message ?: "Recording failed"
                retryAt[item.id] = System.currentTimeMillis() + RETRY_MS
            }
        }
    }

    private fun prepare(serverId: String) {
        if (preparing?.isActive == true || openApp?.isConnecting(serverId) == true || openApp?.provider(serverId) != null || ownProviders.containsKey(serverId)) return
        preparing = scope.launch { runCatching { provider(serverId) } }
    }

    private suspend fun provider(serverId: String): SourceProvider {
        openApp?.provider(serverId)?.let { return it }
        ownProviders[serverId]?.let { return it }
        val profile = storage.loadServers().firstOrNull { it.id == serverId } ?: throw IOException(NO_CHANNEL)
        val provider = createProvider(profile, storage.loadServerRecipes()[serverId])
        provider.connect()
        ownProviders[serverId] = provider
        return provider
    }

    // ==================== RUNNING WITHOUT THE APP ====================

    private fun startService() {
        // Refused only when the app is in the background without an alarm, and then the recording was started before that
        runCatching { ContextCompat.startForegroundService(context, Intent(context, RecordingService::class.java)) }
    }

    /** Wakes the TV from standby a little before the next recording. Alarms are lost when the TV restarts, so [com.chosenplayer.tv.BootReceiver] sets them again. */
    fun planAlarm(now: Long) {
        val alarms = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = PendingIntent.getBroadcast(
            context, 1, Intent(context, RecordingAlarmReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val next = _schedule.value.filter { it.problem.isEmpty() && it.endUtcMs > now }.minOfOrNull { it.startUtcMs - PREPARE_MS }
        if (next == null) {
            alarms.cancel(intent)
            return
        }
        // Already inside the recording: a second alarm covers the case that the app is closed by the system
        val at = if (next > now) next else now + 5 * 60_000L
        runCatching {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
            } else {
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
            }
        }
    }
}
