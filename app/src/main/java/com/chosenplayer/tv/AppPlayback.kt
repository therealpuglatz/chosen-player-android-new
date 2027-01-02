package com.chosenplayer.tv

import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.viewModelScope
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.player.ArchiveLink
import com.chosenplayer.tv.player.ChosenExoPlayer
import com.chosenplayer.tv.player.NowPlaying
import com.chosenplayer.tv.sources.*
import com.chosenplayer.tv.telegram.TelegramLink
import com.chosenplayer.tv.telegram.TelegramVideo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

// ==================== OPENING, RECONNECTING AND CLOSING THE STREAM ====================

/** Every playback starts here, so that recovery always opens the item that was really playing. */
internal fun AppViewModel.startPlaying(target: NowPlaying, startPositionMs: Long = 0L) {
    player.pollProgress(force = true)
    saveActiveVodProgressIfNeeded()
    // Stalker portals need a moment to release the previous stream
    val switchDelayMs = if (_ui.value.nowPlaying != null && !target.isLive &&
        providers[target.serverId]?.type == SourceType.STALKER
    ) 300L else 0L
    reconnect.reset()
    if (target is NowPlaying.Live) forgetArchivePlace()
    freshLinkTried = false
    reconnectsBesideRecording = 0
    resumeOnReturn = false
    archiveFlow?.next?.cancel()
    archiveFlow = if (target is NowPlaying.Catchup) ArchiveFlow() else null
    val liveKey = (target as? NowPlaying.Live)?.channel?.uniqueKey ?: ""
    player.prepareLoading(target.title, target.subtitle, target.isLive, liveKey, startPositionMs, jumpsAfterOpening = target is NowPlaying.Catchup)
    _ui.value = _ui.value.copy(nowPlaying = target)
    telegram?.streams?.release(except = (target as? NowPlaying.Movie)?.let { TelegramLink.parse(it.item.streamUrl) })
    openStream(target, switchDelayMs)
}

internal fun AppViewModel.stopPlayback() {
    playbackJob?.cancel()
    player.stop()
    telegram?.streams?.release()
    reopenOnReturn = false
    resumeOnReturn = false
    _ui.value = _ui.value.copy(nowPlaying = null, previewingChannelKey = null, playingRadioStation = null)
}

internal fun AppViewModel.openStream(target: NowPlaying, delayMs: Long) {
    playbackJob?.cancel()
    reopenOnReturn = !appVisible
    if (!appVisible) return
    // Dispatchers.Main: must not run before playbackJob is assigned
    playbackJob = viewModelScope.launch(Dispatchers.Main) {
        try {
            delay(delayMs)
            playLink(target, resolveStream(target))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if ((player.hasPlayed || e is IOException) && scheduleReconnect(player.hasPlayed)) {
                player.showWaiting()
            } else {
                val text = "${tr(target.errorLabel)}: ${describe(e)}"
                player.showError(if (player.hasPlayed) ChosenExoPlayer.CONNECTION_LOST else text)
                _ui.value = _ui.value.copy(statusBanner = text)
            }
        }
    }
}

internal suspend fun AppViewModel.resolveStream(target: NowPlaying): Pair<String, Map<String, String>> {
    if (target is NowPlaying.Recording) return Uri.fromFile(File(target.item.filePath)).toString() to emptyMap()
    val prov = providers[target.serverId] ?: throw IllegalStateException("Server is offline")
    return when (target) {
        is NowPlaying.Live -> prov.resolveLiveUrl(target.channel)
        is NowPlaying.Radio -> prov.resolveRadioUrl(target.station)
        is NowPlaying.Movie -> prov.resolveVodUrl(target.item)
        is NowPlaying.Episode -> prov.resolveEpisodeUrl(target.episode)
        is NowPlaying.Catchup -> prov.resolveCatchupUrl(target.channel, target.program.original())
            ?.let { (url, headers) -> ArchiveLink.beginLater(url, target.skippedMs) to headers }
            ?: throw IllegalStateException("Catchup URL not supported by this server")
        is NowPlaying.Recording -> error("handled above")
    }
}

internal fun AppViewModel.playLink(target: NowPlaying, link: Pair<String, Map<String, String>>) {
    val profile = _ui.value.servers.firstOrNull { it.profile.id == target.serverId }?.profile
    player.playStream(
        url = link.first,
        headers = link.second,
        startPositionMs = player.resumePositionMs(),
        customUserAgent = if (target is NowPlaying.Radio || target is NowPlaying.Catchup) "" else profile?.customUserAgent ?: "",
        liveChannelKey = (target as? NowPlaying.Live)?.channel?.uniqueKey ?: ""
    )
}

/** Opens the current item again after a pause. Returns false when it is time to tell the viewer. */
internal fun AppViewModel.scheduleReconnect(hadPlayed: Boolean, refused: Boolean = false): Boolean {
    val target = _ui.value.nowPlaying ?: return false
    if (target is NowPlaying.Recording) return false
    if (refused) refreshAccount(target.serverId)
    if (!appVisible) {
        reopenOnReturn = true
        return true
    }
    // On a server that allows one connection, insisting would keep cutting a recording that runs beside the player
    val rec = recorder.active.value
    val besideRecording = rec.isRecording && !player.isBeingRecorded && rec.channelKey.startsWith("${target.serverId}|")
    if (besideRecording && ++reconnectsBesideRecording > 2) return false
    val waitMs = reconnect.nextDelayMs(SystemClock.elapsedRealtime(), hadPlayed, refused) ?: return false
    freshLinkTried = false
    openStream(target, waitMs)
    return true
}

/** The server refused the address (expired token, HTTP 405...): ask for another one, once per attempt. */
internal fun AppViewModel.openFreshLink(httpCode: Int?): Boolean {
    val target = _ui.value.nowPlaying ?: return false
    val prov = providers[target.serverId] ?: return false
    if (!appVisible || freshLinkTried || target is NowPlaying.Radio || target is NowPlaying.Catchup) return false
    freshLinkTried = true
    val failedUrl = player.currentUrl
    _ui.value = _ui.value.copy(statusBanner = "${target.title}: ${tr("Asking the server for a new link...")}")
    playbackJob?.cancel()
    playbackJob = viewModelScope.launch(Dispatchers.Main) {
        val link = try {
            when {
                prov is StalkerProvider && target is NowPlaying.Live -> prov.resolveLiveFallbackAfter405(target.channel, failedUrl)
                prov is StalkerProvider && target is NowPlaying.Movie -> prov.resolveVodForceFresh(target.item, failedUrl)
                prov is StalkerProvider && target is NowPlaying.Episode -> prov.resolveEpisodeForceFresh(target.episode, failedUrl)
                else -> resolveStream(target)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        when {
            link != null && link.first.isNotBlank() -> playLink(target, link)
            player.hasPlayed && scheduleReconnect(true) -> player.showWaiting()
            player.hasPlayed -> player.showError(ChosenExoPlayer.CONNECTION_LOST)
            else -> player.showError("HTTP $httpCode: fresh stream link unavailable")
        }
    }
    return true
}

/** OK on the error message. */
fun AppViewModel.retryPlayback() {
    val target = _ui.value.nowPlaying ?: return
    startPlaying(target, player.resumePositionMs())
}

fun AppViewModel.onAppHidden() {
    appVisible = false
    player.forgetScreenChange()
    telegram?.setVisible(false)
    player.pollProgress(force = true)
    saveActiveVodProgressIfNeeded()
    lockNow()
    val target = _ui.value.nowPlaying ?: return
    if (player.state.value.errorMessage != null) return
    val opening = playbackJob?.isActive == true || player.isOpening
    if (target.isLive || opening) {
        // A broadcast cannot wait: it is opened again at the present moment
        resumeOnReturn = target.isLive || player.exoPlayer.playWhenReady
        playbackJob?.cancel()
        player.closeConnection()
        reopenOnReturn = true
    } else {
        resumeOnReturn = player.exoPlayer.playWhenReady
        player.exoPlayer.pause()
    }
}

fun AppViewModel.onAppVisible() {
    if (appVisible) return
    appVisible = true
    telegram?.setVisible(true)
    val target = _ui.value.nowPlaying ?: return
    if (needsPin(target)) {
        // Somebody else may be holding the remote now
        val position = player.resumePositionMs()
        val fullscreen = _ui.value.isFullscreen
        stopPlayback()
        _ui.value = _ui.value.copy(isFullscreen = false)
        askPin(true) {
            if (target is NowPlaying.Live) {
                playChannel(target.channel, fullscreen)
            } else {
                startPlaying(target, position)
                _ui.value = _ui.value.copy(isFullscreen = true)
            }
        }
        return
    }
    if (resumeOnReturn) player.exoPlayer.play()
    resumeOnReturn = false
    if (reopenOnReturn) {
        reconnect.reset()
        freshLinkTried = false
        player.showWaiting(reconnecting = false)
        openStream(target, 0L)
    }
}

// ==================== SUBTITLES (EXACT SEASON & EPISODE AWARE!) ====================

private val EPISODE_MARK = Regex("(?i)S(\\d{1,2})\\s*E(\\d{1,3})")

fun AppViewModel.openSubtitlesSearch(season: Int? = null, episode: Int? = null) {
    val st = _ui.value

    var targetSeason = season
    var targetEpisode = episode
    if (targetSeason == null || targetEpisode == null) {
        val ep = (st.nowPlaying as? NowPlaying.Episode)?.episode
        if (ep != null) {
            targetSeason = ep.seasonNumber
            targetEpisode = ep.episodeNumber
        } else {
            val m = EPISODE_MARK.find(player.state.value.title)
            if (m != null) {
                targetSeason = m.groupValues[1].toIntOrNull()
                targetEpisode = m.groupValues[2].toIntOrNull()
            }
        }
    }

    val isSeriesSearch = targetSeason != null && targetEpisode != null && targetSeason > 0 && targetEpisode > 0

    val targetKey: String
    val rawTitle: String
    if (isSeriesSearch) {
        // An episode that came as a single video has no series, only a name with S01E02 in it
        val single = (st.nowPlaying as? NowPlaying.Movie)?.item
        val ser = if (single != null) null else (st.nowPlaying as? NowPlaying.Episode)?.series ?: st.selectedSeries
        targetKey = ser?.uniqueKey ?: ""
        rawTitle = single?.let { it.originalName.ifBlank { it.name }.split(EPISODE_MARK).first().trim() }
            ?: ser?.originalName?.ifBlank { ser.name }
            ?: player.state.value.title.substringBefore(" · S").trim()
    } else {
        val mov = (st.nowPlaying as? NowPlaying.Movie)?.item ?: st.selectedVod
        targetKey = mov?.uniqueKey ?: ""
        rawTitle = mov?.originalName?.ifBlank { mov.name }
            ?: player.state.value.title
    }

    val cleanTitle = imdbService.cleanMediaTitle(rawTitle)
    val cachedImdbId = if (targetKey.isNotEmpty() && st.selectedImdbForKey == targetKey) {
        st.selectedImdb?.imdbId ?: ""
    } else ""

    val contextHeader = if (isSeriesSearch) {
        "$cleanTitle · S%02dE%02d".format(targetSeason, targetEpisode)
    } else {
        cleanTitle
    }

    _ui.value = _ui.value.copy(
        showSubtitlesDialog = true,
        subtitleHeaderContext = contextHeader,
        subtitlesLoading = true,
        subtitleResults = emptyList(),
        subtitleMessage = ""
    )
    stopSubtitleJobs()
    subtitleSearchJob = viewModelScope.launch {
        var resolvedId = cachedImdbId
        if (resolvedId.isBlank() && cleanTitle.isNotBlank()) {
            val meta = runCatching { imdbService.lookup(cleanTitle, isSeriesSearch) }.getOrNull()
            resolvedId = meta?.imdbId ?: ""
        }
        val list = runCatching {
            subtitleService.search(resolvedId, cleanTitle, targetSeason, targetEpisode) { found ->
                withContext(Dispatchers.Main) { _ui.value = _ui.value.copy(subtitleResults = found) }
            }
        }.getOrDefault(emptyList())
        ensureActive()
        _ui.value = _ui.value.copy(subtitlesLoading = false, subtitleResults = list)
    }
}

private fun AppViewModel.stopSubtitleJobs() {
    subtitleSearchJob?.cancel()
    subtitleLoadJob?.cancel()
}

fun AppViewModel.closeSubtitlesDialog() {
    stopSubtitleJobs()
    _ui.value = _ui.value.copy(showSubtitlesDialog = false, subtitlesLoading = false)
}

fun AppViewModel.loadSubtitle(item: SubtitleItem) {
    // The list stays, so that another file can be chosen from the same place if this one fails
    subtitleLoadJob?.cancel()
    _ui.value = _ui.value.copy(subtitleMessage = tr("Loading..."))
    val target = _ui.value.nowPlaying
    subtitleLoadJob = viewModelScope.launch {
        try {
            val srtFile: File = subtitleService.downloadToUtf8Srt(item)
            // The viewer may have moved on to something else during the download
            if (_ui.value.nowPlaying === target) player.attachExternalSubtitle(srtFile, item.language)
            subtitleSearchJob?.cancel()
            _ui.value = _ui.value.copy(
                subtitlesLoading = false,
                showSubtitlesDialog = false,
                statusBanner = "${tr("Subtitles loaded")}: ${item.title}"
            )
        } catch (e: Throwable) {
            ensureActive()
            _ui.value = _ui.value.copy(subtitleMessage = describe(e))
        }
    }
}

/** Said before the screen goes black, so that it does not look like a fault. */
internal suspend fun AppViewModel.announceScreenChange(rate: Float) {
    val shown = if (rate % 1f == 0f) rate.toInt().toString() else rate.toString()
    _ui.value = _ui.value.copy(screenNotice = tr("Matching the TV to {0} pictures a second. The screen goes black for a moment").replace("{0}", shown))
    try {
        delay(2_000L)
    } finally {
        _ui.value = _ui.value.copy(screenNotice = "")
    }
}

// ==================== v2.0 SLEEP TIMER & EXTERNAL PLAYER ====================

fun AppViewModel.setSleepTimerMinutes(minutes: Int) {
    if (minutes <= 0) {
        _ui.value = _ui.value.copy(sleepTimerEndMs = 0L, sleepTimerRemainingMin = 0, statusBanner = tr("Sleep timer off"))
    } else {
        val end = System.currentTimeMillis() + minutes * 60_000L
        _ui.value = _ui.value.copy(sleepTimerEndMs = end, sleepTimerRemainingMin = minutes, statusBanner = "${tr("Sleep Timer")}: $minutes ${tr("min")}")
    }
}

fun AppViewModel.openCurrentInExternalPlayer() {
    val url = player.currentUrl
    if (url.isBlank()) {
        _ui.value = _ui.value.copy(statusBanner = tr("Nothing is playing now"))
        return
    }
    if (TelegramLink.parse(url) != null) {
        showBanner("Videos from Telegram play only in this app")
        return
    }
    val title = player.state.value.title.ifBlank { "Chosen Player" }
    stopPlayback()
    _ui.value = _ui.value.copy(isFullscreen = false)
    val ok = ChosenExoPlayer.openInExternalPlayer(getApplication(), url, title)
    if (!ok) _ui.value = _ui.value.copy(statusBanner = tr("No other player is installed. Install VLC or MX Player"))
}

fun AppViewModel.openChannelInExternalPlayer(channel: ChannelItem) {
    val prov = providers[channel.serverId] ?: return
    if (askPin(needsPin(channel)) { openChannelInExternalPlayer(channel) }) return
    _ui.value = _ui.value.copy(contextMenuChannel = null, statusBanner = "${tr("Opening in another player...")} ${channel.name}")
    viewModelScope.launch {
        try {
            val (url, _) = prov.resolveLiveUrl(channel)
            stopPlayback()
            _ui.value = _ui.value.copy(isFullscreen = false)
            val ok = ChosenExoPlayer.openInExternalPlayer(getApplication(), url, channel.name)
            if (!ok) _ui.value = _ui.value.copy(statusBanner = tr("No other player is installed. Install VLC or MX Player"))
        } catch (e: Throwable) {
            _ui.value = _ui.value.copy(statusBanner = "${tr("Error")}: ${describe(e)}")
        }
    }
}

fun AppViewModel.openVodInExternalPlayer(item: VodItem) {
    val prov = providers[item.serverId] ?: return
    if (item.serverId == TelegramVideo.SERVER_ID) {
        showBanner("Videos from Telegram play only in this app")
        return
    }
    if (askPin(isVodLocked()) { openVodInExternalPlayer(item) }) return
    _ui.value = _ui.value.copy(vodDetailsItem = null, statusBanner = "${tr("Opening in another player...")} ${item.name}")
    viewModelScope.launch {
        try {
            val (url, _) = prov.resolveVodUrl(item)
            stopPlayback()
            val ok = ChosenExoPlayer.openInExternalPlayer(getApplication(), url, item.name)
            if (!ok) _ui.value = _ui.value.copy(statusBanner = tr("No other player is installed. Install VLC or MX Player"))
        } catch (e: Throwable) {
            _ui.value = _ui.value.copy(statusBanner = "${tr("Error")}: ${describe(e)}")
        }
    }
}

// ==================== v2.1 PiP, DIRECT CHANNEL NUMBER DIAL & REMOTE MAPPING ====================

fun AppViewModel.requestPipMode() {
    onRequestPip?.invoke()
}

fun AppViewModel.jumpToChannelNumber(oneBasedNumber: Int): Boolean {
    val list = if (activeLiveList.isNotEmpty()) activeLiveList else getDisplayedLiveChannels()
    if (list.isEmpty()) return false
    val idx = (oneBasedNumber - 1).coerceIn(0, list.lastIndex)
    playChannel(list[idx], goFullscreen = true)
    return true
}
