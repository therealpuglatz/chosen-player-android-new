package com.chosenplayer.tv.player

import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.Consumer
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererConfiguration
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser

/** When the subtitles are shown. Shared by the player and by the part of it that draws the lines. */
class SubtitleTiming {
    /** Above zero the subtitles come later, below zero earlier. Works at once, without opening the stream again. */
    @Volatile var delayMs: Long = 0L

    /** All the lines of the subtitle file that was read last. */
    @Volatile internal var lines: FileLines? = null
}

/**
 * A subtitle file in memory. ExoPlayer drops the lines that passed, and after a jump it reads only from the new place,
 * so with a delay the lines just before that place would be missing.
 */
@OptIn(UnstableApi::class)
internal class FileLines(val fileId: String, all: List<CuesWithTiming>, private val onlyLast: Boolean) {
    private val lines = all.sortedBy { it.startTimeUs }

    fun at(timeUs: Long): List<Cue> {
        var found: List<Cue> = emptyList()
        for (i in lines.indices) {
            val line = lines[i]
            if (line.startTimeUs > timeUs) break
            val endUs = if (line.durationUs != C.TIME_UNSET) line.endTimeUs else lines.getOrNull(i + 1)?.startTimeUs ?: Long.MAX_VALUE
            found = when {
                timeUs >= endUs -> if (onlyLast) emptyList() else found
                onlyLast || found.isEmpty() -> line.cues
                else -> found + line.cues
            }
        }
        return found
    }
}

/** Reads subtitles as usual, and keeps the lines of a file that the viewer loaded. */
@OptIn(UnstableApi::class)
class SubtitleReaders(private val timing: SubtitleTiming) : SubtitleParser.Factory {
    private val usual = DefaultSubtitleParserFactory()

    override fun supportsFormat(format: Format): Boolean = usual.supportsFormat(format)
    override fun getCueReplacementBehavior(format: Format): Int = usual.getCueReplacementBehavior(format)

    override fun create(format: Format): SubtitleParser {
        val reader = usual.create(format)
        val fileId = format.id?.takeIf { it.startsWith(FILE_ID) } ?: return reader
        return Keeping(reader, fileId)
    }

    private inner class Keeping(private val reader: SubtitleParser, private val fileId: String) : SubtitleParser {
        override fun parse(data: ByteArray, offset: Int, length: Int, options: SubtitleParser.OutputOptions, output: Consumer<CuesWithTiming>) {
            val all = ArrayList<CuesWithTiming>()
            reader.parse(data, offset, length, options) { line ->
                all.add(line)
                output.accept(line)
            }
            if (options.startTimeUs == C.TIME_UNSET || options.outputAllCues) {
                timing.lines = FileLines(fileId, all, reader.cueReplacementBehavior == Format.CUE_REPLACEMENT_BEHAVIOR_REPLACE)
            }
        }

        override fun reset() = reader.reset()
        override fun getCueReplacementBehavior(): Int = reader.cueReplacementBehavior
    }

    companion object {
        const val FILE_ID = "loaded-file-"
    }
}

/** Lets the lines of the usual renderer through, unless [ShiftedTextRenderer] shows the lines of a file itself. */
@OptIn(UnstableApi::class)
internal class LinesGate(val screen: TextOutput) : TextOutput {
    @Volatile var closed = false

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onCues(cues: List<Cue>) { if (!closed) screen.onCues(cues) }
    override fun onCues(cueGroup: CueGroup) { if (!closed) screen.onCues(cueGroup) }
}

/** Shows subtitles by a clock that is behind or ahead of the picture. */
@OptIn(UnstableApi::class)
internal class ShiftedTextRenderer(
    private val usual: Renderer,
    private val gate: LinesGate,
    outputLooper: Looper,
    private val timing: SubtitleTiming
) : Renderer by usual {
    private val screen = Handler(outputLooper)
    private var fileId: String? = null
    private var streamOffsetUs = 0L
    private var shown: List<Cue>? = null

    private fun follow(formats: Array<out Format>, offsetUs: Long) {
        // Sources that are played together get a number before the name
        fileId = formats.firstOrNull()?.id?.substringAfterLast(':')?.takeIf { it.startsWith(SubtitleReaders.FILE_ID) }
        gate.closed = fileId != null
        streamOffsetUs = offsetUs
        shown = null
    }

    override fun enable(
        configuration: RendererConfiguration, formats: Array<out Format>, stream: SampleStream, positionUs: Long,
        joining: Boolean, mayRenderStartOfStream: Boolean, startPositionUs: Long, offsetUs: Long, mediaPeriodId: MediaSource.MediaPeriodId
    ) {
        follow(formats, offsetUs)
        usual.enable(configuration, formats, stream, positionUs, joining, mayRenderStartOfStream, startPositionUs, offsetUs, mediaPeriodId)
    }

    override fun replaceStream(formats: Array<out Format>, stream: SampleStream, startPositionUs: Long, offsetUs: Long, mediaPeriodId: MediaSource.MediaPeriodId) {
        follow(formats, offsetUs)
        usual.replaceStream(formats, stream, startPositionUs, offsetUs, mediaPeriodId)
    }

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        val lineUs = positionUs - timing.delayMs * 1_000L
        usual.render(lineUs, elapsedRealtimeUs)
        val id = fileId ?: return
        val now = timing.lines?.takeIf { it.fileId == id }?.at(lineUs - streamOffsetUs) ?: emptyList()
        if (now != shown) show(now, positionUs - streamOffsetUs)
    }

    // Late lines must not hold the end of the movie, and the next episode
    override fun isEnded(): Boolean = usual.isEnded || usual.hasReadStreamToEnd()

    override fun disable() {
        usual.disable()
        if (fileId != null) show(emptyList(), 0L)
        fileId = null
    }

    private fun show(cues: List<Cue>, timeUs: Long) {
        shown = cues
        screen.post {
            @Suppress("DEPRECATION")
            gate.screen.onCues(cues)
            gate.screen.onCues(CueGroup(cues, timeUs))
        }
    }

    // Kotlin does not pass on by itself what has a default in Java
    override fun handleMessage(messageType: Int, message: Any?) = usual.handleMessage(messageType, message)
    override fun getDurationToProgressUs(positionUs: Long, elapsedRealtimeUs: Long): Long = usual.getDurationToProgressUs(positionUs, elapsedRealtimeUs)
    override fun setPlaybackSpeed(currentPlaybackSpeed: Float, targetPlaybackSpeed: Float) = usual.setPlaybackSpeed(currentPlaybackSpeed, targetPlaybackSpeed)
    override fun enableMayRenderStartOfStream() = usual.enableMayRenderStartOfStream()
    override fun release() = usual.release()
}
