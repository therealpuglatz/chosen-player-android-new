package com.chosenplayer.tv.epg

import com.chosenplayer.tv.model.EpgProgram
import java.util.Locale

/** What the user typed. A search goes over hundreds of thousands of programs, so nothing here makes new strings. */
class SearchQuery(text: String) {
    private class Word(val text: String) {
        val latin = text.all { it in 'a'..'z' || it in '0'..'9' }

        // Short words like "nba" or "f1" would be found inside of many others
        val whole = latin && text.length <= 3
    }

    private val words = text.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }.map { Word(it) }

    val isEmpty: Boolean get() = words.isEmpty()

    fun inChannel(name: String, category: String): Boolean =
        words.isNotEmpty() && words.all { find(name, it.text, 0) >= 0 || find(category, it.text, 0) >= 0 }

    fun inTitle(p: EpgProgram): Boolean =
        words.isNotEmpty() && words.all { inText(p.title, it) } && !ChannelNormalizer.isPlaceholderProgramTitle(p.title)

    /** Some of the words may be in the title and the others in the description. */
    fun inProgram(p: EpgProgram): Boolean =
        words.isNotEmpty() && words.all { inText(p.title, it) || inText(p.description, it) } &&
            !ChannelNormalizer.isPlaceholderProgramTitle(p.title)

    private fun inText(text: String, word: Word): Boolean {
        var at = find(text, word.text, 0)
        // In Hebrew, Arabic and Russian a word often comes with a letter before it
        if (!word.latin) return at >= 0
        while (at >= 0) {
            val end = at + word.text.length
            val starts = at == 0 || !text[at - 1].isLetterOrDigit()
            if (starts && (!word.whole || end >= text.length || !text[end].isLetterOrDigit())) return true
            at = find(text, word.text, at + 1)
        }
        return false
    }

    private fun find(text: String, word: String, from: Int): Int {
        val last = text.length - word.length
        val first = word[0]
        var i = from
        while (i <= last) {
            if (same(text[i], first)) {
                var k = 1
                while (k < word.length && same(text[i + k], word[k])) k++
                if (k == word.length) return i
            }
            i++
        }
        return -1
    }

    private fun same(c: Char, low: Char): Boolean =
        c == low || if (c < '\u0080') c in 'A'..'Z' && c + 32 == low else c.lowercaseChar() == low
}
