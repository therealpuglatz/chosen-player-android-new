package com.chosenplayer.tv.telegram

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile

/** The video that plays now. Only one: what was brought for the previous one is deleted. */
class TelegramStreams(private val client: TelegramClient) {
    private var current: Pair<TelegramLink, TelegramStream>? = null

    /** For the tests. */
    internal var freeBytes: () -> Long = { client.filesFolder.apply { mkdirs() }.usableSpace }

    suspend fun prepare(link: TelegramLink): TelegramStream {
        find(link)?.let { return it }
        val video = client.findVideo(link)
        val stream = TelegramStream(client, video.file, video.sizeBytes, TelegramStream.budgetFor(freeBytes()))
        val previous = synchronized(this) { current.also { current = link to stream } }
        previous?.let { drop(it.second) }
        client.viewed(link.chatId, link.messageId)
        return stream
    }

    @Synchronized
    fun find(link: TelegramLink): TelegramStream? = current?.takeIf { it.first == link }?.second

    /** Nothing from Telegram plays any more, or only [except]. */
    fun release(except: TelegramLink? = null) {
        val previous = synchronized(this) {
            if (current?.first == except) null else current.also { current = null }
        }
        previous?.let { drop(it.second) }
    }

    private fun drop(stream: TelegramStream) {
        stream.close()
        client.later {
            // The same file may be in two chats, or was chosen again right away
            if (synchronized(this) { current?.second?.file } != stream.file) client.deleteFile(stream.file)
        }
    }

    internal fun close() {
        val previous = synchronized(this) { current.also { current = null } }
        previous?.second?.close()
    }
}

/**
 * Reads a file of Telegram while the library is still bringing it. The library brings only [window] bytes ahead, and what was
 * watched is deleted when it takes more than [budget], so that a large movie also plays on a device with little space.
 */
class TelegramStream(private val client: TelegramClient, val file: Int, val size: Long, private val budget: Long) {
    private val window = (budget / 4).coerceIn(MIN_WINDOW, MAX_WINDOW)
    private var asked = LongRange.EMPTY
    private var askedAt = 0L
    private var disk: RandomAccessFile? = null
    private var diskPath = ""
    @Volatile private var closed = false

    /** At least one byte, or -1 at the end of the file. Waits for the network. */
    @Synchronized
    fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (position >= size) return -1
        var movedAt = now()
        var before = -1L
        while (true) {
            if (closed) throw IOException("closed")
            val state = client.file(file)
            val ready = state?.readyAt(position) ?: 0L
            if (state != null && ready > 0L) {
                if (!state.complete && ready < window / 2 && position + ready < size && state.onDisk + window <= budget && position + ready > asked.last - window / 2) {
                    ask(position)
                }
                val got = readDisk(state.path, position, buffer, offset, minOf(length.toLong(), ready, size - position).toInt())
                if (got > 0) return got
            }
            if (state != null && state.onDisk != before) {
                before = state.onDisk
                movedAt = now()
            }
            if (now() - movedAt > SILENCE_LIMIT_MS) throw IOException(TelegramError.NO_ANSWER)
            if (position !in asked) {
                if (state != null && !state.complete && state.onDisk > 0L && state.onDisk + window > budget) startOver()
                ask(position)
            } else if (now() - maxOf(movedAt, askedAt) > ASK_AGAIN_MS) {
                // The library may have given up by itself
                ask(position)
            }
            synchronized(client.fileChanged) {
                val fresh = client.file(file)
                if (!closed && (fresh?.readyAt(position) ?: 0L) == 0L) wait { client.fileChanged.wait(200L) }
            }
        }
    }

    private fun ask(position: Long) {
        val length = minOf(window, size - position)
        asked = position until position + length
        askedAt = now()
        wait { runBlocking { client.download(file, position, length) } }
    }

    /** Makes room. The player has some seconds in its memory meanwhile. */
    private fun startOver() {
        closeDisk()
        asked = LongRange.EMPTY
        wait { runBlocking { client.deleteFile(file) } }
    }

    private fun readDisk(path: String, position: Long, buffer: ByteArray, offset: Int, length: Int): Int = try {
        if (path != diskPath) closeDisk()
        val open = disk ?: RandomAccessFile(path, "r").also {
            disk = it
            diskPath = path
        }
        open.seek(position)
        open.read(buffer, offset, length)
    } catch (_: IOException) {
        // Moved or deleted under our hands: opened again at the next round
        closeDisk()
        0
    }

    private fun closeDisk() {
        runCatching { disk?.close() }
        disk = null
        diskPath = ""
    }

    /** The player interrupts the reading when the viewer jumps to another place. */
    private fun <T> wait(action: () -> T): T = try {
        action()
    } catch (_: InterruptedException) {
        throw InterruptedIOException()
    }

    fun close() {
        closed = true
        synchronized(client.fileChanged) { client.fileChanged.notifyAll() }
        client.later { synchronized(this@TelegramStream) { closeDisk() } }
    }

    private fun now() = System.nanoTime() / 1_000_000L

    companion object {
        private const val MB = 1024L * 1024L
        private const val MIN_WINDOW = 8 * MB
        private const val MAX_WINDOW = 64 * MB
        private const val SILENCE_LIMIT_MS = 25_000L
        private const val ASK_AGAIN_MS = 6_000L

        internal fun budgetFor(freeBytes: Long): Long {
            val budget = minOf(2048 * MB, freeBytes / 10 * 6)
            if (budget < 4 * MIN_WINDOW) throw TelegramError(0, TelegramError.NO_SPACE)
            return budget
        }
    }
}

/** The way of the player to [TelegramStream]. */
@OptIn(UnstableApi::class)
class TelegramDataSource(private val client: TelegramClient) : BaseDataSource(true) {
    private var uri: Uri? = null
    private var stream: TelegramStream? = null
    private var position = 0L
    private var left = 0L
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        uri = dataSpec.uri
        val link = TelegramLink.parse(dataSpec.uri.toString()) ?: throw refused(TelegramError(404, TelegramError.GONE))
        val source = try {
            client.streams.find(link) ?: runBlocking { client.streams.prepare(link) }
        } catch (_: InterruptedException) {
            throw InterruptedIOException()
        } catch (e: TelegramError) {
            throw refused(e)
        }
        if (dataSpec.position > source.size) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        stream = source
        position = dataSpec.position
        left = source.size - position
        if (dataSpec.length != C.LENGTH_UNSET.toLong()) left = minOf(left, dataSpec.length)
        opened = true
        transferStarted(dataSpec)
        return left
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (left <= 0L) return C.RESULT_END_OF_INPUT
        val got = try {
            stream!!.read(position, buffer, offset, minOf(left, length.toLong()).toInt())
        } catch (e: TelegramError) {
            throw refused(e)
        }
        if (got < 0) return C.RESULT_END_OF_INPUT
        position += got
        left -= got
        bytesTransferred(got)
        return got
    }

    /** Asking again would not help, so the player shows the reason. */
    private fun refused(e: TelegramError) = DataSourceException(e, PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        stream = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }
}
