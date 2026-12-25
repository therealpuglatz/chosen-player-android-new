package com.chosenplayer.tv.epg

import com.chosenplayer.tv.model.ChannelItem
import java.util.Locale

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
        val numbersKey: String
    )

    class Match(val entry: XmltvChannelEntry, val type: String)

    fun byId(id: String): XmltvChannelEntry? = byExactId[id.lowercase(Locale.ROOT)]

    /** [checkMs] is the current time on the clock of the guide. */
    fun find(channel: ChannelItem, checkMs: Long): Match? {
        if (channel.tvgId.isNotBlank()) {
            val low = channel.tvgId.trim().lowercase(Locale.ROOT)
            (byExactId[low] ?: byExactId[low.substringBefore('.')])?.let { return Match(it, "ExactId") }
        }

        val country = channel.countryHint
        val candidates = ChannelNormalizer.getNormalizedCandidates(ChannelNormalizer.normalize(channel.name), country)
        for (cand in candidates) {
            val alias = ChannelNormalizer.getCanonicalAlias(cand, country)
            if (alias.isNotEmpty()) pickBest(byAlias[alias], country, checkMs)?.let { return Match(it, "Alias") }
        }
        for (cand in candidates) {
            pickBest(byNormalized[cand], country, checkMs)?.let { return Match(it, "ExactName") }
        }
        return findSimilar(candidates, country)?.let { Match(it, "Fuzzy") }
    }

    private fun findSimilar(candidates: List<String>, country: String): XmltvChannelEntry? {
        if (byToken.isEmpty()) return null
        var bestScore = 0.78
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
        fun real(e: XmltvChannelEntry) = !ChannelNormalizer.isPlaceholderSchedule(e.programs, checkMs)
        fun live(e: XmltvChannelEntry) = e.programs.any { it.isLiveAt(checkMs) }
        val sameCountry = if (country.isEmpty()) emptyList() else list.filter { it.countryCode.equals(country, ignoreCase = true) }
        return sameCountry.firstOrNull { real(it) && live(it) }
            ?: sameCountry.firstOrNull { real(it) }
            ?: list.firstOrNull { real(it) && live(it) }
            ?: sameCountry.firstOrNull()
            ?: list.first()
    }

    companion object {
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

                val country = countryOf(entry)
                var primaryNorm = ""
                for (name in namesOf(entry)) {
                    val norm = ChannelNormalizer.normalize(name)
                    if (norm.isEmpty()) continue
                    if (primaryNorm.isEmpty()) primaryNorm = norm
                    for (cand in ChannelNormalizer.getNormalizedCandidates(norm, country)) {
                        val byName = norms.getOrPut(cand) { ArrayList() }
                        if (byName.none { it === entry }) byName.add(entry)
                        val alias = ChannelNormalizer.getCanonicalAlias(cand, country)
                        if (alias.isNotEmpty()) {
                            val sameAlias = aliases.getOrPut(alias) { ArrayList() }
                            if (sameAlias.none { it === entry }) sameAlias.add(entry)
                        }
                    }
                }

                if (primaryNorm.length >= 3) {
                    val item = IndexedEntry(entry, primaryNorm, country, ChannelNormalizer.extractNumbersKey(primaryNorm))
                    for (tok in primaryNorm.split(' ').distinct()) {
                        if (tok.isNotEmpty()) tokens.getOrPut(tok) { ArrayList() }.add(item)
                    }
                }
            }
            return GuideIndex(exact, norms, aliases, tokens, entries)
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
