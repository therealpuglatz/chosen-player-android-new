package com.chosenplayer.tv.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.ui.AspectRatioFrameLayout
import com.chosenplayer.tv.model.AppSettings
import com.chosenplayer.tv.telegram.TelegramError
import com.chosenplayer.tv.telegram.TelegramLink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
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
    val isReconnecting: Boolean = false,
    /** The server answers again and again that it will not play, and the app keeps trying slowly. */
    val isRefused: Boolean = false,
    val errorMessage: String? = null,
    val resizeMode: Int = AspectRatioFrameLayout.RESIZE_MODE_FIT,
    val quality: StreamQualityInfo = StreamQualityInfo(),
    val audioTracks: List<MediaTrackOption> = emptyList(),
    val subtitleTracks: List<MediaTrackOption> = emptyList(),
    /** Above zero the subtitles come later than the file says, below zero earlier. */
    val subtitleDelayMs: Long = 0L
)

@OptIn(UnstableApi::class)
class ChosenExoPlayer(private val context: Context) {

    companion object {
        private const val UA_VLC = "VLC/3.0.20 LibVLC/3.0.20"
        private const val UA_LAVF = "Lavf/60.16.100"
        const val CONNECTION_LOST = "The connection was lost"
        /** Not a standard code. Providers mostly send it when all the connections of the subscription are taken. */
        const val HTTP_REFUSED = 458
        private val SOUND_ERRORS = listOf(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED, PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED)
        const val SERVER_REFUSED = "The server refuses to play (458)"
        const val NOT_VIDEO = "The server sent something that is not a broadcast"
        private const val START_TIMEOUT_MS = 8_000L
        private const val RESTART_TIMEOUT_MS = 15_000L
        private const val TELEGRAM_START_MS = 40_000L // many files keep their index at the end, and it is brought first
        private const val JUMP_MS = 30_000L // finding a place in a transport stream takes many requests
        private const val LIVE_FREEZE_MS = 12_000L
        private const val FILE_FREEZE_MS = 25_000L
        private const val LAST_PROFILE = 5
        private const val LOGGED_REQUESTS = 12 // of one opening: a list of parts makes a request every few seconds
        private const val LOGGED_FAILURES = 60
        private const val LOGGED_START = 2_048
        private const val SCREEN_CHANGE_MS = 8_000L
        const val MAX_SUBTITLE_DELAY_MS = 120_000L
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

    @Volatile private var redirectedUrl: String = ""
    @Volatile private var redirectedHost: String = ""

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
                if (pUri != null && (pUri.host.equals(req.url.host, ignoreCase = true) || (parent == redirectedUrl && req.url.host == redirectedHost))) {
                    val tok = pUri.getQueryParameter("token")
                    if (!tok.isNullOrBlank()) {
                        val patchedUrl = req.url.newBuilder().addQueryParameter("token", tok).build()
                        req = req.newBuilder().url(patchedUrl).build()
                    }
                }
            }
            chain.proceed(req).also { resp ->
                // The parts of the stream are then on the other server
                if (req.url.toString() == parent && resp.request.url.host != req.url.host &&
                    resp.request.url.queryParameter("token") != null
                ) {
                    redirectedHost = resp.request.url.host
                    redirectedUrl = parent
                }
            }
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

    // Providers send some channels on to another source, and then an address that ends with .ts brings a list of parts (HLS, DASH).
    // The library goes by the address, so what really came is noted here.
    @Volatile private var answerType: String = ""
    @Volatile private var playlistType: String? = null
    private var openAs: String? = null
    private var wrongAnswer: String? = null // told when also the other address of the broadcast does not help
    @Volatile private var configuredGlobalUa: String = ""
    @Volatile var activeLiveChannelKey: String = ""
        private set
    @Volatile private var activeRecordingTap: ExoStreamTap? = null

    // For the report of faults
    private val requests = AtomicInteger()
    private val receivedInAll = AtomicLong()
    @Volatile private var probe: TransportProbe? = null
    private var launchedAtMs = 0L
    private val sinceLaunch get() = "${SystemClock.elapsedRealtime() - launchedAtMs}ms"

    private fun describe(error: Throwable): String = generateSequence(error) { it.cause }.take(6).joinToString(" < ") {
        when (it) {
            is HttpDataSource.InvalidResponseCodeException -> {
                val type = it.headerFields.entries.firstOrNull { h -> h.key.equals("Content-Type", true) }?.value?.firstOrNull().orEmpty()
                "HTTP ${it.responseCode} $type ${FaultLog.describeBytes(it.responseBody.copyOf(minOf(it.responseBody.size, 600)), isCut = it.responseBody.size > 600)}"
            }
            is PlaybackException -> it.errorCodeName
            else -> "${it.javaClass.simpleName}: ${FaultLog.clean(it.message.orEmpty()).take(200)}"
        }
    }

    private inner class RecordingTeeDataSource(
        private val upstream: DataSource
    ) : DataSource {
        private var shouldTee: Boolean = false
        private var inspectedFirstChunk: Boolean = false

        private var number = 0
        private var openedAtMs = 0L
        private var received = 0L
        private var beginning: ByteArrayOutputStream? = null
        private var ownProbe: TransportProbe? = null
        private val isLogged get() = number in 1..LOGGED_REQUESTS

        private fun noteBeginning() {
            val bytes = beginning?.toByteArray() ?: return
            beginning = null
            if (isLogged) FaultLog.add("#$number brought " + FaultLog.describeBytes(bytes, isCut = bytes.size >= LOGGED_START))
        }

        private fun noteOpened(dataSpec: DataSpec, length: Long, type: String) {
            if (!isLogged) return
            val came = upstream.uri?.toString().orEmpty()
            FaultLog.add(
                "#$number answered ${(upstream as? HttpDataSource)?.responseCode ?: ""} after ${SystemClock.elapsedRealtime() - openedAtMs}ms, " +
                    "type=${type.ifEmpty { "none" }}, length=${if (length >= 0) length else "unknown"}" +
                    (if (dataSpec.position > 0) ", from ${dataSpec.position}" else "") + ", ${FaultLog.cleanUrl(dataSpec.uri.toString())}" +
                    if (came.isNotEmpty() && came != dataSpec.uri.toString()) " sent on to ${FaultLog.cleanUrl(came)}" else ""
            )
        }

        private fun noteFailure(e: Exception, what: String) {
            if (number <= LOGGED_FAILURES) FaultLog.add("#$number $what after ${SystemClock.elapsedRealtime() - openedAtMs}ms and $received bytes: ${describe(e)}")
        }

        override fun addTransferListener(transferListener: TransferListener) {
            upstream.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            number = requests.incrementAndGet()
            openedAtMs = SystemClock.elapsedRealtime()
            received = 0L
            val len = try {
                upstream.open(dataSpec)
            } catch (e: Exception) {
                noteFailure(e, "${FaultLog.cleanUrl(dataSpec.uri.toString())} failed")
                number = 0
                throw e
            }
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
            answerType = ct.substringBefore(';').trim()
            if (ct.contains("mpegurl")) playlistType = MimeTypes.APPLICATION_M3U8
            else if (ct.contains("dash+xml")) playlistType = MimeTypes.APPLICATION_MPD
            noteOpened(dataSpec, len, answerType)
            beginning = if (isLogged) ByteArrayOutputStream() else null
            ownProbe = if (isLogged) TransportProbe().also { probe = it } else null
            return len
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val n = try {
                upstream.read(buffer, offset, length)
            } catch (e: Exception) {
                noteFailure(e, "stopped")
                throw e
            }
            if (n > 0) {
                received += n
                receivedInAll.addAndGet(n.toLong())
                ownProbe?.feed(buffer, offset, n)
                beginning?.let {
                    it.write(buffer, offset, minOf(n, LOGGED_START - it.size()))
                    if (it.size() >= LOGGED_START) noteBeginning()
                }
            } else if (n < 0) noteBeginning()
            if (n > 0 && !inspectedFirstChunk) {
                inspectedFirstChunk = true
                val head = String(buffer, offset, minOf(n, 64), Charsets.UTF_8).trimStart('\uFEFF', ' ', '\r', '\n', '\t')
                if (head.startsWith("#EXTM3U")) playlistType = MimeTypes.APPLICATION_M3U8
                else if (head.contains("<MPD")) playlistType = MimeTypes.APPLICATION_MPD
                if (head.startsWith("#EXTM3U") || head.startsWith("<!DOCTYPE", true) ||
                    head.startsWith("<html", true) || head.startsWith("<MPD", true) ||
                    head.startsWith("WEBVTT", true)
                ) {
                    shouldTee = false
                }
            }
            if (n > 0 && shouldTee) {
                val tap = activeRecordingTap
                if (tap != null && _state.value.isLive && activeLiveChannelKey == tap.channelKey) {
                    runCatching { tap.onBytes(buffer, offset, n) }
                }
            }
            return n
        }

        override fun getUri(): Uri? = upstream.uri

        override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

        override fun close() {
            shouldTee = false
            inspectedFirstChunk = false
            noteBeginning()
            if (isLogged) FaultLog.add("#$number closed after ${SystemClock.elapsedRealtime() - openedAtMs}ms and $received bytes" + ownProbe?.summary().orEmpty().let { if (it.isEmpty()) "" else " ($it)" })
            number = 0
            ownProbe = null
            upstream.close()
        }
    }

    private val dynamicHttpFactory = DataSource.Factory {
        val raw = if (useNativeHttp) nativeHttpFactory.createDataSource() else okHttpFactory.createDataSource()
        RecordingTeeDataSource(raw)
    }

    val isBeingRecorded: Boolean get() = activeRecordingTap != null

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

    /** Reads the videos of Telegram. Set by the app when it has a connection to it. */
    @Volatile var telegramSource: (() -> DataSource)? = null

    private inner class AnySource : DataSource {
        private val listeners = ArrayList<TransferListener>()
        private var source: DataSource? = null

        override fun addTransferListener(transferListener: TransferListener) { listeners.add(transferListener) }

        override fun open(dataSpec: DataSpec): Long {
            val telegram = if (dataSpec.uri.scheme == TelegramLink.SCHEME) telegramSource else null
            val opened = telegram?.invoke() ?: DefaultDataSource(context, dynamicHttpFactory.createDataSource())
            listeners.forEach { opened.addTransferListener(it) }
            source = opened
            return opened.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = source!!.read(buffer, offset, length)
        override fun getUri(): Uri? = source?.uri
        override fun getResponseHeaders(): Map<String, List<String>> = source?.responseHeaders ?: emptyMap()
        override fun close() {
            source?.close()
            source = null
        }
    }

    private val dataSourceFactory = DataSource.Factory { AnySource() }

    private val extractorsFactory = DefaultExtractorsFactory()
        .setConstantBitrateSeekingEnabled(true)
        .setTsExtractorFlags(
            DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
        )

    private val renderersFactory = TunedRenderersFactory(context)
    private val bufferControl = BufferControl()

    private val loadErrors = object : DefaultLoadErrorHandlingPolicy(2) {
        // Asking again at once only keeps the subscription busy, or gets the same answer: the app decides what to try
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            val code = httpCodeOf(loadErrorInfo.exception)
            val final = code == HTTP_REFUSED || (!_state.value.isLive && code in listOf(401, 403, 404, 410))
            return if (final) C.TIME_UNSET else super.getRetryDelayMsFor(loadErrorInfo)
        }
    }

    private val subtitleReaders = SubtitleReaders(renderersFactory.subtitleTiming)

    private val mediaSourceFactory = StreamSources(
        DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory)
            .setSubtitleParserFactory(subtitleReaders)
            .setLoadErrorHandlingPolicy(loadErrors),
        dataSourceFactory, subtitleReaders, loadErrors
    )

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
        .setLoadControl(bufferControl)
        .build()

    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state

    private val _progress = MutableStateFlow(PlayerProgress())
    val progress: StateFlow<PlayerProgress> = _progress

    var currentUrl: String = ""
        private set

    /** The server refused the address. Returns true when the app will bring a new one. */
    var onLinkRejected: ((Int?) -> Boolean)? = null

    /** The stream stopped. Returns true when the app will start it again. */
    var onConnectionLost: ((hadPlayed: Boolean, refused: Boolean) -> Boolean)? = null
    var onReady: (() -> Unit)? = null
    /** The server cannot open the item in the middle, so it plays from its beginning. */
    var onStartIgnored: ((wantedMs: Long) -> Unit)? = null
    /** The place in the middle could not be reached. [opened] is false when the item itself did not open. */
    var onJumpFailed: ((wantedMs: Long, opened: Boolean) -> Unit)? = null

    private var currentHeaders: Map<String, String> = emptyMap()
    private var currentUserAgent: String = ""
    private var currentSubtitleFile: File? = null
    private var currentSubtitleLang: String = "he"
    private var subtitleFilesOpened: Int = 0
    private var currentStartPosMs: Long = 0L
    private var retryStage: Int = 0
    private var refusals: Int = 0
    private var waitingForApp: Boolean = false

    /** The stream that is open now has already reached a picture. */
    var hasPicture: Boolean = false
        private set

    /** The current item has already played, possibly through an earlier connection. */
    var hasPlayed: Boolean = false
        private set

    // An archive program is opened from its beginning, as it is from the list, and only then the player jumps.
    // Opened in the middle, a slow server does not find the place in the time a stream has to start.
    private var jumpsAfterOpening = false
    private var onlyOneTry = false
    private var jumpToMs = 0L // above zero until the place is reached
    private var isJumping = false
    private var hasArrived = false // the viewer has already seen the item from the right place
    private val jumpLimit = Runnable { failJump() }

    /** There is no picture yet, or not yet from the right place. */
    val isOpening: Boolean get() = !hasPicture || jumpToMs > 0L

    private fun forgetJump() {
        mainHandler.removeCallbacks(jumpLimit)
        jumpToMs = 0L
        isJumping = false
    }

    private fun failJump(opened: Boolean = true) {
        val wantedMs = jumpToMs
        currentStartPosMs = wantedMs
        hasPicture = false
        forgetJump()
        // It worked before, so this is a connection that was lost and not a server that cannot jump
        if (hasArrived) {
            if (!askForReconnect()) showError(CONNECTION_LOST)
            return
        }
        cancelStallWatchdog()
        exoPlayer.stop()
        showWaiting(reconnecting = false)
        onJumpFailed?.invoke(wantedMs, opened)
    }

    // Some playlists list ordinary files as channels. They end like a movie.
    private var liveItemIsFile: Boolean = false
    private var bufferedAtStallCheckMs: Long = 0L
    private val mainHandler = Handler(Looper.getMainLooper())
    private val stallWatchdog = Runnable { onStallTimeout() }

    private val isHttp: Boolean get() = currentUrl.startsWith("http", ignoreCase = true)
    private val isTelegram: Boolean get() = currentUrl.startsWith("${TelegramLink.SCHEME}://")

    /** Can stop in the middle and be opened again. */
    private val isNetwork: Boolean get() = isHttp || isTelegram

    private fun armStallWatchdog(timeoutMs: Long) {
        mainHandler.removeCallbacks(stallWatchdog)
        if (!isNetwork) return
        bufferedAtStallCheckMs = exoPlayer.bufferedPosition
        mainHandler.postDelayed(stallWatchdog, timeoutMs)
    }

    private fun cancelStallWatchdog() {
        mainHandler.removeCallbacks(stallWatchdog)
    }

    private fun onStallTimeout() {
        if (!isNetwork || isJumping || exoPlayer.playbackState != Player.STATE_BUFFERING) return
        FaultLog.add("still waiting after $sinceLaunch: hadPicture=$hasPicture, requests=${requests.get()}, bytes=${receivedInAll.get()}, inside: ${probe?.summary().orEmpty().ifEmpty { "nothing known" }}, ${decoded()}")
        FaultLog.save()
        if (!hasPicture && isDecoderSilent()) renderersFactory.avoidHardwareVideo = true
        if (onlyOneTry) {
            failJump(opened = false)
            return
        }
        if (hasPicture) {
            // Paused, or slow but still receiving: keep waiting
            if (!exoPlayer.playWhenReady || exoPlayer.bufferedPosition > bufferedAtStallCheckMs) {
                armStallWatchdog(freezeTimeoutMs())
                return
            }
        } else if (!hasPlayed && retryStage == LAST_PROFILE && wrongAnswer != null) {
            showError(wrongAnswer!!)
            return
        } else if (!hasPlayed && ((isHttp && tryNextFallbackProfile(408)) || askForFreshLink(408))) {
            return
        }
        if (!askForReconnect()) {
            showError(if (hasPlayed) CONNECTION_LOST else "Stream timed out — server did not send video data")
        }
    }

    /** Whether the video stopped before the decoder or inside it. */
    private fun decoded(): String {
        val video = exoPlayer.videoDecoderCounters ?: return "no video decoder"
        video.ensureUpdated()
        return "video decoder got ${video.queuedInputBufferCount} and gave ${video.renderedOutputBufferCount} shown, " +
            "${video.skippedOutputBufferCount} skipped, ${video.droppedBufferCount} dropped, ready ahead ${exoPlayer.totalBufferedDuration}ms"
    }

    /** Enough video is waiting and the decoder of the device took some of it, but no picture came out. */
    private fun isDecoderSilent(): Boolean {
        val video = exoPlayer.videoDecoderCounters ?: return false
        video.ensureUpdated()
        return video.queuedInputBufferCount > 0 && exoPlayer.totalBufferedDuration > 3_000L &&
            video.renderedOutputBufferCount + video.skippedOutputBufferCount + video.droppedBufferCount == 0
    }

    private fun freezeTimeoutMs(): Long = if (_state.value.isLive) LIVE_FREEZE_MS else FILE_FREEZE_MS

    /** The app is preparing the next connection. */
    fun showWaiting(reconnecting: Boolean = hasPlayed) {
        waitingForApp = true
        _state.value = _state.value.copy(isBuffering = true, isPlaying = false, isReconnecting = reconnecting, isRefused = refusals >= 2, errorMessage = null)
    }

    private fun askForFreshLink(httpCode: Int?): Boolean {
        FaultLog.add("asking for a new address ($httpCode)")
        cancelStallWatchdog()
        showWaiting()
        if (onLinkRejected?.invoke(httpCode) == true) return true
        waitingForApp = false
        return false
    }

    private fun askForReconnect(refused: Boolean = false): Boolean {
        if (!isNetwork) return false
        FaultLog.add("connecting again later (hadPlayed=$hasPlayed, refused=$refused)")
        cancelStallWatchdog()
        // Close the dead connection now: many servers allow only one at a time
        exoPlayer.stop()
        showWaiting()
        if (onConnectionLost?.invoke(hasPlayed, refused) == true) return true
        waitingForApp = false
        return false
    }

    init {
        exoPlayer.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) = FaultLog.add("video decoder $decoderName")
            override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) = FaultLog.add("sound decoder $decoderName")
            override fun onVideoCodecError(eventTime: AnalyticsListener.EventTime, videoCodecError: Exception) = FaultLog.add("video decoder failed: ${describe(videoCodecError)}")
            override fun onAudioCodecError(eventTime: AnalyticsListener.EventTime, audioCodecError: Exception) = FaultLog.add("sound decoder failed: ${describe(audioCodecError)}")
            override fun onAudioSinkError(eventTime: AnalyticsListener.EventTime, audioSinkError: Exception) = FaultLog.add("sound output failed: ${describe(audioSinkError)}")
            override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) = FaultLog.add("first picture after $sinceLaunch")
        })
        exoPlayer.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                // Reported late, after another stream was already opened
                if (playbackState != exoPlayer.playbackState) return
                if (playbackState == Player.STATE_READY && !hasPicture) FaultLog.add("ready after $sinceLaunch")
                else if (playbackState == Player.STATE_BUFFERING && hasPicture) FaultLog.add("stopped to fill the buffer")
                else if (playbackState == Player.STATE_ENDED) FaultLog.add("the stream ended")
                val dur = readSafeDurationMs()
                if (dur > 0L && dur != _progress.value.durationMs) {
                    _progress.value = _progress.value.copy(durationMs = dur)
                }
                when (playbackState) {
                    Player.STATE_READY -> {
                        cancelStallWatchdog()
                        val opened = !hasPicture
                        if (opened) {
                            hasPicture = true
                            hasPlayed = true
                            refusals = 0
                            liveItemIsFile = _state.value.isLive && dur > 0L && !exoPlayer.isCurrentMediaItemLive
                        }
                        if (_state.value.errorMessage != null || _state.value.isReconnecting || _state.value.isRefused) {
                            _state.value = _state.value.copy(errorMessage = null, isReconnecting = false, isRefused = false)
                        }
                        onlyOneTry = false
                        if (opened && jumpToMs > 0L && exoPlayer.isCurrentMediaItemSeekable) {
                            isJumping = true
                            mainHandler.postDelayed(jumpLimit, JUMP_MS)
                            exoPlayer.seekTo(jumpToMs)
                        } else {
                            forgetJump()
                            hasArrived = true
                            onReady?.invoke()
                            if (opened && !_state.value.isLive && currentStartPosMs > 0L && !exoPlayer.isCurrentMediaItemSeekable) {
                                onStartIgnored?.invoke(currentStartPosMs)
                            }
                        }
                    }
                    Player.STATE_BUFFERING -> if (hasPicture) armStallWatchdog(freezeTimeoutMs())
                    else -> cancelStallWatchdog()
                }
                _state.value = _state.value.copy(
                    isBuffering = playbackState == Player.STATE_BUFFERING || waitingForApp,
                    isPlaying = exoPlayer.isPlaying
                )
                // A broadcast has no end: the server closed the connection
                if (playbackState == Player.STATE_ENDED && _state.value.isLive && !liveItemIsFile && isHttp) {
                    if (!askForReconnect()) showError(CONNECTION_LOST)
                }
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

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                // While the TV changes its refresh rate the sound of HDMI disappears, as if headphones were pulled out
                if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY && isScreenChanging) {
                    mainHandler.postDelayed(playAfterScreenChange, 1_000L)
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                if (!tracks.isEmpty) FaultLog.add("tracks: " + tracks.groups.joinToString("; ") { group ->
                    group.getTrackFormat(0).let { "${it.sampleMimeType} ${it.codecs.orEmpty()} ${if (it.width > 0) "${it.width}x${it.height}" else ""}${if (it.channelCount > 0) "${it.channelCount}ch" else ""} supported=${group.isSupported} selected=${group.isSelected}" }
                })
                refreshTracks(tracks)
            }

            override fun onPlayerError(error: PlaybackException) {
                cancelStallWatchdog()
                FaultLog.add("error after $sinceLaunch: ${describe(error)}")
                FaultLog.save()
                if (isJumping || onlyOneTry) {
                    failJump(opened = isJumping)
                    return
                }
                val httpCode = httpCodeOf(error.cause)
                val notVideo = error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
                val list = playlistType
                if (notVideo && isHttp && list != null && openAs == null) {
                    openAs = list
                    launch(profileFor(retryStage) ?: profileFor(0)!!)
                    return
                }
                if (notVideo && !hasPlayed) wrongAnswer = errorDetail(error)
                if (httpCode == HTTP_REFUSED) {
                    refusals++
                    if (!askForReconnect(refused = true)) showError(SERVER_REFUSED)
                    return
                }
                val rejected = httpCode in listOf(401, 403, 404, 405)
                val connectionProblem = isConnectionProblem(error, httpCode)
                if (hasPlayed && isScreenChanging && error.errorCode in SOUND_ERRORS) {
                    currentStartPosMs = resumePositionMs()
                    launch(profileFor(retryStage) ?: profileFor(0)!!)
                    return
                }
                if (hasPlayed) {
                    // It worked until now, so the address and headers are right: connect again instead of trying others
                    if (rejected && askForFreshLink(httpCode)) return
                    if ((_state.value.isLive || rejected || connectionProblem) && askForReconnect()) return
                    showError(if (rejected || connectionProblem) CONNECTION_LOST else errorDetail(error))
                    return
                }
                // For VOD/Episode HTTP 401/403: stage 0 tried clean VLC, stage 1 tries MAG250 full portal headers -> if both 403, refresh token & flip strategy!
                if (!_state.value.isLive && httpCode in listOf(401, 403) && retryStage >= 2 && askForFreshLink(httpCode)) return
                // A missing file stays missing whoever asks for it
                val archiveHasOtherAddress = jumpsAfterOpening && retryStage < LAST_PROFILE
                if (!_state.value.isLive && httpCode in listOf(404, 410) && retryStage >= 1 && !archiveHasOtherAddress) {
                    if (!askForFreshLink(httpCode)) showError(errorDetail(error))
                    return
                }
                if (isHttp && tryNextFallbackProfile(httpCode, notVideo)) return
                wrongAnswer?.let { showError(it); return }
                if ((rejected || (!_state.value.isLive && httpCode == 408)) && askForFreshLink(httpCode)) return
                if (connectionProblem && askForReconnect()) return
                showError(errorDetail(error))
            }
        })
    }

    private fun errorDetail(error: PlaybackException): String = when (val code = httpCodeOf(error.cause)) {
        401, 403 -> "The server refuses to play this ($code)"
        404, 410 -> "The server does not have this file ($code)"
        // The kind of the answer helps to understand a report of a viewer
        else -> if (isHttp && error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED) {
            listOf(NOT_VIDEO, answerType.take(60)).filter { it.isNotEmpty() }.joinToString("\n")
        } else generateSequence<Throwable>(error) { it.cause }.take(6).firstNotNullOfOrNull { (it as? TelegramError)?.text }
            ?: listOfNotNull(error.errorCodeName, error.cause?.message?.take(120)).joinToString(": ")
    }

    private fun isConnectionProblem(error: PlaybackException, httpCode: Int?): Boolean =
        if (httpCode != null) {
            httpCode == 408 || httpCode == 429 || httpCode >= 500
        } else {
            error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW
        }

    fun applySettings(settings: AppSettings) {
        configuredGlobalUa = settings.globalUserAgent.trim()
        bufferControl.size = settings.bufferSize
        renderersFactory.preferSoftwareVideo = settings.decoderMode == "software"
        renderersFactory.audioDelayMs = settings.audioOffsetMs

        // ExoPlayer changes the rate only on screens that do it without going black, and over HDMI almost none do.
        // The app measures the rate here, and ScreenRate changes the mode of the screen.
        exoPlayer.videoChangeFrameRateStrategy = C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
        tunneling = settings.enableTunneling
        if (settings.enableAfr != measuresFrameRate) {
            measuresFrameRate = settings.enableAfr
            forgetFrameRate()
            if (measuresFrameRate) exoPlayer.setVideoFrameMetadataListener(frameListener)
            else exoPlayer.clearVideoFrameMetadataListener(frameListener)
            refreshTracks(exoPlayer.currentTracks)
        }

        // Sound that the TV or the amplifier can decode (AC3, DTS) is passed to them as it is, without a setting
        trackSelector.parameters = trackSelector.buildUponParameters().setTunnelingEnabled(settings.enableTunneling).build()
    }

    // ==================== FRAME RATE ====================

    private val _frameRate = MutableStateFlow(0f)

    /** Pictures a second of the video that plays. Zero until it is known, and when the setting is off. */
    val frameRate: StateFlow<Float> = _frameRate

    private var measuresFrameRate = false
    private var tunneling = false
    @Volatile private var meter = FrameRateMeter()

    private val frameListener = VideoFrameMetadataListener { presentationTimeUs, _, _, _ ->
        val used = meter
        val rate = used.add(presentationTimeUs) ?: return@VideoFrameMetadataListener
        mainHandler.post { if (used === meter && measuresFrameRate) onFrameRate(rate) }
    }

    private fun onFrameRate(rate: Float) {
        if (_frameRate.value == rate) return
        _frameRate.value = rate
        _state.value = _state.value.copy(quality = _state.value.quality.copy(fps = rate))
    }

    private fun forgetFrameRate() {
        meter = FrameRateMeter()
        _frameRate.value = 0f
    }

    private var screenChangeUntilMs = 0L
    private val isScreenChanging: Boolean get() = SystemClock.elapsedRealtime() < screenChangeUntilMs
    private val playAfterScreenChange = Runnable { if (currentUrl.isNotBlank() && hasPicture) exoPlayer.play() }

    /** The TV is about to go black for a moment. */
    fun onScreenChange() {
        screenChangeUntilMs = SystemClock.elapsedRealtime() + SCREEN_CHANGE_MS
    }

    /** The viewer left: nothing may start to play by itself. */
    fun forgetScreenChange() {
        screenChangeUntilMs = 0L
        mainHandler.removeCallbacks(playAfterScreenChange)
    }

    private fun httpCodeOf(error: Throwable?): Int? {
        var cur: Throwable? = error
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

    private class RequestProfile(val url: String, val headers: Map<String, String>, val useNative: Boolean)

    /** The ways to ask a server for the same stream, in the order they are tried. Null when a way does not fit this stream. */
    private fun profileFor(stage: Int): RequestProfile? {
        val live = _state.value.isLive
        return when (stage) {
            0 -> {
                val ua = currentUserAgent
                    .ifBlank { configuredGlobalUa }
                    .ifBlank { if (!live) UA_VLC else (currentHeaders["User-Agent"]?.takeIf { it.isNotBlank() } ?: UA_VLC) }
                val headers = hashMapOf("User-Agent" to ua)
                if (live) currentHeaders["Referer"]?.takeIf { it.isNotBlank() }?.let { headers["Referer"] = it }
                RequestProfile(currentUrl, headers, useNative = false)
            }
            // For VOD/Series on Stalker CDNs (e.g. zen4k/vtcdn), try full MAG250 portal headers (UA + Cookie + Referer) right after clean VLC!
            1 -> if (!live && currentHeaders.isNotEmpty()) {
                RequestProfile(currentUrl, currentHeaders, useNative = true)
            } else {
                RequestProfile(currentUrl, mapOf("User-Agent" to configuredGlobalUa.ifBlank { UA_VLC }), useNative = true)
            }
            2 -> RequestProfile(currentUrl, mapOf("User-Agent" to UA_LAVF), useNative = true)
            3 -> if (currentHeaders.isEmpty()) null else RequestProfile(currentUrl, currentHeaders, useNative = false)
            4 -> RequestProfile(currentUrl, mapOf("User-Agent" to UA_CHROME), useNative = false)
            LAST_PROFILE -> if (!live && !jumpsAfterOpening) null else swapLiveExtension(currentUrl)?.let {
                RequestProfile(it, mapOf("User-Agent" to UA_VLC), useNative = true)
            }
            else -> null
        }
    }

    private fun tryNextFallbackProfile(httpCode: Int?, notVideo: Boolean = false): Boolean {
        val isHttpAccessOrMethodErr = httpCode in listOf(401, 403, 404, 405, 406, 408, 429, 500, 502, 503)
        while (retryStage < LAST_PROFILE) {
            if (jumpsAfterOpening && retryStage in 1 until LAST_PROFILE && httpCode !in listOf(401, 403)) {
                // Some servers give the archive only as a list of parts, or only as one stream
                retryStage = LAST_PROFILE - 1
            } else if (!isHttpAccessOrMethodErr && retryStage >= 2) {
                // Asking as another player does not change what comes, but the other address of a broadcast may
                if (!notVideo || !_state.value.isLive) return false
                retryStage = LAST_PROFILE - 1
            }
            retryStage++
            if (retryStage == LAST_PROFILE) openAs = null
            val profile = profileFor(retryStage) ?: continue
            launch(profile)
            return true
        }
        return false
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

    /** Where to continue the current item if it has to be opened again. */
    fun resumePositionMs(): Long = when {
        _state.value.isLive && !liveItemIsFile -> 0L
        jumpToMs > 0L -> jumpToMs
        hasPicture -> exoPlayer.currentPosition.coerceAtLeast(0L)
        else -> currentStartPosMs
    }

    /**
     * [jumpsAfterOpening]: open the item from its beginning and then go to [startPositionMs].
     * [onlyOneTry]: the server is known to work, so ask in the way that worked, and do not insist if this does not open.
     */
    fun prepareLoading(
        title: String, subtitle: String, isLive: Boolean, liveChannelKey: String = "", startPositionMs: Long = 0L,
        jumpsAfterOpening: Boolean = false, onlyOneTry: Boolean = false
    ) {
        forgetJump()
        this.jumpsAfterOpening = jumpsAfterOpening
        this.onlyOneTry = onlyOneTry
        hasArrived = false
        val nextKey = if (isLive) liveChannelKey else ""
        notifyTapIfChannelChanged(nextKey)
        activeLiveChannelKey = nextKey
        cancelStallWatchdog()
        waitingForApp = false
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        exoPlayer.playWhenReady = true
        currentUrl = ""
        currentSubtitleFile = null
        setSubtitleDelay(0L)
        forgetFrameRate()
        currentStartPosMs = startPositionMs
        FaultLog.add("==== ${if (isLive) "channel" else "item"}: $title")
        if (!onlyOneTry) {
            retryStage = 0
            openAs = null
        }
        wrongAnswer = null
        renderersFactory.avoidHardwareVideo = false
        refusals = 0
        hasPicture = false
        hasPlayed = false
        liveItemIsFile = false
        _progress.value = PlayerProgress(startPositionMs, 0L)
        _state.value = _state.value.copy(
            title = title,
            subtitle = subtitle,
            isLive = isLive,
            isPlaying = false,
            isBuffering = true,
            isReconnecting = false,
            isRefused = false,
            errorMessage = null,
            quality = StreamQualityInfo(),
            audioTracks = emptyList(),
            subtitleTracks = emptyList()
        )
    }

    fun showError(message: String) {
        FaultLog.add("told the viewer: $message")
        FaultLog.save()
        notifyTapIfChannelChanged("")
        cancelStallWatchdog()
        forgetJump()
        waitingForApp = false
        exoPlayer.stop()
        _state.value = _state.value.copy(
            isBuffering = false,
            isPlaying = false,
            isReconnecting = false,
            isRefused = false,
            errorMessage = message
        )
    }

    /**
     * Opens the item that [prepareLoading] announced. [startPositionMs] comes from [resumePositionMs] when the same item
     * is opened again; subtitles, pause and the request headers that worked are kept.
     */
    fun playStream(
        url: String,
        headers: Map<String, String>,
        startPositionMs: Long = 0L,
        customUserAgent: String = "",
        liveChannelKey: String = ""
    ) {
        waitingForApp = false
        val cleanUrl = url.trim()
        val lower = cleanUrl.lowercase()
        if (!(lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("rtsp://") || lower.startsWith("file://") || lower.startsWith("${TelegramLink.SCHEME}://"))) {
            showError("Invalid stream URL returned by server")
            return
        }
        val nextKey = if (_state.value.isLive) liveChannelKey else ""
        notifyTapIfChannelChanged(nextKey)
        activeLiveChannelKey = nextKey

        currentUrl = cleanUrl
        currentHeaders = headers
        currentUserAgent = customUserAgent.trim()
        currentStartPosMs = startPositionMs
        // After a refusal also the way of asking changes, in case that is what the server does not like
        if (!hasPlayed && !onlyOneTry) retryStage = refusals % 3
        launch(profileFor(retryStage) ?: profileFor(0)!!)
    }

    private fun launch(profile: RequestProfile) {
        meter = FrameRateMeter()
        renderersFactory.subtitleTiming.lines = null
        useNativeHttp = profile.useNative
        mediaSourceFactory.parts.strict = retryStage == 1
        answerType = ""
        playlistType = null
        val cleanHeaders = HashMap<String, String>()
        profile.headers.forEach { (k, v) -> if (v.isNotBlank()) cleanHeaders[k] = v }
        val ua = cleanHeaders["User-Agent"] ?: UA_VLC

        okHttpFactory.setUserAgent(ua)
        okHttpFactory.setDefaultRequestProperties(cleanHeaders)
        nativeHttpFactory.setUserAgent(ua)
        nativeHttpFactory.setDefaultRequestProperties(cleanHeaders)

        requests.set(0)
        receivedInAll.set(0L)
        probe = null
        launchedAtMs = SystemClock.elapsedRealtime()
        FaultLog.hidePartsOf(profile.url)
        FaultLog.add("try $retryStage as $ua${if (profile.useNative) " (system)" else ""}${openAs?.let { ", as $it" } ?: ""}${if (renderersFactory.avoidHardwareVideo) ", software decoder" else ""}: ${FaultLog.cleanUrl(profile.url)}")

        val externalSubtitleFile = currentSubtitleFile
        val itemBuilder = MediaItem.Builder().setUri(Uri.parse(profile.url))
        if (openAs != null) {
            // Its own list says how far from the present it can be played
            itemBuilder.setMimeType(openAs)
        } else if (_state.value.isLive) {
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
                .setId(SubtitleReaders.FILE_ID + ++subtitleFilesOpened)
                .setMimeType(mime)
                .setLanguage(currentSubtitleLang)
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                .build()
            itemBuilder.setSubtitleConfigurations(listOf(subCfg))
        }

        hasPicture = false
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        forgetJump()
        if (jumpsAfterOpening) jumpToMs = currentStartPosMs
        exoPlayer.setMediaItem(itemBuilder.build(), if (jumpToMs > 0L) 0L else currentStartPosMs)
        exoPlayer.prepare()
        _state.value = _state.value.copy(isBuffering = true, errorMessage = null)
        armStallWatchdog(if (isTelegram) TELEGRAM_START_MS else if (hasPlayed || onlyOneTry || jumpsAfterOpening) RESTART_TIMEOUT_MS else START_TIMEOUT_MS)
    }

    fun attachExternalSubtitle(file: File, language: String = "he") {
        if (currentUrl.isBlank()) return
        currentStartPosMs = resumePositionMs()
        currentSubtitleFile = file
        currentSubtitleLang = language
        setSubtitleDelay(0L)
        launch(profileFor(retryStage) ?: return)
    }

    /** Until another video or another subtitle file is opened. */
    fun setSubtitleDelay(delayMs: Long) {
        val delay = delayMs.coerceIn(-MAX_SUBTITLE_DELAY_MS, MAX_SUBTITLE_DELAY_MS)
        renderersFactory.subtitleTiming.delayMs = delay
        if (_state.value.subtitleDelayMs != delay) _state.value = _state.value.copy(subtitleDelayMs = delay)
    }

    fun togglePlayPause() {
        mainHandler.removeCallbacks(playAfterScreenChange)
        if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
    }

    fun seekBy(deltaMs: Long) {
        if (jumpToMs > 0L && !isJumping) { // still opening from the beginning
            jumpToMs = (jumpToMs + deltaMs).coerceAtLeast(0L)
            currentStartPosMs = jumpToMs
            _progress.value = _progress.value.copy(positionMs = jumpToMs)
            return
        }
        val dur = readSafeDurationMs()
        val cur = exoPlayer.currentPosition.coerceAtLeast(0L)
        val target = if (dur > 0L) (cur + deltaMs).coerceIn(0L, dur) else (cur + deltaMs).coerceAtLeast(0L)
        exoPlayer.seekTo(target)
        if (isJumping) jumpToMs = target.coerceAtLeast(1L)
        if (!hasPicture) currentStartPosMs = target
        pollProgress(force = true)
    }

    fun stop() {
        notifyTapIfChannelChanged("")
        activeLiveChannelKey = ""
        cancelStallWatchdog()
        forgetJump()
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        waitingForApp = false
        currentUrl = ""
        retryStage = 0
        _progress.value = PlayerProgress(0L, 0L)
        _state.value = _state.value.copy(isPlaying = false, isBuffering = false, isReconnecting = false, isRefused = false, errorMessage = null)
    }

    /** Closes the connection while the app is hidden. [resumePositionMs] stays valid for opening the item again. */
    fun closeConnection() {
        notifyTapIfChannelChanged("")
        cancelStallWatchdog()
        // The place itself is kept, for opening the item again
        mainHandler.removeCallbacks(jumpLimit)
        isJumping = false
        waitingForApp = false
        exoPlayer.stop()
        _state.value = _state.value.copy(isPlaying = false, isBuffering = false, isReconnecting = false, isRefused = false)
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
        if (!hasPicture || jumpToMs > 0L || exoPlayer.mediaItemCount == 0) return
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
                                fps = _frameRate.value.takeIf { it > 0f } ?: if (fmt.frameRate > 0f) fmt.frameRate else q.fps,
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
        // With tunneling the pictures do not pass through the app, so only what the file declares is known
        if (measuresFrameRate && tunneling) standardRate(q.fps)?.let { onFrameRate(it) }
    }

    fun release() {
        mainHandler.removeCallbacks(playAfterScreenChange)
        notifyTapIfChannelChanged("")
        activeLiveChannelKey = ""
        cancelStallWatchdog()
        exoPlayer.release()
    }
}
