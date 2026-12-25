package com.chosenplayer.tv
import android.view.View
import android.view.ViewGroup
import org.junit.Assert.*
import org.junit.Test
import com.chosenplayer.tv.model.*

abstract class PreviewBase : PlaybackBase() {
    private fun views(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } } ?: emptyList())
    /** The small picture has to lie inside the screen, on its frame, in both reading directions. */
    protected fun check(lang: String) {
        vm.setLanguage(lang); run(300)
        vm.setFullscreen(false); vm.setSection(MainSection.LIVE_TV)
        repeat(3) { run(400); shoot("p-$lang") }
        val v = views(activity.get().window.decorView).first { it.javaClass.simpleName == "PlayerView" }
        val at = IntArray(2); v.getLocationInWindow(at)
        note("$lang x=${at[0]} y=${at[1]} w=${v.width} h=${v.height}")
        assertTrue("$lang x=${at[0]} w=${v.width}", at[0] >= 0 && at[0] + v.width <= 1920 && v.width > 300)
    }
}
class PreviewHeTest : PreviewBase() { @Test fun he() = check("he") }
class PreviewEnTest : PreviewBase() { @Test fun en() = check("en") }
