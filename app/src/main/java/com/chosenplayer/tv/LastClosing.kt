package com.chosenplayer.tv

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import com.chosenplayer.tv.model.ArchivePlace
import com.chosenplayer.tv.player.FaultLog
import com.chosenplayer.tv.storage.AppStorage
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** How much the app does by itself when it opens. */
enum class StartMode { USUAL, NOTHING_PLAYS, WITHOUT_SERVER }

/**
 * Whether the app closed by itself last time, and why. What brought it down may happen again at every start,
 * so this is asked before anything connects or plays.
 */
object LastClosing {
    private const val FIRST_LOOK_BACK_MS = 3L * 86_400_000L
    private const val MAX_WITH_TRACE = 3
    private const val MAX_TRACE_LINES = 45
    private const val MAX_TRACE_BYTES = 600_000

    /** A key of Loc. Null when the app closed as usual, or when the viewer already went on. */
    @Volatile var reason: String? = null
        private set
    private var startMode = StartMode.USUAL

    internal class Closing(val timeMs: Long, val reason: String, val lines: List<String>)

    // Three lines: until when the closings are known, whether the screen was already seen, and the reason
    private fun toldFile(context: Context) = File(context.filesDir, "closings-told.txt")

    fun look(context: Context) {
        reason = null
        startMode = StartMode.USUAL
        runCatching {
            val saved = runCatching { toldFile(context).readLines() }.getOrDefault(emptyList())
            val told = saved.firstOrNull()?.toLongOrNull() ?: 0L
            val state = saved.getOrNull(1).orEmpty()

            val all = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) fromSystem(context, maxOf(told, if (told == 0L) System.currentTimeMillis() - FIRST_LOOK_BACK_MS else 0L)) else emptyList()
            all.forEach { closing -> closing.lines.forEach { FaultLog.add("closed by the system: $it") } }

            // The clock of a TV may be wrong right after it turns on, so only the times of the closings are compared
            val newest = maxOf(told, all.maxOfOrNull { it.timeMs } ?: 0L)
            val why = if (FaultLog.closedByFault) FAULT else all.lastOrNull()?.reason
                // A recording or the turning on of the TV may start the app without a screen
                ?: saved.getOrNull(2)?.takeIf { state == WAITING && it.isNotEmpty() }
            // The screen itself did not work last time: without it the app may still open
            reason = why.takeIf { state != SHOWING }
            if (why != null) FaultLog.saveNow()
            write(context, newest)
        }
    }

    val isFault: Boolean get() = reason == FAULT

    private fun write(context: Context, told: Long, state: String = if (reason == null) "" else WAITING) {
        runCatching { toldFile(context).writeText("$told\n$state\n${reason.orEmpty()}") }
    }

    fun onScreen(context: Context, isSeen: Boolean) {
        val told = runCatching { toldFile(context).readLines().first().toLong() }.getOrDefault(0L)
        write(context, told, if (isSeen) SHOWING else WAITING)
    }

    fun goOn(context: Context, mode: StartMode) {
        // It may be the program that brought the app down
        runCatching { AppStorage(context).saveArchivePlace(ArchivePlace()) }
        FaultLog.add("the viewer goes on: $mode")
        reason = null
        startMode = mode
        write(context, runCatching { toldFile(context).readLines().first().toLong() }.getOrDefault(0L))
    }

    /** Only for the start that comes right after. */
    internal fun takeStartMode(): StartMode = startMode.also { startMode = StartMode.USUAL }

    // ==================== WHAT ANDROID KNOWS ====================

    @RequiresApi(Build.VERSION_CODES.R)
    private fun fromSystem(context: Context, afterMs: Long): List<Closing> {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        // The newest comes first
        val found = manager.getHistoricalProcessExitReasons(context.packageName, 0, 16)
            .filter { it.timestamp > afterMs && reasonOf(it.reason, it.importance) != null }
        return found.mapIndexed { i, info ->
            val time = SimpleDateFormat("dd/MM HH:mm:ss", Locale.US).format(Date(info.timestamp))
            val head = "${nameOf(info.reason)} at $time, importance ${info.importance}, status ${info.status}, " +
                "memory ${info.pss / 1024} MB (${info.rss / 1024} MB), ${info.description.orEmpty().take(300)}"
            val trace = if (i < MAX_WITH_TRACE) runCatching { traceOf(info) }.getOrDefault(emptyList()) else emptyList()
            Closing(info.timestamp, reasonOf(info.reason, info.importance)!!, listOf(head) + trace)
        }.sortedBy { it.timeMs }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun traceOf(info: ApplicationExitInfo): List<String> {
        val stream = info.traceInputStream ?: return emptyList()
        return stream.use {
            if (info.reason == ApplicationExitInfo.REASON_ANR) mainThreadOf(it.bufferedReader().lineSequence())
            else {
                val bytes = ByteArray(MAX_TRACE_BYTES)
                var size = 0
                while (size < bytes.size) {
                    val n = it.read(bytes, size, bytes.size - size)
                    if (n < 0) break
                    size += n
                }
                wordsOf(bytes, size)
            }
        }
    }

    /** Null for a closing that is usual: the viewer closed the app, or Android cleaned it up when nobody looked at it. */
    @RequiresApi(Build.VERSION_CODES.R)
    internal fun reasonOf(code: Int, importance: Int): String? {
        val wasSeen = importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        return when (code) {
            ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> FAULT
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "A fault in the video decoder or in another part of the system"
            ApplicationExitInfo.REASON_ANR -> "The app was busy for too long and the TV closed it"
            ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_SIGNALED, ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE ->
                if (wasSeen) "The TV closed the app, probably because its memory was full" else null
            else -> null
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun nameOf(code: Int): String = when (code) {
        ApplicationExitInfo.REASON_CRASH -> "crash"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "could not begin"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
        ApplicationExitInfo.REASON_ANR -> "did not answer"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
        ApplicationExitInfo.REASON_SIGNALED -> "signal"
        else -> "reason $code"
    }

    /** What the screen was doing when the app stopped answering. */
    internal fun mainThreadOf(trace: Sequence<String>): List<String> =
        trace.dropWhile { !it.startsWith("\"main\"") }.takeWhile { it.isNotBlank() }.take(MAX_TRACE_LINES).toList()

    /** The trace of a native crash is not a text. The names of the libraries and of the functions can still be read in it. */
    internal fun wordsOf(bytes: ByteArray, size: Int = bytes.size): List<String> {
        val words = LinkedHashSet<String>()
        val word = StringBuilder()
        for (i in 0..size) {
            val c = if (i < size) bytes[i].toInt() else 0
            if (c in 32..126) {
                if (word.length < 400) word.append(c.toChar())
                continue
            }
            if (word.length >= 6 && TELLING.any { it in word }) words.add(word.toString().trim())
            word.setLength(0)
            if (words.size >= MAX_TRACE_LINES) break
        }
        return words.toList()
    }

    private val TELLING = listOf(".so", "SIG", "abort", "Abort", "_Z", "::", "ailed")
    private const val SHOWING = "showing"
    private const val WAITING = "waiting"
    private const val FAULT = "A fault in the app"
}

/** How full the memory is, for the report. */
internal fun memoryText(context: Context? = null): String {
    val heap = Runtime.getRuntime()
    val app = "the app uses ${(heap.totalMemory() - heap.freeMemory()) / MB} of ${heap.maxMemory() / MB} MB"
    val device = context?.let {
        runCatching {
            val info = ActivityManager.MemoryInfo()
            (it.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(info)
            ", ${info.availMem / MB} of ${info.totalMem / MB} MB are free on the device${if (info.lowMemory) " (low)" else ""}"
        }.getOrDefault("")
    }.orEmpty()
    return app + device
}

private const val MB = 1_048_576L
