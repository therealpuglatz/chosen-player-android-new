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
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.text.SubtitleExtractor
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory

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
            hasNoPictureMarks(sniffingExtractorInput) -> DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
            else -> DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES
        }
        return reader(flags).createExtractor(uri, format, muxedCaptionFormats, timestampAdjuster, responseHeaders, sniffingExtractorInput, playerId)
    }

    override fun getOutputTextFormat(sourceFormat: Format): Format = formats.getOutputTextFormat(sourceFormat)

    private fun hasNoPictureMarks(input: ExtractorInput): Boolean {
        val start = ByteArray(LOOK_AT)
        var filled = 0
        input.resetPeekPosition()
        try {
            while (filled < start.size) {
                val n = input.peek(start, filled, start.size - filled)
                if (n == C.RESULT_END_OF_INPUT) break
                filled += n
            }
        } finally {
            input.resetPeekPosition()
        }
        return beginsWithoutMark(start, filled)
    }

    internal companion object {
        private const val PACKET = 188
        private const val LOOK_AT = PACKET * 200

        /** The first picture of a transport stream begins with something other than the mark that has to come first. */
        fun beginsWithoutMark(data: ByteArray, length: Int): Boolean {
            fun u(i: Int) = data[i].toInt() and 0xFF
            var at = 0
            while (at + PACKET <= length) {
                if (u(at) != 0x47) return false
                val begins = u(at + 1) and 0x40 != 0 && u(at + 3) and 0x10 != 0
                val from = at + 4 + if (u(at + 3) and 0x20 != 0) 1 + u(at + 4) else 0
                val end = at + PACKET
                if (begins && from + 9 <= end && u(from) == 0 && u(from + 1) == 0 && u(from + 2) == 1 && u(from + 3) in 0xE0..0xEF) {
                    var i = from + 9 + u(from + 8)
                    while (i + 3 < end) {
                        if (u(i) == 0 && u(i + 1) == 0 && u(i + 2) == 1) return u(i + 3) and 0x1F != 9
                        i++
                    }
                    return false
                }
                at += PACKET
            }
            return false
        }
    }
}
