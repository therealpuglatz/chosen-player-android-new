package com.chosenplayer.tv

import androidx.lifecycle.viewModelScope
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.player.NowPlaying
import com.chosenplayer.tv.player.StreamRecorder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File

// ==================== LIVE STREAM RECORDING ====================

fun AppViewModel.toggleRecordChannel(channel: ChannelItem) {
    if (recorder.active.value.isRecording && recorder.active.value.channelKey == channel.uniqueKey) {
        stopRecording()
        return
    }
    startRecordingChannel(channel)
}

fun AppViewModel.startRecordingChannel(channel: ChannelItem) {
    val prov = providers[channel.serverId] ?: return
    if (askPin(needsPin(channel)) { startRecordingChannel(channel) }) return
    val userAgent = _ui.value.servers.firstOrNull { it.profile.id == channel.serverId }?.profile?.customUserAgent ?: ""
    _ui.value = _ui.value.copy(contextMenuChannel = null)
    viewModelScope.launch {
        try {
            recordings.recordNow(channel, prov, userAgent)
            showBanner("Recording...", channel.name)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (e.message == StreamRecorder.NO_ROOM) showBanner(StreamRecorder.NO_ROOM, channel.name)
            else showBanner("Recording failed", e.message ?: channel.name)
        }
    }
}

fun AppViewModel.stopRecording() {
    recordings.stop()
    _ui.value = _ui.value.copy(contextMenuChannel = null)
}

fun AppViewModel.playRecording(item: RecordingFileItem) {
    val file = File(item.filePath)
    if (!file.exists()) {
        recorder.refreshFiles()
        return
    }
    startPlaying(NowPlaying.Recording(item))
    _ui.value = _ui.value.copy(previewingChannelKey = null, isFullscreen = true)
}

fun AppViewModel.deleteRecording(item: RecordingFileItem) {
    recorder.deleteRecording(item.filePath)
}

// ==================== v2.1 SCHEDULED RECORDINGS, REMINDERS & RECORDING FOLDER ====================

fun AppViewModel.setRecordingFolderPath(path: String) {
    recorder.customDirPath = path.trim()
    updatePlayerSettings { it.copy(recordingFolderPath = path.trim()) }
    recorder.refreshFiles()
}

fun AppViewModel.scheduleRecording(channel: ChannelItem, program: EpgProgram) {
    if (askPin(needsPin(channel)) { scheduleRecording(channel, program) }) return
    val overlap = recordings.add(
        ScheduledRecording(
            serverId = channel.serverId,
            channelId = channel.id,
            channelKey = channel.uniqueKey,
            channelName = channel.name,
            programTitle = program.title,
            startUtcMs = program.startUtcMs,
            endUtcMs = program.endUtcMs
        )
    )
    _ui.value = _ui.value.copy(epgGridProgramAction = null)
    if (overlap == null) showBanner("Recording scheduled", program.title)
    else showBanner("Only one channel can be recorded at a time. At the same hour there is also", overlap.programTitle)
}

fun AppViewModel.cancelScheduledRecording(id: String) = recordings.cancel(id)

fun AppViewModel.addProgramReminder(channel: ChannelItem, program: EpgProgram) {
    val item = ProgramReminder(
        serverId = channel.serverId,
        channelId = channel.id,
        channelKey = channel.uniqueKey,
        channelName = channel.name,
        programTitle = program.title,
        startUtcMs = program.startUtcMs
    )
    val next = (_ui.value.reminders + item).sortedBy { it.startUtcMs }
    storage.saveReminders(next)
    _ui.value = _ui.value.copy(
        reminders = next,
        epgGridProgramAction = null,
        statusBanner = "${tr("Reminder set")}: ${program.title}"
    )
}

fun AppViewModel.cancelReminder(id: String) {
    val next = _ui.value.reminders.filterNot { it.id == id }
    storage.saveReminders(next)
    _ui.value = _ui.value.copy(reminders = next)
}

internal fun AppViewModel.checkReminders() {
    val now = System.currentTimeMillis()
    val waiting = _ui.value.reminders.filter { now - it.startUtcMs < 10 * 60_000L }
    val due = waiting.firstOrNull { !it.triggered && it.startUtcMs <= now }
    val next = waiting.map { if (it.id == due?.id) it.copy(triggered = true) else it }
    if (next != _ui.value.reminders) {
        storage.saveReminders(next)
        _ui.value = _ui.value.copy(reminders = next)
    }
    if (due == null) return
    _ui.value = _ui.value.copy(statusBanner = "🔔 ${due.programTitle} (${due.channelName})")
    _ui.value.servers.firstOrNull { it.connected && it.profile.id == due.serverId }?.liveChannels
        ?.firstOrNull { it.uniqueKey == due.channelKey }
        ?.let { playChannel(it, goFullscreen = true) }
}
