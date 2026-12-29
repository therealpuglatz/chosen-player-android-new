package com.chosenplayer.tv

import com.chosenplayer.tv.player.ChosenExoPlayer
import org.junit.Assert.*
import org.junit.Test

/** Channels whose address ends like an ordinary broadcast, while the provider sends the viewer on to a list of parts (HLS). */
class LivePlaylistTest : PlaybackBase() {
    private fun parts() = server.hits.filter { it.path.startsWith("/elsewhere/part") }.map { it.path }

    @Test fun playsAChannelThatIsReallyAList() {
        server.asPlaylist = { it.path == "/live/3" }
        vm.playChannel(ch(3)); note("opened after ${awaitPlaying("a list", 20_000)}ms, ${server.count("/live/3")} requests")
        run(20_000); assertNull(pState.errorMessage); assertTrue("${parts()}", parts().size >= 4)
        assertTrue("still plays", vm.player.exoPlayer.isPlaying); assertTrue(vm.player.exoPlayer.isCurrentMediaItemLive)
        // An ordinary channel after it, and back
        vm.playChannel(ch(2)); awaitPlaying("ordinary"); run(1_000); val before = parts().size; run(10_000); assertEquals(before, parts().size); assertTrue(vm.player.exoPlayer.isPlaying)
        vm.playChannel(ch(3)); awaitPlaying("the list again", 20_000)
    }
}

class LivePlaylistWithoutATypeTest : PlaybackBase() {
    @Test fun knowsTheListByItsContent() {
        server.playlistHead = "HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\n"; server.asPlaylist = { it.path == "/live/3" }
        vm.playChannel(ch(3)); awaitPlaying("a list", 20_000); run(10_000); assertNull(pState.errorMessage); assertTrue(vm.player.exoPlayer.isPlaying)
    }
}

class LiveNotVideoTest : PlaybackBase() {
    @Test fun saysWhatCame() {
        server.bodies = mapOf("/live/3" to "<html><body>Not available</body></html>")
        vm.playChannel(ch(3)); val ms = await("told", 20_000) { pState.errorMessage != null }
        note("told after ${ms}ms: ${pState.errorMessage}"); assertTrue("${pState.errorMessage}", pState.errorMessage!!.startsWith(ChosenExoPlayer.NOT_VIDEO))
        vm.playChannel(ch(2)); awaitPlaying("another channel")
    }
}
