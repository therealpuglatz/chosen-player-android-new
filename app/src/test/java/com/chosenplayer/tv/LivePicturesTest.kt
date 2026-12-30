package com.chosenplayer.tv

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsExtractorFactory
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import com.chosenplayer.tv.player.BroadcastParts
import com.chosenplayer.tv.player.BroadcastStreams
import com.chosenplayer.tv.player.TransportProbe
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException

/**
 * Parts of 4 seconds with video (25 pictures a second, a full one every 2 seconds) and sound, as TV channels send them.
 * [idr]: the full pictures are of the kind that the library waits for. [marks]: every picture begins with an AUD.
 */
private class PictureParts(private val idr: Boolean, private val marks: Boolean) {
    private class Bits {
        private val bits = StringBuilder()
        fun u(value: Int, size: Int) = apply { bits.append(value.toString(2).padStart(size, '0')) }
        fun ue(value: Int) = apply { val b = (value + 1).toString(2); bits.append("0".repeat(b.length - 1)).append(b) }
        fun bytes(filler: Char): ByteArray { while (bits.length % 8 != 0) bits.append(filler); return bits.chunked(8).map { it.toString().toInt(2).toByte() }.toByteArray() }
    }

    private val startCode = byteArrayOf(0, 0, 1)
    // 320x240, High, only whole frames
    private val sps = startCode + 0x67.toByte() + Bits().u(100, 8).u(0, 8).u(30, 8).ue(0).ue(1).ue(0).ue(0).u(0, 2).ue(0).ue(0).ue(0).ue(1).u(0, 1).ue(19).ue(14).u(1, 1).u(1, 1).u(0, 2).u(1, 1).bytes('0')
    private val pps = startCode + 0x68.toByte() + Bits().ue(0).ue(0).u(0, 2).ue(0).ue(0).ue(0).u(0, 3).ue(0).ue(0).ue(0).u(0, 3).u(1, 1).bytes('0')

    private fun picture(i: Int): ByteArray {
        val isFull = i % 50 == 0
        val header = Bits().ue(0).ue(if (isFull) 7 else 5).ue(0).u(i % 16, 4)
        if (isFull && idr) header.ue(0)
        header.u(i % 8 * 2, 4)
        val slice = startCode + (if (isFull && idr) 0x65 else 0x41).toByte() + header.bytes('1') + ByteArray(600) { 0x55 }
        return (if (marks) startCode + 0x09.toByte() + 0xF0.toByte() else ByteArray(0)) + (if (isFull) sps + pps else ByteArray(0)) + slice
    }

    private fun sound() = ByteArray(FRAME).also { b ->
        b[0] = 0xFF.toByte(); b[1] = 0xF1.toByte(); b[2] = 0x50; b[3] = (0x80 or (FRAME shr 11)).toByte()
        b[4] = ((FRAME shr 3) and 0xFF).toByte(); b[5] = (((FRAME and 7) shl 5) or 0x1F).toByte(); b[6] = 0xFC.toByte()
    }

    private fun crc(b: ByteArray): ByteArray { var c = -1; for (x in b) { c = c xor (x.toInt() shl 24); repeat(8) { c = if (c < 0) (c shl 1) xor 0x04C11DB7 else c shl 1 } }; return ByteArray(4) { (c shr (24 - 8 * it)).toByte() } }
    private fun table(id: Int, body: ByteArray): ByteArray { val s = byteArrayOf(id.toByte(), 0xB0.toByte(), (body.size + 4).toByte()) + body; return byteArrayOf(0) + s + crc(s) }
    private fun address(pid: Int) = byteArrayOf((0xE0 or (pid shr 8)).toByte(), pid.toByte())

    private inner class Writer {
        val out = ByteArrayOutputStream()
        private val counters = HashMap<Int, Int>()
        fun info(pid: Int, data: ByteArray) = packet(pid, true, data, 0, data.size, isTable = true)
        fun pes(pid: Int, id: Int, pts: Long, data: ByteArray) {
            val all = byteArrayOf(0, 0, 1, id.toByte(), 0, 0, 0x80.toByte(), 0x80.toByte(), 5,
                (0x21 or ((pts shr 29).toInt() and 0x0E)).toByte(), (pts shr 22).toByte(), (((pts shr 14).toInt() and 0xFE) or 1).toByte(), (pts shr 7).toByte(), (((pts shl 1).toInt() and 0xFE) or 1).toByte()) + data
            var from = 0
            while (from < all.size) { val n = minOf(184, all.size - from); packet(pid, from == 0, all, from, n, isTable = false); from += n }
        }
        private fun packet(pid: Int, first: Boolean, data: ByteArray, from: Int, size: Int, isTable: Boolean) {
            val p = ByteArray(188) { -1 }; val count = counters[pid] ?: 0; counters[pid] = (count + 1) % 16
            val extra = if (isTable) 0 else 184 - size
            p[0] = 0x47; p[1] = ((if (first) 0x40 else 0) or (pid shr 8)).toByte(); p[2] = pid.toByte(); p[3] = ((if (extra > 0) 0x30 else 0x10) or count).toByte()
            if (extra > 0) { p[4] = (extra - 1).toByte(); if (extra > 1) p[5] = 0 }
            data.copyInto(p, 4 + extra, from, from + size); out.write(p)
        }
    }

    fun part(n: Long): ByteArray = Writer().apply {
        info(0, table(0, byteArrayOf(0, 1, 0xC1.toByte(), 0, 0, 0, 1) + address(TABLE)))
        info(TABLE, table(2, byteArrayOf(0, 1, 0xC1.toByte(), 0, 0) + address(VIDEO) + byteArrayOf(0xF0.toByte(), 0, 0x1B) + address(VIDEO) + byteArrayOf(0xF0.toByte(), 0, 0x0F) + address(SOUND) + byteArrayOf(0xF0.toByte(), 0)))
        val from = n * PART * 90; val sounds = (n * PART * 441 / 10_240) until ((n + 1) * PART * 441 / 10_240)
        val all = (0 until PICTURES).map { i -> Triple(from + i * 3_600L, true, i.toLong()) } + sounds.map { Triple(it * 1024 * 90_000 / 44_100, false, it) }
        for ((pts, isPicture, i) in all.sortedBy { it.first }) if (isPicture) pes(VIDEO, 0xE0, pts, picture(i.toInt())) else pes(SOUND, 0xC0, pts, sound())
    }.out.toByteArray()

    companion object {
        const val PART = 4_000L; const val PICTURES = 100
        private const val FRAME = 4096 + 7
        private const val TABLE = 0x100; private const val SOUND = 0x101; private const val VIDEO = 0x102
    }
}

/** What reaches the decoder. A stream may begin only from a sample that is marked as a key, and all before it is thrown away. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PicturesOfPartsTest {
    private fun keysOf(readers: HlsExtractorFactory, part: ByteArray): List<Boolean> {
        val keys = ArrayList<Boolean>()
        val video = object : TrackOutput by DiscardingTrackOutput() {
            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) { keys.add(flags and C.BUFFER_FLAG_KEY_FRAME != 0) }
        }
        val stream = ByteArrayInputStream(part)
        val input = DefaultExtractorInput(DataReader { b, offset, length -> stream.read(b, offset, length) }, 0, part.size.toLong())
        val reader = readers.createExtractor(Uri.parse("http://test/part1.ts"), Format.Builder().build(), null, TimestampAdjuster(0), emptyMap(), input, PlayerId.UNSET)
        reader.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = if (type == C.TRACK_TYPE_VIDEO) video else DiscardingTrackOutput()
            override fun endTracks() = Unit
            override fun seekMap(seekMap: SeekMap) = Unit
        })
        while (reader.read(input)) Unit
        return keys
    }
    private fun app() = BroadcastParts(DefaultSubtitleParserFactory())

    @Test fun aChannelWithoutIdrPictures() {
        val part = PictureParts(idr = false, marks = true).part(1)
        // This is the fault: the library alone finds no place to begin from
        assertEquals(0, keysOf(DefaultHlsExtractorFactory(), part).count { it })
        val keys = keysOf(app(), part)
        assertTrue("${keys.size}", keys.size >= 99); assertEquals(listOf(0, 50), keys.indices.filter { keys[it] })
        assertEquals("as the library", 0, keysOf(app().apply { strict = true }, part).count { it })
    }

    @Test fun aChannelWithoutMarksBetweenPictures() {
        val part = PictureParts(idr = false, marks = false).part(1)
        assertEquals(0, keysOf(DefaultHlsExtractorFactory(), part).count { it })
        val keys = keysOf(app(), part)
        assertTrue("${keys.size}", keys.size >= 99); assertEquals("$keys", 2, keys.count { it })
    }

    @Test fun anOrdinaryChannelIsReadAsBefore() {
        val part = PictureParts(idr = true, marks = true).part(1)
        assertEquals(keysOf(DefaultHlsExtractorFactory(), part), keysOf(app(), part))
        assertEquals(2, keysOf(app(), part).count { it })
    }

    /** A channel that comes in one piece and has no end. */
    private fun samplesOf(readers: ExtractorsFactory, bytes: ByteArray): Int {
        var samples = 0
        val video = object : TrackOutput by DiscardingTrackOutput() {
            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) { samples++ }
        }
        val stream = ByteArrayInputStream(bytes)
        val input = DefaultExtractorInput(DataReader { b, offset, length -> stream.read(b, offset, length) }, 0, C.LENGTH_UNSET.toLong())
        val reader = readers.createExtractors().first { r -> (try { r.sniff(input) } catch (_: EOFException) { false }).also { input.resetPeekPosition() } }
        reader.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = if (type == C.TRACK_TYPE_VIDEO) video else DiscardingTrackOutput()
            override fun endTracks() = Unit
            override fun seekMap(seekMap: SeekMap) = Unit
        })
        while (reader.read(input, PositionHolder()) != Extractor.RESULT_END_OF_INPUT) Unit
        return samples
    }

    @Test fun picturesOfAChannelInOnePieceAreNotCut() {
        fun channel(marks: Boolean) = PictureParts(idr = true, marks = marks).run { part(0) + part(1) + part(2) }
        val before = DefaultExtractorsFactory().setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS)
        // This is the fault: more samples than pictures
        val cut = samplesOf(before, channel(marks = true)); assertTrue("$cut", cut > 310)
        val whole = samplesOf(BroadcastStreams(), channel(marks = true)); assertTrue("$whole", whole in 298..300)
        // Without marks nothing changes. The library gives the settings that come before a full picture as samples of their own
        assertEquals("as it always was", samplesOf(before, channel(marks = false)), samplesOf(BroadcastStreams(), channel(marks = false)))
        // Joined in the middle of a packet. This channel lists what is in it once in 100 pictures, so the first 100 are never shown
        val late = channel(marks = true).let { it.copyOfRange(188 * 20 + 57, it.size) }
        val joined = samplesOf(BroadcastStreams(), late); assertTrue("$joined", joined in 198..200)
        val joinedCut = samplesOf(before, late); assertTrue("$joinedCut", joinedCut > 205)
        assertEquals("the second try reads as it always was", cut, samplesOf(BroadcastStreams().apply { withoutMarks = true }, channel(marks = true)))
    }

    @Test fun theReportTellsWhichPicturesCame() {
        fun told(parts: PictureParts) = TransportProbe().run { val b = parts.part(1); feed(b, 0, b.size); summary() }
        assertTrue(told(PictureParts(idr = false, marks = true)), told(PictureParts(idr = false, marks = true)).contains("100 pictures, 0 IDR, 2 other full, 0 marked as a start, 100 AUD"))
        assertTrue(told(PictureParts(idr = true, marks = false)), told(PictureParts(idr = true, marks = false)).contains("100 pictures, 2 IDR, 0 other full, 0 marked as a start, 0 AUD"))
    }
}

/** The whole way, as in the report of a viewer: sound and video arrive, and the channel only spins. */
class ChannelWithoutIdrTest : PlaybackBase() {
    @Test fun plays() {
        val parts = PictureParts(idr = false, marks = true)
        server.partBody = { parts.part(it) }; server.asPlaylist = { it.path == "/live/3" }
        vm.playChannel(ch(3)); note("opened after ${awaitPlaying("a channel without IDR", 40_000)}ms")
        run(12_000); assertNull(pState.errorMessage); assertTrue(vm.player.exoPlayer.isPlaying)
    }
}
