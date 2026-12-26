package com.chosenplayer.tv.telegram

import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.sources.SourceProvider

/** Lets the watch list, "continue watching" and the player treat a video from Telegram like a movie of a server. */
class TelegramProvider(private val client: TelegramClient) : SourceProvider {
    override val type = SourceType.M3U
    override val expiryText = ""
    override val providerEpgUrls = emptyList<String>()

    override suspend fun resolveVodUrl(item: VodItem): Pair<String, Map<String, String>> {
        val link = TelegramLink.parse(item.streamUrl) ?: throw TelegramError(404, TelegramError.GONE)
        client.streams.prepare(link)
        return link.url to emptyMap()
    }

    override suspend fun connect(onProgress: (String) -> Unit) {}
    override suspend fun getCategories(mediaType: String) = emptyList<CategoryInfo>()
    override suspend fun getLiveChannels(categoryId: String) = emptyList<ChannelItem>()
    override suspend fun getVodItems(categoryId: String, page: Int) = emptyList<VodItem>() to false
    override suspend fun getSeriesItems(categoryId: String, page: Int) = emptyList<SeriesItem>() to false
    override suspend fun searchVod(query: String) = emptyList<VodItem>()
    override suspend fun searchSeries(query: String) = emptyList<SeriesItem>()
    override suspend fun getSeasons(series: SeriesItem) = emptyList<SeasonItem>()
    override suspend fun getEpisodes(series: SeriesItem, season: SeasonItem) = emptyList<EpisodeItem>()
    override suspend fun resolveLiveUrl(channel: ChannelItem) = throw TelegramError(0, TelegramError.GONE)
    override suspend fun resolveEpisodeUrl(episode: EpisodeItem) = throw TelegramError(0, TelegramError.GONE)
}
