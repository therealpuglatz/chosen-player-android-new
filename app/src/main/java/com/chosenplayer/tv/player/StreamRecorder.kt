package com.chosenplayer.tv.player

import android.content.Context
import android.os.Environment
import com.chosenplayer.tv.model.RecordingFileItem
import com.chosenplayer.tv.sources.SharedHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

data class ActiveRecordingState(
    val isRecording: Boolean = false,
    val channelKey: String = "",
    val channelName: String = "",
    val filePath: String = "",
    val bytesWritten: Long = 0L,
    val startedAtMs: Long = 0L,
    val error: String? = null
)

class StreamRecorder(
    private val context: Context,
    private val scope: CoroutineScope
) {
    companion object {
        private const val UA_VLC = "VLC/3.0.20 LibVLC/3.0.20"
        private const val UA_LAVF = "Lavf/60.16.100"
        private const val UA_CHROME = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    }

    private val recordHttpClient: OkHttpClient = SharedHttp.client.newBuilder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    @Volatile var customDirPath: String = ""
    @Volatile var onStatusMessage: ((String) -> Unit)? = null

    val recordingsDir: File
        get() {
            if (customDirPath.isNotBlank()) {
                val c = File(customDirPath)
                if (c.exists() || c.mkdirs()) return c
            }
            return defaultRecordingsDir
        }

    private val defaultRecordingsDir: File by lazy {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir
        File(base, "ChosenRecordings").apply { mkdirs() }
    }

    private val _active = MutableStateFlow(ActiveRecordingState())
    val active: StateFlow<ActiveRecordingState> = _active

    private val _files = MutableStateFlow<List<RecordingFileItem>>(emptyList())
    val files: StateFlow<List<RecordingFileItem>> = _files

    private var recordJob: Job? = null
    @Volatile private var activeCall: Call? = null
    @Volatile private var activePlayerRef: ChosenExoPlayer? = null
    @Volatile private var activeTapRef: ExoStreamTap? = null

    init {
        refreshFiles()
    }

    private class LazyOutputHolder(private val outFile: File) {
        private var stream: FileOutputStream? = null
        private var alignedFirstPacket: Boolean = false
        var bytesWritten: Long = 0L
            private set

        @Synchronized
        fun writeChunk(buf: ByteArray, offset: Int, len: Int, alignMpegTs: Boolean) {
            if (len <= 0) return
            var startOff = offset
            var writeLen = len
            if (alignMpegTs && !alignedFirstPacket) {
                alignedFirstPacket = true
                val syncIdx = findTsSyncOffset(buf, offset, len)
                if (syncIdx > offset) {
                    writeLen = (offset + len) - syncIdx
                    startOff = syncIdx
                }
            }
            if (writeLen <= 0) return
            val os = stream ?: FileOutputStream(outFile, true).also { stream = it }
            os.write(buf, startOff, writeLen)
            bytesWritten += writeLen
        }

        @Synchronized
        fun closeQuietly() {
            stream?.let {
                runCatching { it.flush() }
                runCatching { it.close() }
            }
            stream = null
        }

        private fun findTsSyncOffset(buf: ByteArray, offset: Int, len: Int): Int {
            val end = offset + len
            val limit = minOf(end, offset + 188 * 2)
            for (i in offset until limit) {
                if (buf[i] == 0x47.toByte()) {
                    if (i + 188 >= end || buf[i + 188] == 0x47.toByte()) {
                        return i
                    }
                }
            }
            return offset
        }
    }

    fun startRecording(
        channelKey: String,
        channelName: String,
        streamUrl: String,
        headers: Map<String, String>,
        customUserAgent: String = "",
        livePlayer: ChosenExoPlayer? = null,
        urlRefresher: (suspend () -> Pair<String, Map<String, String>>)? = null
    ) {
        stopRecording(emitSavedStatus = false)
        val safeName = channelName.replace(Regex("[^\\p{L}\\p{Nd}_\\- ]+"), "_").trim().take(36).ifBlank { "Channel" }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val outFile = File(recordingsDir, "${safeName}_$stamp.ts")

        _active.value = ActiveRecordingState(
            isRecording = true,
            channelKey = channelKey,
            channelName = channelName,
            filePath = outFile.absolutePath,
            bytesWritten = 0L,
            startedAtMs = System.currentTimeMillis(),
            error = null
        )

        recordJob = scope.launch(Dispatchers.IO) {
            val holder = LazyOutputHolder(outFile)
            var failureReason: String? = null
            try {
                // Phase 1: Single-Connection Live Tee (0 extra server connections & 0 playback interruption!)
                var usedTee = false
                if (livePlayer != null && livePlayer.canAttachLiveTap(channelKey)) {
                    usedTee = true
                    onStatusMessage?.invoke("● Recording (Live Tee): $channelName")
                    recordViaLiveTee(channelKey, livePlayer, holder)
                }

                // Phase 2: Standalone Smart HTTP/HLS Recording (for background/scheduled recordings,
                // OR seamless continuation if the user switched channels/paused during a Live Tee recording!)
                if (isActive) {
                    var targetUrl = streamUrl
                    var targetHeaders = headers
                    if (usedTee || targetUrl.isBlank()) {
                        if (urlRefresher != null) {
                            runCatching { urlRefresher.invoke() }.getOrNull()?.let { (freshUrl, freshHdrs) ->
                                if (freshUrl.isNotBlank()) {
                                    targetUrl = freshUrl
                                    targetHeaders = freshHdrs
                                }
                            }
                        }
                    }
                    if (targetUrl.isBlank()) {
                        throw IllegalStateException("Could not resolve stream URL for recording")
                    }
                    recordStandaloneLoop(
                        initialUrl = targetUrl,
                        initialHeaders = targetHeaders,
                        customUserAgent = customUserAgent,
                        holder = holder,
                        urlRefresher = urlRefresher
                    )
                }

                if (holder.bytesWritten <= 0L && failureReason == null) {
                    failureReason = "No stream data received (0 B)"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failureReason = e.message ?: "Recording failed"
            } finally {
                detachActiveTap()
                activeCall = null
                holder.closeQuietly()

                val finalBytes = holder.bytesWritten
                if (outFile.exists() && outFile.length() == 0L) {
                    runCatching { outFile.delete() }
                }

                val hadMeaningfulData = finalBytes > 64L * 1024L
                val finalErr = if (!hadMeaningfulData) failureReason else null
                _active.value = _active.value.copy(
                    isRecording = false,
                    bytesWritten = finalBytes,
                    error = finalErr
                )
                refreshFiles()

                val statusText = when {
                    finalErr != null -> "Recording failed ($channelName): $finalErr"
                    finalBytes > 0L -> "Recording saved: $channelName (${formatBytes(finalBytes)})"
                    else -> "Recording stopped ($channelName)"
                }
                onStatusMessage?.invoke(statusText)
            }
        }
    }

    private suspend fun recordViaLiveTee(
        channelKey: String,
        livePlayer: ChosenExoPlayer,
        holder: LazyOutputHolder
    ) {
        val teeEnded = CompletableDeferred<Boolean>()
        var lastEmitMs = System.currentTimeMillis()
        val tap = ExoStreamTap(
            channelKey = channelKey,
            onBytes = { buf, off, len ->
                holder.writeChunk(buf, off, len, alignMpegTs = true)
                val now = System.currentTimeMillis()
                if (now - lastEmitMs >= 1000L) {
                    lastEmitMs = now
                    _active.value = _active.value.copy(bytesWritten = holder.bytesWritten)
                }
            },
            onStreamSwitchedOrStopped = {
                teeEnded.complete(true)
            }
        )

        if (!livePlayer.attachLiveTap(tap)) return
        activePlayerRef = livePlayer
        activeTapRef = tap

        val startedMs = System.currentTimeMillis()
        try {
            while (!teeEnded.isCompleted) {
                val finished = withTimeoutOrNull(1000L) { teeEnded.await() }
                if (finished != null) break
                // If ExoPlayer delivered 0 bytes for 6 seconds (e.g. paused or stalled), fall back to standalone HTTP/HLS!
                if (holder.bytesWritten == 0L && System.currentTimeMillis() - startedMs >= 6_000L) {
                    break
                }
            }
        } finally {
            livePlayer.detachLiveTap(tap)
            if (activeTapRef === tap) {
                activeTapRef = null
                activePlayerRef = null
            }
            _active.value = _active.value.copy(bytesWritten = holder.bytesWritten)
        }
    }

    private suspend fun recordStandaloneLoop(
        initialUrl: String,
        initialHeaders: Map<String, String>,
        customUserAgent: String,
        holder: LazyOutputHolder,
        urlRefresher: (suspend () -> Pair<String, Map<String, String>>)?
    ) {
        var currentUrl = initialUrl
        var currentHeaders = initialHeaders
        var retries = 0
        var lastErr: Exception? = null

        while (currentCoroutineContext().isActive) {
            try {
                val (resp, winHeaders, finalUrl) = openWithSmartLadder(currentUrl, currentHeaders, customUserAgent)
                resp.use { r ->
                    currentHeaders = winHeaders
                    val ct = (r.header("Content-Type") ?: "").lowercase(Locale.ROOT)
                    val looksHls = finalUrl.contains(".m3u8", ignoreCase = true) ||
                        finalUrl.contains("extension=m3u8", ignoreCase = true) ||
                        ct.contains("mpegurl")

                    if (looksHls) {
                        val initialBody = r.body?.string().orEmpty()
                        recordHls(finalUrl, initialBody, winHeaders, holder)
                        return
                    }

                    val body = r.body ?: throw IOException("Empty stream body")
                    body.byteStream().use { inp ->
                        val buf = ByteArray(64 * 1024)
                        val firstRead = inp.read(buf)
                        if (firstRead <= 0) throw IOException("Stream closed immediately (0 bytes)")

                        // Detect HLS playlist even without .m3u8 extension or Content-Type
                        if (firstRead >= 7 && String(buf, 0, 7, Charsets.US_ASCII) == "#EXTM3U") {
                            val rest = inp.readBytes()
                            val playlistText = String(buf, 0, firstRead, Charsets.UTF_8) + String(rest, Charsets.UTF_8)
                            recordHls(finalUrl, playlistText, winHeaders, holder)
                            return
                        }

                        holder.writeChunk(buf, 0, firstRead, alignMpegTs = holder.bytesWritten == 0L)
                        retries = 0
                        lastErr = null
                        var lastEmit = System.currentTimeMillis()
                        _active.value = _active.value.copy(bytesWritten = holder.bytesWritten)

                        while (currentCoroutineContext().isActive) {
                            val n = inp.read(buf)
                            if (n <= 0) break
                            holder.writeChunk(buf, 0, n, alignMpegTs = false)
                            val now = System.currentTimeMillis()
                            if (now - lastEmit >= 1000L) {
                                lastEmit = now
                                _active.value = _active.value.copy(bytesWritten = holder.bytesWritten)
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!currentCoroutineContext().isActive) throw CancellationException("Recording stopped")
                lastErr = e
                retries++
                if (retries > 3) throw e
                delay(1500L)
                if (urlRefresher != null) {
                    runCatching { urlRefresher.invoke() }.getOrNull()?.let { (freshUrl, freshHdrs) ->
                        if (freshUrl.isNotBlank()) {
                            currentUrl = freshUrl
                            currentHeaders = freshHdrs
                        }
                    }
                }
            }
        }
        if (holder.bytesWritten == 0L && lastErr != null) throw lastErr
    }

    private suspend fun recordHls(
        playlistUrl: String,
        initialText: String?,
        headers: Map<String, String>,
        holder: LazyOutputHolder
    ) {
        var mediaPlaylistUrl = playlistUrl
        var pendingText = initialText
        val seen = HashSet<String>()
        val seenOrder = ArrayDeque<String>()
        var lastEmit = System.currentTimeMillis()
        var emptyPolls = 0

        while (currentCoroutineContext().isActive) {
            val text: String
            val baseUrl: String
            if (pendingText != null) {
                text = pendingText
                baseUrl = mediaPlaylistUrl
                pendingText = null
            } else {
                val (resp, finalUrl) = executeFollowingRedirects(mediaPlaylistUrl, headers)
                resp.use { r ->
                    baseUrl = finalUrl
                    text = r.body?.string().orEmpty()
                }
            }

            val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }

            // Handle master playlist by selecting highest-bandwidth variant
            if (lines.any { it.startsWith("#EXT-X-STREAM-INF:", ignoreCase = true) }) {
                var bestBw = -1L
                var bestVariant: String? = null
                for (i in 0 until lines.size - 1) {
                    if (!lines[i].startsWith("#EXT-X-STREAM-INF:", ignoreCase = true)) continue
                    val bw = Regex("BANDWIDTH=(\\d+)").find(lines[i])?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                    val nextLine = lines[i + 1]
                    if (!nextLine.startsWith("#") && bw >= bestBw) {
                        bestBw = bw
                        bestVariant = nextLine
                    }
                }
                if (!bestVariant.isNullOrBlank()) {
                    mediaPlaylistUrl = resolveHlsChildUrl(baseUrl, bestVariant)
                    continue
                }
            }

            var targetDurationSec = 4
            var isEndList = false
            val segments = ArrayList<String>()
            for (l in lines) {
                when {
                    l.startsWith("#EXT-X-TARGETDURATION:", ignoreCase = true) -> {
                        val d = l.substringAfter(':').trim().toIntOrNull()
                        if (d != null && d > 0) targetDurationSec = d
                    }
                    l.startsWith("#EXT-X-ENDLIST", ignoreCase = true) -> isEndList = true
                    !l.startsWith("#") -> segments.add(resolveHlsChildUrl(baseUrl, l))
                }
            }

            var downloaded = 0
            for (segUrl in segments) {
                if (!currentCoroutineContext().isActive) break
                if (!seen.add(segUrl)) continue
                seenOrder.addLast(segUrl)
                while (seenOrder.size > 500) seen.remove(seenOrder.removeFirst())

                try {
                    val (segResp, _) = executeFollowingRedirects(segUrl, headers)
                    segResp.use { sr ->
                        val body = sr.body ?: return@use
                        body.byteStream().use { inp ->
                            val buf = ByteArray(64 * 1024)
                            while (currentCoroutineContext().isActive) {
                                val n = inp.read(buf)
                                if (n <= 0) break
                                holder.writeChunk(buf, 0, n, alignMpegTs = false)
                            }
                        }
                    }
                    downloaded++
                    val now = System.currentTimeMillis()
                    if (now - lastEmit >= 1000L) {
                        lastEmit = now
                        _active.value = _active.value.copy(bytesWritten = holder.bytesWritten)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }

            if (isEndList) break
            if (downloaded == 0) {
                emptyPolls++
                if (emptyPolls > 15) break
            } else {
                emptyPolls = 0
            }
            val waitMs = (targetDurationSec * 500L).coerceIn(1500L, 6000L)
            delay(waitMs)
        }
    }

    private fun openWithSmartLadder(
        url: String,
        portalHeaders: Map<String, String>,
        customUserAgent: String
    ): Triple<Response, Map<String, String>, String> {
        val primaryUa = customUserAgent.trim().ifBlank { UA_VLC }
        val attempts = ArrayList<Pair<String, Map<String, String>>>()
        attempts.add(url to mapOf("User-Agent" to primaryUa))
        if (portalHeaders.isNotEmpty()) {
            attempts.add(url to portalHeaders)
        }
        val swapped = swapLiveExtension(url)
        if (swapped != null && !swapped.equals(url, ignoreCase = true)) {
            attempts.add(swapped to mapOf("User-Agent" to primaryUa))
            if (portalHeaders.isNotEmpty()) {
                attempts.add(swapped to portalHeaders)
            }
        }
        attempts.add(url to mapOf("User-Agent" to UA_LAVF))
        attempts.add(url to mapOf("User-Agent" to UA_CHROME))

        var firstError: Exception? = null
        for ((attUrl, attHdrs) in attempts) {
            try {
                val (resp, finalUrl) = executeFollowingRedirects(attUrl, attHdrs)
                return Triple(resp, attHdrs, finalUrl)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (firstError == null) firstError = e
            }
        }
        throw firstError ?: IOException("Unable to open stream for recording")
    }

    private fun executeFollowingRedirects(
        url: String,
        headers: Map<String, String>
    ): Pair<Response, String> {
        var current = url
        for (hop in 0 until 8) {
            val rb = Request.Builder().url(current)
            var hasUa = false
            headers.forEach { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank()) {
                    if (k.equals("User-Agent", ignoreCase = true)) hasUa = true
                    rb.header(k, v)
                }
            }
            if (!hasUa) rb.header("User-Agent", UA_VLC)

            val call = recordHttpClient.newCall(rb.build())
            activeCall = call
            val resp = call.execute()
            val code = resp.code
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = resp.header("Location")
                resp.close()
                if (loc.isNullOrBlank()) throw IOException("Empty HTTP redirect")
                current = runCatching { URI(current).resolve(loc).toString() }.getOrDefault(loc)
                continue
            }
            if (!resp.isSuccessful) {
                val msg = "HTTP $code"
                resp.close()
                throw IOException(msg)
            }
            return resp to current
        }
        throw IOException("Too many HTTP redirects")
    }

    private fun resolveHlsChildUrl(baseUrl: String, rawRef: String): String {
        return runCatching {
            val baseUri = URI(baseUrl)
            val resolved = baseUri.resolve(rawRef)
            var out = resolved.toString()
            if (resolved.rawQuery.isNullOrEmpty() && !baseUri.rawQuery.isNullOrEmpty() &&
                baseUri.rawQuery.contains("token=", ignoreCase = true)
            ) {
                out += "?${baseUri.rawQuery}"
            }
            out
        }.getOrDefault(rawRef)
    }

    private fun swapLiveExtension(url: String): String? {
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

    private fun detachActiveTap() {
        val p = activePlayerRef
        val t = activeTapRef
        activePlayerRef = null
        activeTapRef = null
        if (p != null && t != null) {
            runCatching { p.detachLiveTap(t) }
        }
    }

    fun stopRecording(emitSavedStatus: Boolean = true) {
        detachActiveTap()
        val call = activeCall
        activeCall = null
        runCatching { call?.cancel() }
        recordJob?.cancel()
        recordJob = null
        val cur = _active.value
        if (cur.isRecording) {
            _active.value = cur.copy(isRecording = false)
            if (emitSavedStatus && cur.bytesWritten > 0L) {
                onStatusMessage?.invoke("Recording saved: ${cur.channelName} (${formatBytes(cur.bytesWritten)})")
            }
        }
        refreshFiles()
    }

    fun refreshFiles() {
        val list = recordingsDir.listFiles()
            ?.filter { it.isFile && (it.name.endsWith(".ts", true) || it.name.endsWith(".mp4", true)) && it.length() > 0L }
            ?.sortedByDescending { it.lastModified() }
            ?.map { f ->
                val chName = f.nameWithoutExtension.substringBeforeLast("_").substringBeforeLast("_").replace('_', ' ')
                RecordingFileItem(
                    filePath = f.absolutePath,
                    fileName = f.name,
                    channelName = chName.ifBlank { f.nameWithoutExtension },
                    sizeBytes = f.length(),
                    lastModifiedMs = f.lastModified()
                )
            }
            ?: emptyList()
        _files.value = list
    }

    fun deleteRecording(filePath: String) {
        runCatching { File(filePath).delete() }
        refreshFiles()
    }

    private fun formatBytes(bytes: Long): String {
        return when {
            bytes < 1024L -> "$bytes B"
            bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
            bytes < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
            else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        }
    }
}
