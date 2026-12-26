package com.chosenplayer.tv

import com.chosenplayer.tv.epg.EpgEngine
import com.chosenplayer.tv.epg.SearchQuery
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.sources.StalkerProvider
import com.chosenplayer.tv.storage.AppStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

private const val HOUR = 3_600_000L

/** A portal with channels 1, 2, 3... Every channel shows a program every hour, and [special] names some of them by channel and hours ago. */
internal class PastPortal(private val channels: Int, private val table: Boolean, private val special: Map<Pair<Int, Int>, String>) {
    val asked = CopyOnWriteArrayList<String>()
    @Volatile var broken = false
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val base = "http://127.0.0.1:${server.localPort}"
    private val hour = System.currentTimeMillis() / HOUR * HOUR

    private fun programs(ch: Int, from: Long, to: Long): List<String> = (100 downTo -12).mapNotNull { ago ->
        val start = hour - ago * HOUR
        if (start + HOUR <= from || start >= to) null
        else """{"id":"$ch${ago + 20}","ch_id":"$ch","name":"${special[ch to ago] ?: "Show $ago"}","descr":"","start_timestamp":${start / 1000},"stop_timestamp":${start / 1000 + 3600}}"""
    }

    private fun answer(a: Map<String, String>): String? {
        val ch = a["ch_id"]?.toInt() ?: 0
        fun time(s: String) = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).parse(s)!!.time
        return when (a["action"]) {
            "get_data_table" -> if (!table) "[]" else {
                val first = (ch - 1) / 10 * 10 + 1
                (first..minOf(first + 9, channels)).joinToString(",", """{"total_items":$channels,"max_page_items":10,"data":[""", "]}") {
                    """{"ch_id":"$it","name":"Ch $it","epg":[${programs(it, time(a["from"]!!), time(a["to"]!!)).joinToString(",")}]}"""
                }
            }
            "get_simple_data_table" -> {
                val day = time(a["date"] + " 00:00:00")
                val all = programs(ch, day, day + 24 * HOUR)
                """{"total_items":${all.size},"max_page_items":10,"data":[${all.drop((a["p"]!!.toInt() - 1) * 10).take(10).joinToString(",")}]}"""
            }
            else -> "{}"
        }
    }

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                val s = server.accept()
                thread(isDaemon = true) {
                    runCatching {
                        val line = s.getInputStream().bufferedReader().let { r -> generateSequence { r.readLine() }.takeWhile { it.isNotEmpty() }.toList() }.first()
                        val args = line.split(' ')[1].substringAfter('?').split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }
                        asked.add("${args["action"]} ${args["ch_id"]}")
                        val b = """{"js":${answer(args)}}""".toByteArray()
                        s.getOutputStream().write(
                            if (broken) "HTTP/1.1 500 X\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()
                            else "HTTP/1.1 200 OK\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray() + b
                        )
                    }
                    runCatching { s.close() }
                }
            }
        }
    }
    fun close() = server.close()
    fun provider() = StalkerProvider("s", "$base/stalker_portal/c/", "00:1A:79:00:00:01")
}

private fun archiveChannel(i: Int, name: String = "Ch $i") =
    ChannelItem("s", "$i", name, categoryId = "c", cmd = "x", hasArchive = true, archiveHours = 72)

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SearchTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val web = TextServer()
    private var portal: PastPortal? = null
    @Before fun local() = listOf("http", "https").forEach { System.clearProperty("$it.proxyHost") }
    @After fun end() { web.close(); portal?.close() }

    private fun program(title: String, about: String = "", startsIn: Long = 0) =
        EpgProgram(System.currentTimeMillis() + startsIn * HOUR - 60_000, System.currentTimeMillis() + (startsIn + 1) * HOUR - 60_000, title, about)

    @Test fun wordsAreFoundWhereTheyShouldBe() {
        fun title(q: String, t: String) = SearchQuery(q).inTitle(program(t))
        assertTrue(title("boston", "NBA: BOSTON Celtics")); assertTrue(title("bost", "NBA: Boston")); assertTrue(title("celtics  Boston", "Boston Celtics"))
        assertTrue(title("בוסטון", "כדורסל: בבוסטון")); assertTrue(title("москва", "Новости МОСКВА"))
        assertFalse(title("nba", "Canbanba")); assertTrue(title("nba", "The NBA show")); assertFalse(title("", "x")); assertFalse(title("boston", "Bosto"))
        val split = program("Celtics - Lakers", "Live from Boston")
        assertFalse(SearchQuery("boston lakers").inTitle(split)); assertTrue(SearchQuery("boston lakers").inProgram(split))
        assertTrue(SearchQuery("bos usa").inChannel("NBC Boston", "USA")); assertFalse(SearchQuery("bos uk").inChannel("NBC Boston", "USA"))
    }

    private fun stamp(ms: Long) = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms)) + " +0000"
    private fun line(id: String, hours: Int, title: String): String {
        val at = System.currentTimeMillis() - 60_000 + hours * HOUR
        return "<programme channel=\"$id\" start=\"${stamp(at)}\" stop=\"${stamp(at + HOUR)}\"><title>$title</title></programme>"
    }

    @Test fun guideOfTheServerIsSearchedAlsoDaysBack() = runBlocking {
        web.pages["/g.xml"] = "<tv>" + listOf("a", "b").joinToString("") { id ->
            (-100..5).joinToString("") { h -> line(id, h, if (h == -70) "Boston old" else if (h == 3 && id == "b") "Boston soon" else "Show") }
        } + "</tv>"
        val engine = EpgEngine(AppStorage(app), emptyList())
        fun ch(id: String, archive: Boolean) = ChannelItem("s", id, "Name $id", categoryId = "c", tvgId = id, hasArchive = archive, archiveHours = if (archive) 96 else 0)
        val channels = listOf(ch("a", true), ch("b", false))
        engine.setServerGuide("s", listOf("${web.base}/g.xml"), channels)
        val past = engine.search("s", 0, channels, SearchQuery("boston"), past = true, include = { it.hasArchive })
        assertEquals(listOf("s|a" to "Boston old"), past.map { it.key to it.value.title })
        // What is over is offered only where it can be watched, and what comes is offered everywhere
        assertEquals(mapOf("s|a" to "Boston old", "s|b" to "Boston soon"), engine.search("s", 0, channels, SearchQuery("boston")).mapValues { it.value.title })
        assertEquals(setOf("s|a"), engine.channelsWithPast("s", channels))
    }

    @Test fun bigGuideIsSearchedQuickly() = runBlocking {
        val now = System.currentTimeMillis()
        val engine = EpgEngine(AppStorage(app), emptyList())
        val about = "A long description of what happens in this program, as the guides have it. ".repeat(2)
        val channels = (0 until 3000).map { ChannelItem("s", "$it", "US: Channel Name$it HD", categoryId = "c") }
        engine.setBulkProviderPrograms("s", channels.associate { ch ->
            ch.id to (0 until 60).map { EpgProgram(now + (it - 1) * HOUR, now + it * HOUR, if (ch.id == "2999" && it == 40) "Boston" else "Program number $it", about) }
        })
        fun took(what: String, text: String): Long {
            val from = System.nanoTime()
            val found = runBlocking { engine.search("s", 0, channels, SearchQuery(text)) }
            assertEquals(1, found.size)
            return ((System.nanoTime() - from) / 1_000_000).also { println("RESULT 180,000 programs, $what: $it ms") }
        }
        took("first", "boston"); assertTrue(took("again", "bosto") < 5_000)

        // The next letter stops the search of the letters before it
        val job = launch(Dispatchers.Default) { while (true) engine.search("s", 0, channels, SearchQuery("nothing")) }
        delay(50)
        val from = System.nanoTime(); job.cancelAndJoin()
        val ms = (System.nanoTime() - from) / 1_000_000
        println("RESULT stops after $ms ms"); assertTrue("$ms", ms < 1_000)
    }

    @Test fun oneAnswerForTenChannels() = runBlocking {
        val p = PastPortal(30, table = true, mapOf((7 to 30) to "Boston")).also { portal = it }
        val since = System.currentTimeMillis() - 72 * HOUR
        val got = p.provider().fetchPast(archiveChannel(3), since)
        assertEquals((1..10).map { "$it" }.toSet(), got.keys)
        assertEquals(listOf("get_data_table 3"), p.asked.toList())
        assertEquals(1, got["7"]!!.count { it.title == "Boston" }); assertTrue(got["7"]!!.first().startUtcMs <= since)
    }

    @Test fun portalWithoutTheTableIsAskedByDays() = runBlocking {
        val p = PastPortal(30, table = false, mapOf((3 to 50) to "Boston")).also { portal = it }
        val prov = p.provider()
        val got = prov.fetchPast(archiveChannel(3), System.currentTimeMillis() - 72 * HOUR)
        assertEquals(setOf("3"), got.keys); assertEquals(1, got["3"]!!.count { it.title == "Boston" })
        prov.fetchPast(archiveChannel(4), System.currentTimeMillis() - 72 * HOUR)
        assertEquals("the table is tried once", 1, p.asked.count { it.startsWith("get_data_table") })
        p.broken = true
        assertTrue("no answer is not an empty guide", runCatching { prov.fetchPast(archiveChannel(5), 0) }.isFailure)
    }

    @Test fun pastIsKeptOnTheTv() {
        val storage = AppStorage(app)
        val list = listOf(EpgProgram(1, 2, "בוסטון", "about", providerProgramId = "7", providerCmd = "cmd"))
        storage.savePast("s", mapOf("s|1" to PastPrograms(list, 5L), "s|2" to PastPrograms(emptyList(), 6L)))
        val back = storage.loadPast("s")
        assertEquals(list, back["s|1"]!!.programs.map { it.copy(sourceLabel = "") }); assertEquals(6L, back["s|2"]!!.readAtMs)
        storage.deletePast("s"); assertTrue(storage.loadPast("s").isEmpty())
    }
}

abstract class SearchScreenBase : PlaceBase() {
    private var portal: PastPortal? = null
    @After fun closePortal() { portal?.close() }

    internal fun openPortal(channels: Int, special: Map<Pair<Int, Int>, String>): PastPortal {
        val p = PastPortal(channels, table = true, special).also { portal = it }
        run(300)
        vm.providers["s"] = p.provider()
        vm.updateServerState("s") { st -> st.copy(liveChannels = (1..channels).map { archiveChannel(it, if (it == 2) "Boston TV" else "Ch $it") }) }
        return p
    }
}

class SearchArchiveTest : SearchScreenBase() {
    private fun titles(hits: Map<String, EpgProgram>) = hits.mapValues { it.value.title }

    @Test fun archiveFindsWhatWasOnYesterday() {
        val p = openPortal(200, mapOf((57 to 26) to "NBA: Boston - Miami", (123 to 49) to "Boston Legal", (124 to -2) to "Boston tomorrow"))
        vm._ui.value = vm.ui.value.copy(section = MainSection.ARCHIVE); run(200)
        for (n in 2..6) { vm.setArchiveSearch("boston".take(n)); run(60) }
        val ms = await("found") { vm.ui.value.archiveSearchEpgHits.size == 2 }
        await("finished") { !vm.pastJob!!.isActive }; run(300)
        assertEquals(mapOf("s|57" to "NBA: Boston - Miami", "s|123" to "Boston Legal"), titles(vm.ui.value.archiveSearchEpgHits))
        assertEquals(listOf("123", "57", "2"), vm.getArchiveChannels().map { it.id })
        assertFalse(vm.ui.value.archiveSearchingEpg); assertEquals("", vm.ui.value.archiveScanStatus)
        note("found after $ms ms, ${p.asked.size} questions for 200 channels"); assertTrue("${p.asked.size}", p.asked.size <= 40)
        look("archive-search")

        // The next search does not ask the server again, and neither does the app after it was closed
        val n = p.asked.size
        vm.setArchiveSearch("legal"); await("second") { vm.getArchiveChannels().map { it.id } == listOf("123") }; run(600)
        assertEquals(n, p.asked.size)
        assertEquals(200, vm.storage.loadPast("s").size)

        // The general search leads to the archive for what is over, and to the channel for the rest
        vm.setSection(MainSection.SEARCH); vm.setLiveSearch("boston")
        await("general") { !vm.ui.value.liveSearchingEpg && vm.ui.value.liveSearchEpgHits.size == 2 }; look("general-search")
        assertEquals(setOf("2", "57", "123"), vm.getDisplayedLiveChannels().map { it.id }.toSet())
        vm.openCatchupForChannel(archiveChannel(57)); run(500); look("archive-of-channel", 1)
        assertTrue(vm.ui.value.catchupPrograms.any { it.title == "NBA: Boston - Miami" })
    }
}

class SearchSilentServerTest : SearchScreenBase() {
    @Test fun silentServerDoesNotKeepTheSearchBusy() {
        val p = openPortal(200, emptyMap()); p.broken = true
        vm._ui.value = vm.ui.value.copy(section = MainSection.ARCHIVE)
        vm.setArchiveSearch("boston"); await("gave up") { vm.pastJob?.isActive == false && !vm.ui.value.archiveSearchingEpg }; run(300)
        assertEquals("", vm.ui.value.archiveScanStatus); assertEquals(listOf("2"), vm.getArchiveChannels().map { it.id })
        assertTrue("nothing is remembered as an empty guide", vm.pastPrograms.isEmpty())
        val n = p.asked.size; vm.setArchiveSearch("boston t"); run(1_500); assertEquals("left alone for a while", n, p.asked.size)
        note("$n questions to a broken server")
    }
}
