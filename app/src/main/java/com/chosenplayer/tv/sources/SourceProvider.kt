package com.chosenplayer.tv.sources

import com.chosenplayer.tv.model.*
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

object SharedHttp {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(18, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    val longReadClient: OkHttpClient = client.newBuilder()
        .readTimeout(95, TimeUnit.SECONDS)
        .build()

    val noRedirectClient: OkHttpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    val noRedirectLongClient: OkHttpClient = longReadClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    val noRedirectFastClient: OkHttpClient = client.newBuilder()
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(9, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    // For questions about the past of many channels: a server that does not answer is given up quickly
    val archiveIndexClient: OkHttpClient = client.newBuilder()
        .dispatcher(Dispatcher().apply {
            maxRequests = 40
            maxRequestsPerHost = 16
        })
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    val noRedirectArchiveClient: OkHttpClient = archiveIndexClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    fun isBadPlaceholderTitle(s: String): Boolean {
        val t = s.trim()
        if (t.isEmpty()) return true
        val low = t.lowercase()
        return low == "video_name_format" ||
            low.contains("video_name_format") ||
            low == "%s" ||
            low == "{name}" ||
            low == "null" ||
            low == "undefined"
    }

    fun pickCleanTitle(vararg candidates: String, fallback: String): String {
        for (c in candidates) {
            val cleaned = c.trim()
            if (!isBadPlaceholderTitle(cleaned)) return cleaned
        }
        return fallback
    }
}

interface SourceProvider {
    val type: SourceType
    val expiryText: String
    val providerEpgUrls: List<String>

    /** Ids that older versions of the app gave to the channels, and the ids they have now. */
    val renamedChannelIds: Map<String, String> get() = emptyMap()

    /** Null when this kind of server does not tell. */
    suspend fun readAccount(): AccountInfo? = null

    suspend fun connect(onProgress: (String) -> Unit = {})
    suspend fun getCategories(mediaType: String): List<CategoryInfo>
    suspend fun getLiveChannels(categoryId: String = "*"): List<ChannelItem>
    suspend fun getVodItems(categoryId: String = "*", page: Int = 1): Pair<List<VodItem>, Boolean>
    suspend fun getSeriesItems(categoryId: String = "*", page: Int = 1): Pair<List<SeriesItem>, Boolean>
    suspend fun searchVod(query: String): List<VodItem>
    suspend fun searchSeries(query: String): List<SeriesItem>
    suspend fun getSeasons(series: SeriesItem): List<SeasonItem>
    suspend fun getEpisodes(series: SeriesItem, season: SeasonItem): List<EpisodeItem>

    suspend fun resolveLiveUrl(channel: ChannelItem): Pair<String, Map<String, String>>
    suspend fun resolveVodUrl(item: VodItem): Pair<String, Map<String, String>>
    suspend fun resolveEpisodeUrl(episode: EpisodeItem): Pair<String, Map<String, String>>

    suspend fun getRadioChannels(): List<ChannelItem> = emptyList()
    suspend fun resolveRadioUrl(channel: ChannelItem): Pair<String, Map<String, String>> = resolveLiveUrl(channel)

    suspend fun fetchBulkProviderEpg(): Map<String, List<EpgProgram>> = emptyMap()
    suspend fun fetchChannelShortEpg(channel: ChannelItem): List<EpgProgram> = emptyList()
    suspend fun fetchCatchupPrograms(channel: ChannelItem): List<EpgProgram> = emptyList()

    /** Whether the server can be asked what its channels showed in the past. */
    val tellsPast: Boolean get() = false

    /**
     * What [channel] showed since [sinceMs], by the id of the channel, and the same of other channels if they came in the same answer.
     * Throws when the server does not answer.
     */
    suspend fun fetchPast(channel: ChannelItem, sinceMs: Long): Map<String, List<EpgProgram>> = emptyMap()

    suspend fun resolveCatchupUrl(channel: ChannelItem, program: EpgProgram): Pair<String, Map<String, String>>? = null
}
