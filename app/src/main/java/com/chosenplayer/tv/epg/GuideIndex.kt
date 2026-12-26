package com.chosenplayer.tv.epg

import com.chosenplayer.tv.model.ChannelItem
import java.util.Locale

/** The forms of a name by which guides are found. Making them takes long, so they are made once for every name. */
internal class NameKeys(val candidates: List<String>, val aliases: List<String>) {
    companion object {
        fun of(names: List<String>, country: String): NameKeys {
            val candidates = LinkedHashSet<String>()
            for (name in names) candidates.addAll(ChannelNormalizer.getNormalizedCandidates(ChannelNormalizer.normalize(name), country))
            val aliases = candidates.map { ChannelNormalizer.getCanonicalAlias(it, country) }.filter { it.isNotEmpty() }.distinct()
            return NameKeys(candidates.toList(), aliases)
        }
    }
}

/** Finds the guide of a channel by its id or its name. Built once from the loaded guides and never changed. */
internal class GuideIndex private constructor(
    private val byExactId: Map<String, XmltvChannelEntry>,
    private val byNormalized: Map<String, List<XmltvChannelEntry>>,
    private val byAlias: Map<String, List<XmltvChannelEntry>>,
    private val byToken: Map<String, List<IndexedEntry>>,
    val entries: Collection<XmltvChannelEntry>
) {
    class IndexedEntry(
        val entry: XmltvChannelEntry,
        val normalizedName: String,
        val country: String,
        val numbersKey: String,
        val keys: NameKeys
    ) {
        private class Verdict(val checkMs: Long, val real: Boolean)

        @Volatile
        private var verdict: Verdict? = null

        /** Whether the guide has real programs around this time. The same guide is asked about by many channels. */
        fun isReal(checkMs: Long): Boolean {
            verdict?.let { if (kotlin.math.abs(it.checkMs - checkMs) < 10 * 60_000L) return it.real }
            return (!ChannelNormalizer.isPlaceholderSchedule(entry.programs, checkMs)).also { verdict = Verdict(checkMs, it) }
        }
    }

    class Match(val entry: XmltvChannelEntry, val type: String)

    fun byId(id: String): XmltvChannelEntry? = byExactId[id.lowercase(Locale.ROOT)]

    /** [checkMs] is the current time on the clock of the guide. */
    fun find(channel: ChannelItem, keys: NameKeys, checkMs: Long): Match? =
        findExact(channel, keys, checkMs) ?: findSimilar(keys.candidates, channel.countryHint)?.let { Match(it, "Fuzzy") }

    fun findExact(channel: ChannelItem, keys: NameKeys, checkMs: Long): Match? {
        if (channel.tvgId.isNotBlank()) {
            val low = channel.tvgId.trim().lowercase(Locale.ROOT)
            (byExactId[low] ?: byExactId[low.substringBefore('.')])?.let { return Match(it, "ExactId") }
        }
        val country = channel.countryHint
        for (alias in keys.aliases) pickBest(byAlias[alias], country, checkMs)?.let { return Match(it, "Alias") }
        for (cand in keys.candidates) pickBest(byNormalized[cand], country, checkMs)?.let { return Match(it, "ExactName") }
        return null
    }

    /** Similar names again, but only a few of them are compared: this goes over all the channels of a server. */
    fun findNear(keys: NameKeys, country: String): XmltvChannelEntry? {
        var bestScore = SIMILAR
        var best: XmltvChannelEntry? = null
        for (cand in keys.candidates) {
            if (cand.length < 4) continue
            val bucket = cand.split(' ').filter { it.length >= 3 }.mapNotNull { byToken[it] }.minByOrNull { it.size } ?: continue
            var numbers: String? = null
            for (i in 0 until minOf(bucket.size, 80)) {
                val item = bucket[i]
                if (!item.normalizedName.contains(cand) && !cand.contains(item.normalizedName)) continue
                if (item.numbersKey != (numbers ?: ChannelNormalizer.extractNumbersKey(cand).also { numbers = it })) continue
                val score = ChannelNormalizer.computeSimilarity(cand, item.normalizedName, country, item.country)
                if (score > bestScore) {
                    bestScore = score
                    best = item.entry
                }
            }
        }
        return best
    }

    private fun findSimilar(candidates: List<String>, country: String): XmltvChannelEntry? {
        if (byToken.isEmpty()) return null
        var bestScore = SIMILAR
        var best: IndexedEntry? = null
        for (cand in candidates) {
            if (cand.length < 3 || bestScore >= 0.99) continue
            val numbers = ChannelNormalizer.extractNumbersKey(cand)
            val seen = HashSet<IndexedEntry>()
            for (tok in cand.split(' ')) {
                val bucket = byToken[tok] ?: continue
                for (item in bucket) {
                    if (!seen.add(item)) continue
                    if (item.numbersKey != numbers) continue
                    val score = ChannelNormalizer.computeSimilarity(cand, item.normalizedName, country, item.country)
                    if (score > bestScore) {
                        bestScore = score
                        best = item
                        if (score >= 0.99) break
                    }
                }
                if (bestScore >= 0.99) break
            }
        }
        return best?.entry
    }

    private fun pickBest(list: List<XmltvChannelEntry>?, country: String, checkMs: Long): XmltvChannelEntry? {
        if (list.isNullOrEmpty()) return null
        fun real(e: XmltvChannelEntry) = e.indexed?.isReal(checkMs) ?: !ChannelNormalizer.isPlaceholderSchedule(e.programs, checkMs)
        fun live(e: XmltvChannelEntry) = e.programs.any { it.isLiveAt(checkMs) }
        val sameCountry = if (country.isEmpty()) emptyList() else list.filter { it.countryCode.equals(country, ignoreCase = true) }
        return sameCountry.firstOrNull { real(it) && live(it) }
            ?: sameCountry.firstOrNull { real(it) }
            ?: list.firstOrNull { real(it) && live(it) }
            ?: sameCountry.firstOrNull()
            ?: list.first()
    }

    companion object {
        private const val SIMILAR = 0.78

        val EMPTY = GuideIndex(emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptyList())

        /** The first guide wins when two of them use the same id. */
        fun build(allEntries: Collection<XmltvChannelEntry>): GuideIndex {
            val exact = HashMap<String, XmltvChannelEntry>(4096)
            val norms = HashMap<String, MutableList<XmltvChannelEntry>>(4096)
            val aliases = HashMap<String, MutableList<XmltvChannelEntry>>(512)
            val tokens = HashMap<String, MutableList<IndexedEntry>>(4096)
            val entries = allEntries.filter { it.programs.isNotEmpty() }.sortedBy { it.priority }

            for (entry in entries) {
                exact.putIfAbsent(entry.channelId.lowercase(Locale.ROOT), entry)
                val shortId = shortId(entry)
                if (shortId.isNotEmpty()) exact.putIfAbsent(shortId, entry)

                // The guides arrive one after the other, and everything is indexed again after each of them
                val item = entry.indexed ?: indexed(entry).also { entry.indexed = it }
                for (cand in item.keys.candidates) norms.getOrPut(cand) { ArrayList() }.add(entry)
                for (alias in item.keys.aliases) aliases.getOrPut(alias) { ArrayList() }.add(entry)
                if (item.normalizedName.length >= 3) {
                    for (tok in item.normalizedName.split(' ').distinct()) {
                        if (tok.isNotEmpty()) tokens.getOrPut(tok) { ArrayList() }.add(item)
                    }
                }
            }
            return GuideIndex(exact, norms, aliases, tokens, entries)
        }

        private fun indexed(entry: XmltvChannelEntry): IndexedEntry {
            val names = namesOf(entry)
            val country = countryOf(entry)
            val name = names.firstNotNullOfOrNull { n -> ChannelNormalizer.normalize(n).ifEmpty { null } }.orEmpty()
            return IndexedEntry(entry, name, country, ChannelNormalizer.extractNumbersKey(name), NameKeys.of(names, country))
        }

        fun shortId(entry: XmltvChannelEntry): String = entry.channelId.lowercase(Locale.ROOT).substringBefore('.')

        fun namesOf(entry: XmltvChannelEntry): List<String> {
            val shortId = shortId(entry)
            val names = if (entry.displayNames.isNotEmpty()) entry.displayNames.toList() else listOf(entry.channelId)
            return if (shortId.length >= 2) names + shortId.replace('_', ' ').replace('-', ' ') else names
        }

        fun countryOf(entry: XmltvChannelEntry): String =
            if (entry.countryCode.isNotEmpty() && !entry.countryCode.equals("ALL", ignoreCase = true)) {
                entry.countryCode.uppercase(Locale.ROOT)
            } else {
                ChannelNormalizer.detectCountry(namesOf(entry).first(), "", entry.channelId)
            }
    }
}
