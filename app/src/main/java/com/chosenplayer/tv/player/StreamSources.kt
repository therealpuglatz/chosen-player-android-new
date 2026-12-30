package com.chosenplayer.tv.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsMediaChunkExtractor
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SniffFailure
import androidx.media3.extractor.text.SubtitleExtractor
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor

/**
 * Opens lists of parts (HLS) with [BroadcastParts], and everything else as the library does.
 * The library does not let anybody choose how the parts are read, so lists are put together here.
 */
@OptIn(UnstableApi::class)
class StreamSources(
    private val usual: DefaultMediaSourceFactory,
    private val dataSources: DataSource.Factory,
    private val subtitles: SubtitleParser.Factory,
    private val errors: LoadErrorHandlingPolicy
) : MediaSource.Factory by usual {
    val parts = BroadcastParts(subtitles)

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val what = mediaItem.localConfiguration ?: return usual.createMediaSource(mediaItem)
        if (Util.inferContentTypeForUriAndMimeType(what.uri, what.mimeType) != C.CONTENT_TYPE_HLS) return usual.createMediaSource(mediaItem)
        val list = HlsMediaSource.Factory(dataSources)
            .setExtractorFactory(parts)
            .setLoadErrorHandlingPolicy(errors)
            .createMediaSource(mediaItem)
        if (what.subtitleConfigurations.isEmpty()) return list
        return MergingMediaSource(list, *what.subtitleConfigurations.map { subtitleSource(it) }.toTypedArray())
    }

    /** A subtitle file that the viewer loaded, in the way the library opens it. */
    private fun subtitleSource(file: MediaItem.SubtitleConfiguration): MediaSource {
        val format = Format.Builder()
            .setSampleMimeType(file.mimeType)
            .setLanguage(file.language)
            .setSelectionFlags(file.selectionFlags)
            .setRoleFlags(file.roleFlags)
            .setLabel(file.label)
            .setId(file.id)
            .build()
        val reader = ExtractorsFactory { arrayOf<Extractor>(SubtitleExtractor(subtitles.create(format), format)) }
        return ProgressiveMediaSource.Factory(dataSources, reader)
            .setLoadErrorHandlingPolicy(errors)
            .createMediaSource(MediaItem.fromUri(file.uri))
    }
}

/**
 * Reads a broadcast that comes in one piece (.ts). Channels that do not mark where a picture begins need another way of
 * reading, but in a channel that has the marks that way cuts every picture in two, and the decoder gets halves: small jumps.
 */
@OptIn(UnstableApi::class)
class BroadcastStreams : ExtractorsFactory {
    /** Read the next stream without looking for the marks, in case what they say does not fit it. */
    @Volatile var withoutMarks: Boolean = false

    private fun reader(flags: Int) = DefaultExtractorsFactory()
        .setConstantBitrateSeekingEnabled(true)
        .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or flags)

    private val marked = reader(0)
    private val unmarked = reader(DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS)

    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled: Boolean): ExtractorsFactory {
        marked.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled)
        unmarked.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled)
        return this
    }

    override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory): ExtractorsFactory {
        marked.setSubtitleParserFactory(subtitleParserFactory)
        unmarked.setSubtitleParserFactory(subtitleParserFactory)
        return this
    }

    override fun createExtractors(): Array<Extractor> = createExtractors(Uri.EMPTY, emptyMap())

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> {
        val others = unmarked.createExtractors(uri, responseHeaders)
        if (withoutMarks) return others
        val forUnmarked = others.firstOrNull { it.underlyingImplementation is TsExtractor }
        val all = marked.createExtractors(uri, responseHeaders)
        for (i in all.indices) {
            if (forUnmarked != null && all[i].underlyingImplementation is TsExtractor) all[i] = Chooser(all[i], forUnmarked)
        }
        return all
    }

    private class Chooser(private val forMarked: Extractor, private val forUnmarked: Extractor) : Extractor {
        private var chosen = forUnmarked

        override fun sniff(input: ExtractorInput): Boolean {
            if (!forMarked.sniff(input)) return false
            // Not known: as it always was, because that way shows a picture in every channel
            chosen = if (PictureMarks.lookIn(input, LOOK_AT) == true) forMarked else forUnmarked
            return true
        }

        override fun getSniffFailureDetails(): List<SniffFailure> = forMarked.sniffFailureDetails
        override fun init(output: ExtractorOutput) = chosen.init(output)
        override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int = chosen.read(input, seekPosition)
        override fun seek(position: Long, timeUs: Long) = chosen.seek(position, timeUs)
        override fun release() {
            forMarked.release()
            forUnmarked.release()
        }
        override fun getUnderlyingImplementation(): Extractor = chosen.underlyingImplementation
    }

    private companion object {
        // The connection may begin in the middle of a big picture, and only the next one shows how it begins
        const val LOOK_AT = 1_500_000
    }
}

/**
 * Reads the parts of a list. The library waits for a picture of the kind IDR and throws away all that comes before it,
 * but many TV channels never send one: they go on forever with ordinary full pictures. The sound and the video arrive
 * and nothing is shown. Also parts that do not mark where a picture begins (AUD) bring nothing at all.
 */
@OptIn(UnstableApi::class)
class BroadcastParts(private val subtitles: SubtitleParser.Factory) : HlsExtractorFactory {
    /** Read the next stream strictly as the library does, in case the easier way is what does not fit it. */
    @Volatile var strict: Boolean = false

    private fun reader(flags: Int) = DefaultHlsExtractorFactory(flags, true)
        .setSubtitleParserFactory(subtitles)
        .experimentalParseSubtitlesDuringExtraction(true)

    private val formats = reader(0)

    override fun createExtractor(
        uri: Uri, format: Format, muxedCaptionFormats: List<Format>?, timestampAdjuster: TimestampAdjuster,
        responseHeaders: Map<String, List<String>>, sniffingExtractorInput: ExtractorInput, playerId: PlayerId
    ): HlsMediaChunkExtractor {
        val flags = when {
            strict -> 0
            // Only when the marks are missing: with them, looking for the beginning in another way cuts the pictures wrongly
            PictureMarks.lookIn(sniffingExtractorInput, LOOK_AT) == false -> DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
            else -> DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES
        }
        return reader(flags).createExtractor(uri, format, muxedCaptionFormats, timestampAdjuster, responseHeaders, sniffingExtractorInput, playerId)
    }

    override fun getOutputTextFormat(sourceFormat: Format): Format = formats.getOutputTextFormat(sourceFormat)

    private companion object {
        const val LOOK_AT = 188 * 200
    }
}

/** Whether a broadcast marks (AUD) where each picture begins. */
@OptIn(UnstableApi::class)
internal object PictureMarks {
    private const val PACKET = 188
    private const val STEP = PACKET * 50
    private const val PATIENCE_NS = 1_000_000_000L // a radio station sends very little, and has no pictures at all

    /** Looks at the beginning without taking it from whoever reads it next. Null when it cannot be known. */
    fun lookIn(input: ExtractorInput, most: Int): Boolean? {
        var data = ByteArray(minOf(STEP, most))
        var filled = 0
        val from = System.nanoTime()
        input.resetPeekPosition()
        try {
            while (true) {
                while (filled < data.size) {
                    val n = input.peek(data, filled, data.size - filled)
                    if (n == C.RESULT_END_OF_INPUT) return find(data, filled)
                    filled += n
                }
                find(data, filled)?.let { return it }
                if (data.size >= most || System.nanoTime() - from > PATIENCE_NS) return null
                data = data.copyOf(minOf(data.size + maxOf(STEP, data.size / 2), most))
            }
        } finally {
            input.resetPeekPosition()
        }
    }

    fun find(data: ByteArray, length: Int): Boolean? {
        fun u(i: Int) = data[i].toInt() and 0xFF
        // A broadcast can be joined in the middle of a packet
        var at = 0
        while (at < PACKET && (0 until 5).any { val i = at + it * PACKET; i < length && u(i) != 0x47 }) at++
        while (at + PACKET <= length) {
            if (u(at) != 0x47) return null
            val begins = u(at + 1) and 0x40 != 0 && u(at + 3) and 0x10 != 0
            val from = at + 4 + if (u(at + 3) and 0x20 != 0) 1 + u(at + 4) else 0
            val end = at + PACKET
            if (begins && from + 9 <= end && u(from) == 0 && u(from + 1) == 0 && u(from + 2) == 1 && u(from + 3) in 0xE0..0xEF) {
                var i = from + 9 + u(from + 8)
                while (i + 3 < end) {
                    if (u(i) == 0 && u(i + 1) == 0 && u(i + 2) == 1) return u(i + 3) and 0x1F == 9
                    i++
                }
            }
            at += PACKET
        }
        return null
    }
}
