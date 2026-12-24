package com.chosenplayer.tv.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.ui.AspectRatioFrameLayout
import com.chosenplayer.tv.model.AppSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

class ExoStreamTap(
    val channelKey: String,
    val onBytes: (ByteArray, Int, Int) -> Unit,
    val onStreamSwitchedOrStopped: () -> Unit
)

data class MediaTrackOption(
    val groupIndex: Int,
    val trackIndex: Int,
    val label: String,
    val selected: Boolean
)

data class PlayerProgress(
    val positionMs: Long = 0L,
    val durationMs: Long = 0L
)

data class StreamQualityInfo(
    val width: Int = 0,
    val height: Int = 0,
    val fps: Float = 0f,
    val videoCodec: String = "",
    val audioChannels: Int = 0,
    val audioCodec: String = ""
) {
    val resolutionBadge: String
        get() = when {
            height >= 2000 || width >= 3800 -> "4K"
            height >= 1000 -> "1080p"
            height >= 700 -> "720p"
            height > 0 -> "${height}p"
            else -> ""
        }

    val fpsBadge: String
        get() = if (fps >= 15f) "${fps.roundToInt()}fps" else ""

    val audioBadge: String
        get() = when {
            audioChannels >= 6 -> "5.1"
            audioChannels == 2 -> "Stereo"
            audioChannels == 1 -> "Mono"
            else -> ""
        }

    val hasAny: Boolean
        get() = resolutionBadge.isNotEmpty() || fpsBadge.isNotEmpty() || audioBadge.isNotEmpty()
}

data class PlayerUiState(
    val title: String = "",
    val subtitle: String = "",
    val isLive: Boolean = true,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val errorMessage: String? = null,
    val resizeMode: Int = AspectRatioFrameLayout.RESIZE_MODE_FIT,
    val quality: StreamQualityInfo = StreamQualityInfo(),
    val audioTracks: List<MediaTrackOption> = emptyList(),
    val subtitleTracks: List<MediaTrackOption> = emptyList()
)

@OptIn(UnstableApi::class)
class ChosenExoPlayer(private val context: Context) {

    companion object {
        private const val UA_VLC = "VLC/3.0.20 LibVLC/3.0.20"
        private const val UA_LAVF = "Lavf/60.16.100"
        private const val UA_CHROME = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

        fun openInExternalPlayer(context: Context, url: String, title: String): Boolean {
            return try {
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(Uri.parse(url), "video/*")
                    putExtra("title", title)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val chooser = Intent.createChooser(intent, title).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(chooser)
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    private val streamHttpClient: OkHttpClient = OkHttpClient.Builder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectionPool(ConnectionPool(4, 2, TimeUnit.MINUTES))
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(18, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .addInterceptor { chain ->
            var req = chain.request()
            // Propagate ?token=... from parent HLS playlist URL to child segments/playlists on same host that omit query params
            val parent = currentUrl
            if (req.url.query == null && parent.contains("token=", ignoreCase = true)) {
                val pUri = runCatching { Uri.parse(parent) }.getOrNull()
                if (pUri != null && pUri.host.equals(req.url.host, ignoreCase = true)) {
                    val tok = pUri.getQueryParameter("token")
                    if (!tok.isNullOrBlank()) {
                        val patchedUrl = req.url.newBuilder().addQueryParameter("token", tok).build()
                        req = req.newBuilder().url(patchedUrl).build()
                    }
                }
            }
            chain.proceed(req)
        }
        .build()

    private val okHttpFactory = OkHttpDataSource.Factory(streamHttpClient)
        .setUserAgent(UA_VLC)

    private val nativeHttpFactory = DefaultHttpDataSource.Factory()
        .setUserAgent(UA_VLC)
        .setConnectTimeoutMs(12_000)
        .setReadTimeoutMs(20_000)
        .setAllowCrossProtocolRedirects(true)

    @Volatile private var useNativeHttp: Boolean = false
    @Volatile private var configuredGlobalUa: String = ""
    @Volatile private var configuredAudioOffsetMs: Int = 0
    @Volatile var activeLiveChannelKey: String = ""
        private set
    @Volatile private var activeRecordingTap: ExoStreamTap? = null

    private inner class RecordingTeeDataSource(
        private val upstream: DataSource
    ) : DataSource {
        private var shouldTee: Boolean = false
        private var inspectedFirstChunk: Boolean = false

        override fun addTransferListener(transferListener: TransferListener) {
            upstream.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val len = upstream.open(dataSpec)
            val uriStr = (upstream.uri ?: dataSpec.uri).toString().lowercase(Locale.ROOT)
            val ct = upstream.responseHeaders.entries
                .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
                ?.value?.joinToString(";")?.lowercase(Locale.ROOT).orEmpty()
            val isMetaOrPlaylist = uriStr.contains(".m3u8") ||
                uriStr.contains(".m3u") ||
                uriStr.contains(".mpd") ||
                uriStr.contains(".srt") ||
                uriStr.contains(".vtt") ||
                ct.contains("mpegurl") ||
                ct.contains("dash+xml") ||
                ct.startsWith("text/")
            shouldTee = !isMetaOrPlaylist
            inspectedFirstChunk = false
            return len
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val n = upstream.read(buffer, offset, length)
            if (n > 0 && shouldTee) {
                if (!inspectedFirstChunk) {
                    inspectedFirstChunk = true
                    val head = String(buffer, offset, minOf(n, 16), Charsets.US_ASCII).trimStart()
                    if (head.startsWith("#EXTM3U") || head.startsWith("<!DOCTYPE", true) ||
                        head.startsWith("<html", true) || head.startsWith("<MPD", true) ||
                        head.startsWith("WEBVTT", true)
                    ) {
                        shouldTee = false
                    }
                }
                if (shouldTee) {
                    val tap = activeRecordingTap
                    if (tap != null && _state.value.isLive && activeLiveChannelKey == tap.channelKey) {
                        runCatching { tap.onBytes(buffer, offset, n) }
                    }
                }
            }
            return n
        }

        override fun getUri(): Uri? = upstream.uri

        override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

        override fun close() {
            shouldTee = false
            inspectedFirstChunk = false
            upstream.close()
        }
    }

    private val dynamicHttpFactory = DataSource.Factory {
        val raw = if (useNativeHttp) nativeHttpFactory.createDataSource() else okHttpFactory.createDataSource()
        RecordingTeeDataSource(raw)
    }

    fun canAttachLiveTap(channelKey: String): Boolean {
        val st = _state.value
        return channelKey.isNotBlank() &&
            activeLiveChannelKey == channelKey &&
            st.isLive &&
            currentUrl.startsWith("http", ignoreCase = true) &&
            (st.isPlaying || st.isBuffering)
    }

    fun attachLiveTap(tap: ExoStreamTap): Boolean {
        if (!canAttachLiveTap(tap.channelKey)) return false
        val prev = activeRecordingTap
        activeRecordingTap = tap
        if (prev != null && prev !== tap) {
            runCatching { prev.onStreamSwitchedOrStopped() }
        }
        return true
    }

    fun detachLiveTap(tap: ExoStreamTap?) {
        if (tap == null) return
        if (activeRecordingTap === tap) {
            activeRecordingTap = null
        }
    }

    private fun notifyTapIfChannelChanged(nextLiveChannelKey: String) {
        val tap = activeRecordingTap ?: return
        if (nextLiveChannelKey != tap.channelKey) {
            activeRecordingTap = null
            runCatching { tap.onStreamSwitchedOrStopped() }
        }
    }

    private val dataSourceFactory = DefaultDataSource.Factory(context, dynamicHttpFactory)

    private val extractorsFactory = DefaultExtractorsFactory()
        .setConstantBitrateSeekingEnabled(true)
        .setTsExtractorFlags(
            DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
        )

    private val renderersFactory = DefaultRenderersFactory(context)
        .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        .setEnableDecoderFallback(true)

    private val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory)
        .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(2))

    private val trackSelector = DefaultTrackSelector(context)

    private val audioAttrs = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
        .build()

    val exoPlayer: ExoPlayer = ExoPlayer.Builder(context, renderersFactory)
        .setTrackSelector(trackSelector)
        .setMediaSourceFactory(mediaSourceFactory)
        .setAudioAttributes(audioAttrs, true)
        .setHandleAudioBecomingNoisy(true)
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(15_000, 50_000, 1_500, 2_500)
                .setBackBuffer(5_000, false)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build()
        )
        .build()

    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state

    private val _progress = MutableStateFlow(PlayerProgress())
    val progress: StateFlow<PlayerProgress> = _progress

    var currentUrl: String = ""
        private set
    var onLiveHttpErrorFallback: ((Int?) -> Boolean)? = null
    var onVodHttpErrorFallback: ((Int?) -> Boolean)? = null
    private var currentHeaders: Map<String, String> = emptyMap()
    private var currentSubtitleFile: File? = null
    private var currentSubtitleLang: String = "he"
    private var currentStartPosMs: Long = 0L
    private var retryStage: Int = 0
    private var hasRenderedReadyForCurrent: Boolean = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val stallWatchdog = Runnable {
        if (currentUrl.startsWith("http", ignoreCase = true) && !hasRenderedReadyForCurrent && _state.value.isBuffering) {
            if (!tryNextFallbackProfile(408)) {
                val handled = if (_state.value.isLive) onLiveHttpErrorFallback?.invoke(408) == true
                else onVodHttpErrorFallback?.invoke(408) == true
                if (!handled) {
                    showError("Stream timed out — server did not send video data")
                }
            }
        }
    }

    private fun armStallWatchdog() {
        mainHandler.removeCallbacks(stallWatchdog)
        mainHandler.postDelayed(stallWatchdog, 8_000L)
    }

    private fun cancelStallWatchdog() {
        mainHandler.removeCallbacks(stallWatchdog)
    }

    init {
        exoPlayer.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                val dur = readSafeDurationMs()
                if (dur > 0L && dur != _progress.value.durationMs) {
                    _progress.value = _progress.value.copy(durationMs = dur)
                }
                if (playbackState == Player.STATE_READY) {
                    hasRenderedReadyForCurrent = true
                    cancelStallWatchdog()
                    if (_state.value.errorMessage != null) {
                        _state.value = _state.value.copy(errorMessage = null)
                    }
                } else if (playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE) {
                    cancelStallWatchdog()
                }
                _state.value = _state.value.copy(
                    isBuffering = playbackState == Player.STATE_BUFFERING,
                    isPlaying = exoPlayer.isPlaying
                )
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                val dur = readSafeDurationMs()
                if (dur > 0L && dur != _progress.value.durationMs) {
                    _progress.value = _progress.value.copy(durationMs = dur)
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    val curQ = _state.value.quality
                    _state.value = _state.value.copy(
                        quality = curQ.copy(width = videoSize.width, height = videoSize.height)
                    )
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _state.value = _state.value.copy(isPlaying = isPlaying)
            }

            override fun onTracksChanged(tracks: Tracks) {
                refreshTracks(tracks)
            }

            override fun onPlayerError(error: PlaybackException) {
                cancelStallWatchdog()
                val httpCode = extractHttpResponseCode(error)
                // For VOD/Episode HTTP 401/403: stage 0 tried clean VLC, stage 1 tries MAG250 full portal headers -> if both 403, refresh token & flip strategy!
                if (!_state.value.isLive && httpCode in listOf(401, 403) && retryStage >= 2) {
                    if (onVodHttpErrorFallback?.invoke(httpCode) == true) {
                        return
                    }
                }
                if (currentUrl.startsWith("http", ignoreCase = true) && tryNextFallbackProfile(httpCode)) {
                    return
                }
                if (_state.value.isLive && httpCode in listOf(401, 403, 405, 404)) {
                    if (onLiveHttpErrorFallback?.invoke(httpCode) == true) {
                        return
                    }
                }
                if (!_state.value.isLive && httpCode in listOf(401, 403, 405, 404, 408)) {
                    if (onVodHttpErrorFallback?.invoke(httpCode) == true) {
                        return
                    }
                }
                val causeMsg = error.cause?.message?.take(120)
                val detail = listOfNotNull(error.errorCodeName, causeMsg).joinToString(": ")
                notifyTapIfChannelChanged("")
                _state.value = _state.value.copy(
                    isBuffering = false,
                    isPlaying = false,
                    errorMessage = detail
                )
            }
        })
    }

    fun applySettings(settings: AppSettings) {
        configuredGlobalUa = settings.globalUserAgent.trim()
        configuredAudioOffsetMs = settings.audioOffsetMs

        // AFR (Auto Frame Rate)
        exoPlayer.videoChangeFrameRateStrategy = if (settings.enableAfr) {
            C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS
        } else {
            C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
        }

        // Tunneling & Audio Passthrough/Offload via DefaultTrackSelector
        val offloadPrefs = if (settings.enableAudioPassthrough) {
            androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.Builder()
                .setAudioOffloadMode(androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED)
                .build()
        } else {
            androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.DEFAULT
        }
        val builder = trackSelector.buildUponParameters()
        builder.setTunnelingEnabled(settings.enableTunneling)
        builder.setAudioOffloadPreferences(offloadPrefs)
        trackSelector.parameters = builder.build()
    }

    private fun extractHttpResponseCode(error: PlaybackException): Int? {
        var cur: Throwable? = error.cause
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur is HttpDataSource.InvalidResponseCodeException) {
                return cur.responseCode
            }
            cur = cur.cause
            depth++
        }
        return null
    }

    private fun tryNextFallbackProfile(httpCode: Int?): Boolean {
        val isHttpAccessOrMethodErr = httpCode in listOf(401, 403, 404, 405, 406, 408, 429, 500, 502, 503)
        if (!isHttpAccessOrMethodErr && retryStage >= 2) return false

        retryStage++
        val st = _state.value
        val nextUrl: String
        val nextHeaders: Map<String, String>
        val nextNative: Boolean

        when (retryStage) {
            1 -> {
                // For VOD/Series on Stalker CDNs (e.g. zen4k/vtcdn), try full MAG250 portal headers (UA + Cookie + Referer) right after clean VLC!
                if (!st.isLive && currentHeaders.isNotEmpty()) {
                    nextNative = true
                    nextUrl = currentUrl
                    nextHeaders = currentHeaders
                } else {
                    nextNative = true
                    nextUrl = currentUrl
                    nextHeaders = mapOf("User-Agent" to (configuredGlobalUa.ifBlank { UA_VLC }))
                }
            }
            2 -> {
                nextNative = true
                nextUrl = currentUrl
                nextHeaders = mapOf("User-Agent" to UA_LAVF)
            }
            3 -> {
                if (currentHeaders.isEmpty()) return tryNextFallbackProfile(httpCode)
                nextNative = false
                nextUrl = currentUrl
                nextHeaders = currentHeaders
            }
            4 -> {
                nextNative = false
                nextUrl = currentUrl
                nextHeaders = mapOf("User-Agent" to UA_CHROME)
            }
            5 -> {
                if (!st.isLive) return false
                val swapped = swapLiveExtension(currentUrl) ?: return false
                nextNative = true
                nextUrl = swapped
                nextHeaders = mapOf("User-Agent" to UA_VLC)
            }
            else -> return false
        }

        launchInternal(
            url = nextUrl,
            headers = nextHeaders,
            useNative = nextNative,
            isLive = st.isLive,
            externalSubtitleFile = currentSubtitleFile,
            externalSubtitleLang = currentSubtitleLang,
            startPositionMs = currentStartPosMs
        )
        return true
    }

    private fun swapLiveExtension(url: String): String? {
        // Handle both query-parameter Stalker URLs (?extension=ts <-> ?extension=m3u8) AND path extensions (.ts <-> .m3u8)
        if (url.contains("extension=ts", ignoreCase = true)) {
            return url.replace(Regex("extension=ts", RegexOption.IGNORE_CASE), "extension=m3u8")
        }
        if (url.contains("extension=m3u8", ignoreCase = true)) {
            return url.replace(Regex("extension=m3u8", RegexOption.IGNORE_CASE), "extension=ts")
        }
        val qIdx = url.indexOf('?')
        val base = if (qIdx >= 0) url.substring(0, qIdx) else url
        val query = if (qIdx >= 0) url.substring(qIdx) else ""
        return when {
            base.endsWith(".ts", ignoreCase = true) -> base.dropLast(3) + ".m3u8" + query
            base.endsWith(".m3u8", ignoreCase = true) -> base.dropLast(5) + ".ts" + query
            else -> null
        }
    }

    private fun readSafeDurationMs(): Long {
        val raw = exoPlayer.duration
        return if (raw != C.TIME_UNSET && raw > 0L) raw else 0L
    }

    fun prepareLoading(title: String, subtitle: String, isLive: Boolean, liveChannelKey: String = "") {
        val nextKey = if (isLive) liveChannelKey else ""
        notifyTapIfChannelChanged(nextKey)
        activeLiveChannelKey = nextKey
        cancelStallWatchdog()
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        currentUrl = ""
        retryStage = 0
        hasRenderedReadyForCurrent = false
        _progress.value = PlayerProgress(0L, 0L)
        _state.value = _state.value.copy(
            title = title,
            subtitle = subtitle,
            isLive = isLive,
            isPlaying = false,
            isBuffering = true,
            errorMessage = null,
            quality = StreamQualityInfo(),
            audioTracks = emptyList(),
            subtitleTracks = emptyList()
        )
    }

    fun showError(message: String) {
        cancelStallWatchdog()
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        currentUrl = ""
        _state.value = _state.value.copy(
            isBuffering = false,
            isPlaying = false,
            errorMessage = message
        )
    }

    fun playStream(
        url: String,
        headers: Map<String, String>,
        title: String,
        subtitle: String,
        isLive: Boolean,
        externalSubtitleFile: File? = null,
        externalSubtitleLang: String = "he",
        startPositionMs: Long = 0L,
        customUserAgent: String = "",
        liveChannelKey: String = ""
    ) {
        val nextKey = if (isLive) liveChannelKey else ""
        notifyTapIfChannelChanged(nextKey)
        activeLiveChannelKey = nextKey
        val cleanUrl = url.trim()
        val lower = cleanUrl.lowercase()
        if (!(lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("rtsp://") || lower.startsWith("file://"))) {
            showError("Invalid stream URL returned by server")
            return
        }

        currentUrl = cleanUrl
        currentHeaders = headers
        currentSubtitleFile = externalSubtitleFile
        currentSubtitleLang = externalSubtitleLang
        currentStartPosMs = startPositionMs
        retryStage = 0

        _progress.value = PlayerProgress(positionMs = startPositionMs, durationMs = 0L)
        _state.value = _state.value.copy(
            title = title,
            subtitle = subtitle,
            isLive = isLive,
            isBuffering = true,
            errorMessage = null,
            quality = StreamQualityInfo()
        )

        val initialHeaders = HashMap<String, String>()
        val ua = customUserAgent.trim()
            .ifBlank { configuredGlobalUa }
            .ifBlank { if (!isLive) UA_VLC else (headers["User-Agent"]?.takeIf { it.isNotBlank() } ?: UA_VLC) }
        initialHeaders["User-Agent"] = ua
        if (isLive) {
            headers["Referer"]?.takeIf { it.isNotBlank() }?.let { initialHeaders["Referer"] = it }
        }

        launchInternal(
            url = cleanUrl,
            headers = initialHeaders,
            useNative = false,
            isLive = isLive,
            externalSubtitleFile = externalSubtitleFile,
            externalSubtitleLang = externalSubtitleLang,
            startPositionMs = startPositionMs
        )
    }

    private fun launchInternal(
        url: String,
        headers: Map<String, String>,
        useNative: Boolean,
        isLive: Boolean,
        externalSubtitleFile: File?,
        externalSubtitleLang: String,
        startPositionMs: Long
    ) {
        useNativeHttp = useNative
        val cleanHeaders = HashMap<String, String>()
        headers.forEach { (k, v) -> if (v.isNotBlank()) cleanHeaders[k] = v }
        val ua = cleanHeaders["User-Agent"] ?: UA_VLC

        okHttpFactory.setUserAgent(ua)
        okHttpFactory.setDefaultRequestProperties(cleanHeaders)
        nativeHttpFactory.setUserAgent(ua)
        nativeHttpFactory.setDefaultRequestProperties(cleanHeaders)

        val itemBuilder = MediaItem.Builder().setUri(Uri.parse(url))
        if (isLive) {
            itemBuilder.setLiveConfiguration(
                MediaItem.LiveConfiguration.Builder()
                    .setTargetOffsetMs(3_500L)
                    .setMinOffsetMs(1_500L)
                    .setMaxOffsetMs(10_000L)
                    .build()
            )
        }
        if (externalSubtitleFile != null && externalSubtitleFile.exists()) {
            val mime = if (externalSubtitleFile.name.endsWith(".vtt", true)) {
                MimeTypes.TEXT_VTT
            } else {
                MimeTypes.APPLICATION_SUBRIP
            }
            val subCfg = MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(externalSubtitleFile))
                .setMimeType(mime)
                .setLanguage(externalSubtitleLang)
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                .build()
            itemBuilder.setSubtitleConfigurations(listOf(subCfg))
        }

        hasRenderedReadyForCurrent = false
        _state.value = _state.value.copy(isBuffering = true, errorMessage = null)
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        exoPlayer.setMediaItem(itemBuilder.build(), startPositionMs)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
        if (url.startsWith("http", ignoreCase = true)) {
            armStallWatchdog()
        }
    }

    fun playLocalFile(file: File, title: String, subtitle: String) {
        playStream(
            url = Uri.fromFile(file).toString(),
            headers = emptyMap(),
            title = title,
            subtitle = subtitle,
            isLive = false
        )
    }

    fun attachExternalSubtitle(file: File, language: String = "he") {
        if (currentUrl.isBlank()) return
        val resumePos = exoPlayer.currentPosition.coerceAtLeast(0L)
        val st = _state.value
        playStream(
            url = currentUrl,
            headers = currentHeaders,
            title = st.title,
            subtitle = st.subtitle,
            isLive = st.isLive,
            externalSubtitleFile = file,
            externalSubtitleLang = language,
            startPositionMs = if (st.isLive) 0L else resumePos,
            liveChannelKey = activeLiveChannelKey
        )
    }

    fun togglePlayPause() {
        if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
    }

    fun seekBy(deltaMs: Long) {
        val dur = readSafeDurationMs()
        val cur = exoPlayer.currentPosition.coerceAtLeast(0L)
        val target = if (dur > 0L) (cur + deltaMs).coerceIn(0L, dur) else (cur + deltaMs).coerceAtLeast(0L)
        exoPlayer.seekTo(target)
        pollProgress(force = true)
    }

    fun stop() {
        notifyTapIfChannelChanged("")
        activeLiveChannelKey = ""
        cancelStallWatchdog()
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        currentUrl = ""
        retryStage = 0
        _progress.value = PlayerProgress(0L, 0L)
        _state.value = _state.value.copy(isPlaying = false, isBuffering = false, errorMessage = null)
    }

    fun setResizeMode(mode: Int) {
        _state.value = _state.value.copy(resizeMode = mode)
    }

    fun selectAudioTrack(option: MediaTrackOption) {
        val groups = exoPlayer.currentTracks.groups
        val group = groups.getOrNull(option.groupIndex) ?: return
        val params = exoPlayer.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, listOf(option.trackIndex)))
            .build()
        exoPlayer.trackSelectionParameters = params
    }

    fun selectSubtitleTrack(option: MediaTrackOption?) {
        val builder = exoPlayer.trackSelectionParameters.buildUpon()
        if (option == null) {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        } else {
            val group = exoPlayer.currentTracks.groups.getOrNull(option.groupIndex) ?: return
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, listOf(option.trackIndex)))
        }
        exoPlayer.trackSelectionParameters = builder.build()
    }

    fun pollProgress(force: Boolean = false) {
        if (!force && (_state.value.isLive || !exoPlayer.isPlaying)) return
        val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
        val dur = readSafeDurationMs()
        val cur = _progress.value
        if (pos != cur.positionMs || dur != cur.durationMs) {
            _progress.value = PlayerProgress(positionMs = pos, durationMs = dur)
        }
    }

    private fun refreshTracks(tracks: Tracks) {
        val audio = ArrayList<MediaTrackOption>()
        val subs = ArrayList<MediaTrackOption>()
        var q = _state.value.quality

        tracks.groups.forEachIndexed { gIdx, group ->
            for (tIdx in 0 until group.length) {
                if (!group.isTrackSupported(tIdx)) continue
                val fmt = group.getTrackFormat(tIdx)
                val selected = group.isTrackSelected(tIdx)
                val label = buildString {
                    if (!fmt.label.isNullOrBlank()) append(fmt.label)
                    else if (!fmt.language.isNullOrBlank()) append(fmt.language!!.uppercase(Locale.ROOT))
                    else append("Track ${tIdx + 1}")
                    if (fmt.channelCount > 0) append(" (${fmt.channelCount}ch)")
                }
                val opt = MediaTrackOption(gIdx, tIdx, label, selected)
                when (group.type) {
                    C.TRACK_TYPE_VIDEO -> {
                        if (selected) {
                            q = q.copy(
                                width = if (fmt.width > 0) fmt.width else q.width,
                                height = if (fmt.height > 0) fmt.height else q.height,
                                fps = if (fmt.frameRate > 0f) fmt.frameRate else q.fps,
                                videoCodec = (fmt.sampleMimeType ?: "").substringAfter('/').uppercase(Locale.ROOT)
                            )
                        }
                    }
                    C.TRACK_TYPE_AUDIO -> {
                        audio.add(opt)
                        if (selected) {
                            q = q.copy(
                                audioChannels = if (fmt.channelCount > 0) fmt.channelCount else q.audioChannels,
                                audioCodec = (fmt.sampleMimeType ?: "").substringAfter('/').uppercase(Locale.ROOT)
                            )
                        }
                    }
                    C.TRACK_TYPE_TEXT -> subs.add(opt)
                }
            }
        }
        _state.value = _state.value.copy(quality = q, audioTracks = audio, subtitleTracks = subs)
    }

    fun release() {
        notifyTapIfChannelChanged("")
        activeLiveChannelKey = ""
        cancelStallWatchdog()
        exoPlayer.release()
    }
}
