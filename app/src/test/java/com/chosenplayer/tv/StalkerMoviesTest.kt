package com.chosenplayer.tv

import com.chosenplayer.tv.model.EpisodeItem
import com.chosenplayer.tv.model.VodItem
import com.chosenplayer.tv.sources.StalkerProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** A portal that answers the way real ones were seen to answer. Null means that it never answers. */
private class FakePortal(private val link: (cmd: String) -> String?, private val list: (args: Map<String, String>) -> String) {
    val asked = CopyOnWriteArrayList<String>()
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val base = "http://127.0.0.1:${server.localPort}"

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                val s = server.accept()
                thread(isDaemon = true) {
                    runCatching {
                        val lines = s.getInputStream().bufferedReader().let { r -> generateSequence { r.readLine() }.takeWhile { it.isNotEmpty() }.toList() }
                        val args = lines.first().split(' ')[1].substringAfter('?').split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }
                        val js = when (args["action"]) {
                            "handshake" -> """{"token":"T"}"""
                            "create_link" -> { asked.add(args["cmd"]!!); link(args["cmd"]!!)?.let { """{"cmd":"$it","error":""}""" } }
                            "get_ordered_list" -> list(args)
                            else -> "{}"
                        }
                        if (js == null) { Thread.sleep(60_000); return@runCatching }
                        val b = """{"js":$js}""".toByteArray()
                        s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray() + b)
                    }
                    runCatching { s.close() }
                }
            }
        }
    }
    fun close() = server.close()
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StalkerMoviesTest {
    private var portal: FakePortal? = null
    private val file = """"is_file":1,"file_type":"video","protocol":"custom""""
    @After fun end() { portal?.close() }

    private fun open(link: (String) -> String?, list: (Map<String, String>) -> String): StalkerProvider {
        val p = FakePortal(link, list); portal = p
        return StalkerProvider("s", "${p.base}/stalker_portal/c/", "00:1A:79:00:00:01")
    }
    private fun movie(id: String = "500") = VodItem(serverId = "s", id = id, name = "Movie", cmd = "/media/$id.mpg")

    /** Seen on Ministra 5.6: only the number of the file is answered, the other questions hang. */
    @Test fun ministraMovieAndEpisodeOpenAtOnce() {
        val prov = open(
            link = { if (it.startsWith("/media/file_")) "http://cdn.test/${it.filter(Char::isDigit)}/index.m3u8?token=abc" else null },
            list = { a ->
                when {
                    a["movie_id"] == "500" -> """{"data":[{"id":"77","video_id":"500",$file,"cmd":"http://10.0.0.1/a/index.m3u8"}]}"""
                    a["episode_id"] == "31" -> """{"data":[{"id":"88","video_id":"600",$file,"cmd":"http://10.0.0.1/b/index.m3u8"}]}"""
                    else -> """{"data":[{"id":"31","video_id":"600","series_number":"1","is_episode":1}]}"""
                }
            }
        )
        val from = System.nanoTime()
        assertEquals("http://cdn.test/77/index.m3u8?token=abc", runBlocking { prov.resolveVodUrl(movie()) }.first)
        val episode = EpisodeItem(serverId = "s", seriesId = "600", seasonNumber = 1, seasonId = "9", episodeNumber = 1, id = "31", title = "One", cmd = "/media/600.mpg")
        assertEquals("http://cdn.test/88/index.m3u8?token=abc", runBlocking { prov.resolveEpisodeUrl(episode) }.first)
        val ms = (System.nanoTime() - from) / 1_000_000
        assertTrue("$ms ms", ms < 6_000)
        assertEquals("nothing else was asked", listOf("/media/file_77.mpg", "/media/file_88.mpg"), portal!!.asked.toList())
    }

    /** The number of a movie must never be sent as the number of a file: it may belong to another film. */
    @Test fun neverOpensAFileOfAnotherMovie() {
        val prov = open(
            link = { if (it == "/media/file_500.mpg") "http://cdn.test/other/index.m3u8?token=abc" else "" },
            list = { """{"data":[{"id":"77","video_id":"500",$file}]}""" }
        )
        val result = runCatching { runBlocking { prov.resolveVodUrl(movie()) } }
        assertTrue("${result.getOrNull()}", result.isFailure)
        assertFalse("/media/file_500.mpg" in portal!!.asked)
    }

    /** Portals that want the address from the list keep working, and the wrong question is asked only once. */
    @Test fun portalsThatWantTheAddress() {
        val prov = open(
            link = { if (it.startsWith("ffmpeg http")) "$it?token=abc" else "" },
            list = { a -> """{"data":[{"id":"7","video_id":"${a["movie_id"]}",$file,"cmd":"ffmpeg http://cdn.test/${a["movie_id"]}.mkv"}]}""" }
        )
        assertEquals("http://cdn.test/500.mkv?token=abc", runBlocking { prov.resolveVodUrl(movie()) }.first)
        portal!!.asked.clear()
        assertEquals("http://cdn.test/501.mkv?token=abc", runBlocking { prov.resolveVodUrl(movie("501")) }.first)
        assertEquals(listOf("ffmpeg http://cdn.test/501.mkv"), portal!!.asked.toList())
    }

    /** Old portals know only the number of the movie. */
    @Test fun oldPortals() {
        val prov = open(link = { if (it == "/media/500.mpg") "ffmpeg http://cdn.test/500.mpg?token=abc" else "" }, list = { """{"data":[]}""" })
        assertEquals("http://cdn.test/500.mpg?token=abc", runBlocking { prov.resolveVodUrl(movie()) }.first)
    }
}
