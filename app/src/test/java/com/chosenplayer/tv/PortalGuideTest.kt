package com.chosenplayer.tv

import com.chosenplayer.tv.epg.GuideMemory
import com.chosenplayer.tv.sources.PortalGuide
import com.chosenplayer.tv.sources.StalkerProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.Writer
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/** The guide of a whole portal in one answer. With ten thousand channels it filled the memory of a TV and the app stopped answering. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PortalGuideTest {
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    @Volatile private var answer: (Writer) -> Unit = {}
    private val provider = StalkerProvider("s", "http://127.0.0.1:${server.localPort}/stalker_portal/c/", "00:1A:79:00:00:01")

    @Before fun start() {
        listOf("http", "https").forEach { System.clearProperty("$it.proxyHost") }
        thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                val s = server.accept()
                thread(isDaemon = true) {
                    runCatching {
                        val r = s.getInputStream().bufferedReader(); while (r.readLine().isNotEmpty()) Unit
                        val w = s.getOutputStream().bufferedWriter()
                        w.write("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n"); answer(w); w.flush()
                    }
                    runCatching { s.close() }
                }
            }
        }
    }
    @After fun end() { GuideMemory.usedForTests = null; server.close() }

    private fun row(channel: String?, n: Int, about: String = "about") =
        """{"id":"p$n",${if (channel == null) "" else """"ch_id":"$channel","""}"name":"Show $n","descr":"$about","category":null,"director":"x","mark":[1,2],"start_timestamp":${1_800_000_000 + n * 3600},"stop_timestamp":"${1_800_003_600 + n * 3600}"}"""
    private fun told(json: String): Map<String, List<String>> {
        answer = { it.write(json) }
        return runBlocking { provider.fetchBulkProviderEpg() }.mapValues { e -> e.value.map { it.title } }
    }

    @Test fun everyWayToWriteIt() {
        val two = mapOf("7" to listOf("Show 1", "Show 2"), "8" to listOf("Show 3"))
        assertEquals(two, told("""{"js":{"data":{"7":[${row("7", 2)},${row("7", 1)}],"8":[${row("8", 3)}]}}}"""))
        assertEquals("only the key tells the channel", two, told("""{"js":{"7":[${row(null, 1)},${row(null, 2)}],"8":{"0":${row(null, 3)}}}}"""))
        assertEquals("one list", two, told("""{"js":[${row("7", 1)},${row("8", 3)},${row("7", 2)}]}"""))
        assertEquals("the number after the programs", two, told("""{"js":{"data":[{"epg":[${row(null, 1)},${row(null, 2)}],"id":"7"},{"id":"8","epg":[${row(null, 3)}]}]}}"""))
        assertEquals("the line was cut", mapOf("7" to listOf("Show 1")), told("""{"js":{"data":{"7":[${row("7", 1)},{"id":"p2","na"""))
        assertEquals(emptyMap<String, Any>(), told("Authorization failed.")); assertEquals(emptyMap<String, Any>(), told("")); assertEquals(emptyMap<String, Any>(), told("""{"js":[]}"""))
        val program = runBlocking { told("""{"js":{"data":{"7":[${row("7", 1)}]}}}"""); provider.fetchBulkProviderEpg() }["7"]!!.single()
        assertEquals("p1", program.providerProgramId); assertEquals("about", program.description); assertEquals("", program.category); assertEquals(3_600_000L, program.endUtcMs - program.startUtcMs)
    }

    /** About 400 MB of text if it were read to its end. */
    private fun hugeGuide(w: Writer) {
        val about = "A long story. ".repeat(70)
        w.write("""{"js":{"data":{""")
        for (c in 0 until 10_576) { if (c > 0) w.write(","); w.write("\"$c\":["); for (n in 0 until 36) { if (n > 0) w.write(","); w.write(row("$c", n, about)) }; w.write("]") }
        w.write("}}}")
    }

    @Test fun aHugeGuideIsReadOnlyUntilThereIsEnough() {
        answer = ::hugeGuide
        val from = System.nanoTime(); val got = runBlocking { provider.fetchBulkProviderEpg() }
        println("RESULT ${got.values.sumOf { it.size }} programs of ${got.size} channels in ${(System.nanoTime() - from) / 1_000_000} ms")
        assertEquals(PortalGuide.MAX_PROGRAMS, got.values.sumOf { it.size }); assertEquals(36, got["5"]!!.size)
        assertTrue(got.values.all { list -> list.all { it.description.length <= 600 } })
        GuideMemory.usedForTests = 0.75f
        assertEquals("the memory is nearly full", 1_000, runBlocking { provider.fetchBulkProviderEpg() }.values.sumOf { it.size })
    }

    @Test fun otherAnswersHaveALimitToo() {
        answer = ::hugeGuide
        assertEquals(emptyList<Any>(), runBlocking { provider.getRadioChannels() })
    }
}
