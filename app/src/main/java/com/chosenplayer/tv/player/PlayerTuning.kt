package com.chosenplayer.tv.player

import android.content.Context
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.upstream.DefaultAllocator

/**
 * How much video is kept ready. ExoPlayer accepts this only when it is created, so the choice is made here for every stream that opens.
 * [capBytes] keeps a channel in 4K from filling the memory of a small TV: from there on the device stops again and again to clean it.
 */
@OptIn(UnstableApi::class)
class BufferControl(private val capBytes: Int = capFor(Runtime.getRuntime().maxMemory())) : LoadControl {
    private val allocator = DefaultAllocator(true, 64 * 1024)
    private val bySize = mapOf(
        "small" to control(minMs = 8_000, maxMs = 20_000, startMs = 800, restartMs = 1_500),
        "medium" to control(minMs = 15_000, maxMs = 50_000, startMs = 1_500, restartMs = 2_500),
        "large" to control(minMs = 30_000, maxMs = 90_000, startMs = 4_000, restartMs = 6_000)
    )

    /** Used from the next stream that opens. */
    @Volatile var size: String = "medium"

    /** The stream that opens now is a broadcast. */
    @Volatile var live: Boolean = false

    private var stops = 0
    private var isStopped = false

    // Only the thread of the player touches this one
    private var active: DefaultLoadControl = bySize.getValue("medium")

    private fun control(minMs: Int, maxMs: Int, startMs: Int, restartMs: Int) = DefaultLoadControl.Builder()
        .setAllocator(allocator)
        .setBufferDurationsMs(minMs, maxMs, startMs, restartMs)
        .setTargetBufferBytes(capBytes)
        .setPrioritizeTimeOverSizeThresholds(true)
        .build()

    override fun onPrepared(playerId: PlayerId) {
        val wanted = bySize[size] ?: bySize.getValue("medium")
        if (wanted !== active) {
            active.onReleased(playerId)
            active = wanted
        }
        stops = 0
        isStopped = false
        active.onPrepared(playerId)
    }

    override fun onTracksSelected(
        playerId: PlayerId,
        timeline: Timeline,
        mediaPeriodId: MediaSource.MediaPeriodId,
        renderers: Array<out Renderer>,
        trackGroups: TrackGroupArray,
        trackSelections: Array<out ExoTrackSelection>
    ) = active.onTracksSelected(playerId, timeline, mediaPeriodId, renderers, trackGroups, trackSelections)

    override fun onStopped(playerId: PlayerId) = active.onStopped(playerId)
    override fun onReleased(playerId: PlayerId) = active.onReleased(playerId)
    override fun getAllocator(): Allocator = allocator
    override fun getBackBufferDurationUs(playerId: PlayerId): Long = 0L
    override fun retainBackBufferFromKeyframe(playerId: PlayerId): Boolean = false
    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean =
        active.shouldContinueLoading(parameters) && !isFull(parameters)

    /** A broadcast that stops again and again waits a little longer each time: one pause instead of many small ones. */
    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        if (parameters.rebuffering && !isStopped) {
            isStopped = true
            stops++
        }
        val starts = isFull(parameters) || active.shouldStartPlayback(parameters) &&
            (!live || !parameters.rebuffering || parameters.bufferedDurationUs >= wantedAfterStopUs(parameters.targetLiveOffsetUs))
        if (starts) isStopped = false
        return starts
    }

    private fun wantedAfterStopUs(behindLiveUs: Long): Long {
        val wanted = AFTER_STOP_US[(stops - 1).coerceIn(AFTER_STOP_US.indices)]
        return if (behindLiveUs == C.TIME_UNSET) wanted else minOf(wanted, behindLiveUs / 2)
    }

    private fun isFull(parameters: LoadControl.Parameters) =
        parameters.bufferedDurationUs >= ALWAYS_US && allocator.totalBytesAllocated >= capBytes

    internal companion object {
        /** This much is kept however heavy the video is. */
        private const val ALWAYS_US = 4_000_000L
        private val AFTER_STOP_US = longArrayOf(0L, 5_000_000L, 8_000_000L)

        fun capFor(memory: Long): Int = (memory / 4).coerceIn(24L * 1024 * 1024, 100L * 1024 * 1024).toInt()
    }
}

/** Decoders and sound output that follow the settings while the player runs. */
@OptIn(UnstableApi::class)
class TunedRenderersFactory(context: Context) : DefaultRenderersFactory(context) {
    /** Used from the next stream that opens. */
    @Volatile var preferSoftwareVideo: Boolean = false

    /** The decoder of the device gives no picture for the stream that is open now. */
    @Volatile var avoidHardwareVideo: Boolean = false

    /** Above zero the sound is heard later, below zero earlier. Works at once. */
    @Volatile var audioDelayMs: Int = 0

    val subtitleTiming = SubtitleTiming()

    init {
        setExtensionRendererMode(EXTENSION_RENDERER_MODE_ON)
        setEnableDecoderFallback(true)
        setMediaCodecSelector { mimeType, secure, tunneling ->
            val found = MediaCodecSelector.DEFAULT.getDecoderInfos(mimeType, secure, tunneling)
            if (preferSoftwareVideo || avoidHardwareVideo) softwareFirst(mimeType, found) else found
        }
    }

    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink? {
        val sink = super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams) ?: return null
        return DelayedAudioSink(sink) { audioDelayMs * 1_000L }
    }

    override fun buildTextRenderers(context: Context, output: TextOutput, outputLooper: Looper, extensionRendererMode: Int, out: ArrayList<Renderer>) {
        val gate = LinesGate(output)
        val usual = ArrayList<Renderer>()
        super.buildTextRenderers(context, gate, outputLooper, extensionRendererMode, usual)
        usual.mapTo(out) { ShiftedTextRenderer(it, gate, outputLooper, subtitleTiming) }
    }
}

@OptIn(UnstableApi::class)
internal fun softwareFirst(mimeType: String, found: List<MediaCodecInfo>): List<MediaCodecInfo> =
    if (MimeTypes.isVideo(mimeType)) found.sortedByDescending { it.softwareOnly } else found

/** The picture follows the clock of the sound: a clock that runs ahead shows the picture earlier, so the sound comes later. */
@OptIn(UnstableApi::class)
internal class DelayedAudioSink(sink: AudioSink, private val delayUs: () -> Long) : ForwardingAudioSink(sink) {
    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val position = super.getCurrentPositionUs(sourceEnded)
        return if (position == AudioSink.CURRENT_POSITION_NOT_SET) position else position + delayUs()
    }
}
