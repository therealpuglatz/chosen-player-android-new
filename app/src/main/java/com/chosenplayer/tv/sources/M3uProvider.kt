package com.chosenplayer.tv.sources

import com.chosenplayer.tv.epg.ChannelNormalizer
import com.chosenplayer.tv.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.security.MessageDigest

class M3uProvider(
    private val serverId: String,
    private val playlistUrl: String
) : SourceProvider {

    override val type: SourceType = SourceType.M3U
    override val expiryText: String = "M3U"
    override var providerEpgUrls: List<String> = emptyList()
        private set

    private var channels: List<ChannelItem> = emptyList()
    private var categories: List<CategoryInfo> = emptyList()

    override var renamedChannelIds: Map<String, String> = emptyMap()
        private set

    override suspend fun connect(onProgress: (String) -> Unit) {
        onProgress("Downloading M3U playlist...")
        val text = withContext(Dispatchers.IO) {
            val req = Request.Builder()
                .url(playlistUrl.trim())
                .header("User-Agent", "ChosenPlayer/1.0 (AndroidTV)")
                .build()
            SharedHttp.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                resp.body?.string() ?: ""
            }
        }
        onProgress("Parsing M3U channels...")
        parse(text)
    }

    private fun parse(text: String) {
        val lines = text.lines()
        val epgUrls = LinkedHashSet<String>()
        val catNames = LinkedHashSet<String>()
        val out = ArrayList<ChannelItem>()

        var pendingExtinf: String? = null
        var idx = 0
        val renamed = HashMap<String, String>()
        val sameChannel = HashMap<String, Int>()

        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTM3U", ignoreCase = true)) {
                Regex("(?:url-tvg|x-tvg-url)\\s*=\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE)
                    .findAll(line)
                    .forEach { m ->
                        m.groupValues[1].split(',').map { it.trim() }.filter { it.startsWith("http") }.forEach { epgUrls.add(it) }
                    }
                continue
            }
            if (line.startsWith("#EXTINF:", ignoreCase = true)) {
                pendingExtinf = line
                continue
            }
            if (line.startsWith("#")) continue

            val ext = pendingExtinf ?: ""
            pendingExtinf = null
            idx++

            val tvgId = attr(ext, "tvg-id")
            val tvgName = attr(ext, "tvg-name")
            val logo = attr(ext, "tvg-logo")
            val group = attr(ext, "group-title").ifBlank { "General" }
            val name = ext.substringAfterLast(',', "").trim().ifBlank { tvgName.ifBlank { "Channel $idx" } }
            val catchupDays = attr(ext, "catchup-days").toIntOrNull() ?: attr(ext, "tvg-rec").toIntOrNull() ?: 0

            // Until version 2.14 the id was the place in the list, so favorites moved to other channels when the list changed
            val base = stableId(name, group, tvgId)
            val copy = sameChannel.merge(base, 1, Int::plus)!!
            val id = if (copy == 1) base else "$base-$copy"
            renamed["m3u_$idx"] = id

            catNames.add(group)
            out.add(
                ChannelItem(
                    serverId = serverId,
                    id = id,
                    name = name,
                    categoryId = group,
                    categoryName = group,
                    logoUrl = logo,
                    streamUrl = line,
                    tvgId = tvgId,
                    tvgName = tvgName.ifBlank { name },
                    countryHint = ChannelNormalizer.detectCountry(name, group, tvgId),
                    isSports = ChannelNormalizer.isSportsChannel(name, group),
                    isRadio = attr(ext, "radio").equals("true", ignoreCase = true) || group.contains("radio", ignoreCase = true) || group.contains("רדיו"),
                    hasArchive = catchupDays > 0,
                    archiveHours = catchupDays * 24
                )
            )
        }
        providerEpgUrls = epgUrls.toList()
        renamedChannelIds = renamed
        channels = out
        categories = catNames.map { CategoryInfo(id = it, name = it, mediaType = "live") }
    }

    private fun stableId(name: String, group: String, tvgId: String): String {
        val digest = MessageDigest.getInstance("MD5").digest("$name\n$group\n$tvgId".toByteArray())
        return "m3u-" + digest.take(6).joinToString("") { "%02x".format(it) }
    }

    private fun attr(extinf: String, key: String): String {
        val m = Regex("$key\\s*=\\s*\"([^\"]*)\"", RegexOption.IGNORE_CASE).find(extinf)
        return m?.groupValues?.getOrNull(1)?.trim() ?: ""
    }

    override suspend fun getCategories(mediaType: String): List<CategoryInfo> =
        if (mediaType == "live") categories else emptyList()

    override suspend fun getLiveChannels(categoryId: String): List<ChannelItem> =
        if (categoryId.isBlank() || categoryId == "*") channels else channels.filter { it.categoryId == categoryId }

    override suspend fun getRadioChannels(): List<ChannelItem> =
        channels.filter { it.isRadio }

    override suspend fun getVodItems(categoryId: String, page: Int): Pair<List<VodItem>, Boolean> = emptyList<VodItem>() to false
    override suspend fun getSeriesItems(categoryId: String, page: Int): Pair<List<SeriesItem>, Boolean> = emptyList<SeriesItem>() to false
    override suspend fun searchVod(query: String): List<VodItem> = emptyList()
    override suspend fun searchSeries(query: String): List<SeriesItem> = emptyList()
    override suspend fun getSeasons(series: SeriesItem): List<SeasonItem> = emptyList()
    override suspend fun getEpisodes(series: SeriesItem, season: SeasonItem): List<EpisodeItem> = emptyList()

    override suspend fun resolveLiveUrl(channel: ChannelItem): Pair<String, Map<String, String>> = channel.streamUrl to emptyMap()
    override suspend fun resolveVodUrl(item: VodItem): Pair<String, Map<String, String>> = item.streamUrl to emptyMap()
    override suspend fun resolveEpisodeUrl(episode: EpisodeItem): Pair<String, Map<String, String>> = episode.streamUrl to emptyMap()
}
