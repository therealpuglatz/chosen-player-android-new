package com.chosenplayer.tv.model

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class SourceType {
    STALKER,
    XTREAM,
    M3U
}

@Serializable
data class ServerProfile(
    val id: String = UUID.randomUUID().toString().replace("-", ""),
    val name: String = "",
    val type: SourceType = SourceType.XTREAM,
    val url: String = "",
    val username: String = "",
    val protectedMac: String = "",
    val protectedPassword: String = "",
    val customEpgUrl: String = "",
    val epgOffsetMinutes: Int = 0,
    val customUserAgent: String = ""
)

/** What the server tells about the subscription. The numbers are null when it does not tell them, or when there is no limit. */
data class AccountInfo(val status: String = "", val activeConnections: Int? = null, val maxConnections: Int? = null) {
    val isActive: Boolean get() = status.isBlank() || status.equals("Active", ignoreCase = true)
    val hasFreeConnection: Boolean get() = activeConnections != null && maxConnections != null && activeConnections < maxConnections
}

data class RuntimeServerState(
    val profile: ServerProfile,
    val connected: Boolean = false,
    val busy: Boolean = false,
    val connectProgress: Float = 0f,
    val statusText: String = "",
    val expiryText: String = "",
    val account: AccountInfo? = null,
    val liveCategories: List<CategoryInfo> = emptyList(),
    val liveChannels: List<ChannelItem> = emptyList(),
    val radioCategories: List<CategoryInfo> = emptyList(),
    val radioChannels: List<ChannelItem> = emptyList(),
    val vodCategories: List<CategoryInfo> = emptyList(),
    val seriesCategories: List<CategoryInfo> = emptyList()
)

data class CategoryInfo(
    val id: String,
    val name: String,
    val mediaType: String = "live"
)

data class ChannelItem(
    val serverId: String,
    val id: String,
    val name: String,
    val categoryId: String,
    val categoryIds: List<String> = emptyList(),
    val categoryName: String = "",
    val logoUrl: String = "",
    val streamUrl: String = "",
    val cmd: String = "",
    val tvgId: String = "",
    val tvgName: String = "",
    val countryHint: String = "",
    val isSports: Boolean = false,
    val isRadio: Boolean = false,
    val hasArchive: Boolean = false,
    val archiveHours: Int = 0,
    val streamHeaders: Map<String, String> = emptyMap()
) {
    // Kept and not made each time: lists ask every channel for it again and again
    val uniqueKey: String = "$serverId|$id"
}

data class VodItem(
    val serverId: String,
    val id: String,
    val name: String,
    val originalName: String = "",
    val categoryId: String = "",
    val categoryName: String = "",
    val posterUrl: String = "",
    val year: String = "",
    val rating: String = "",
    val description: String = "",
    val cmd: String = "",
    val streamUrl: String = "",
    val containerExtension: String = "mp4",
    val isSeries: Boolean = false
) {
    val uniqueKey: String = "$serverId|vod|$id"
}

data class SeriesItem(
    val serverId: String,
    val id: String,
    val name: String,
    val originalName: String = "",
    val categoryId: String = "",
    val categoryName: String = "",
    val posterUrl: String = "",
    val year: String = "",
    val rating: String = "",
    val description: String = "",
    val cmd: String = ""
) {
    val uniqueKey: String = "$serverId|series|$id"
}

data class SeasonItem(
    val id: String,
    val seasonNumber: Int,
    val name: String,
    val cmd: String = "",
    val preloadedEpisodes: List<EpisodeItem> = emptyList()
)

data class EpisodeItem(
    val serverId: String,
    val seriesId: String,
    val seasonNumber: Int,
    val seasonId: String = "",
    val episodeNumber: Int,
    val id: String,
    val title: String,
    val streamUrl: String = "",
    val cmd: String = "",
    val containerExtension: String = "mp4"
)

@Serializable
data class EpgProgram(
    val startUtcMs: Long,
    val endUtcMs: Long,
    val title: String,
    val description: String = "",
    val category: String = "",
    val sourceLabel: String = "",
    val providerProgramId: String = "",
    val providerCmd: String = "",
    // How far the user moved the guide. Already included in the start and the end.
    val shiftMs: Long = 0L
) {
    fun shifted(byMs: Long): EpgProgram =
        if (byMs == 0L) this else copy(startUtcMs = startUtcMs + byMs, endUtcMs = endUtcMs + byMs, shiftMs = shiftMs + byMs)

    /** The times the guide itself gave. Servers know their archive by these. */
    fun original(): EpgProgram = shifted(-shiftMs)

    fun isLiveAt(nowUtcMs: Long): Boolean = startUtcMs <= nowUtcMs && endUtcMs > nowUtcMs
    fun progressAt(nowUtcMs: Long): Float {
        val dur = (endUtcMs - startUtcMs).coerceAtLeast(1L)
        return ((nowUtcMs - startUtcMs).toFloat() / dur.toFloat()).coerceIn(0f, 1f)
    }
    fun remainingMinutesAt(nowUtcMs: Long): Long = ((endUtcMs - nowUtcMs) / 60_000L).coerceAtLeast(0L)
}

/** What a server told about the past of one channel, with the times of the server and in their order. */
class PastPrograms(val programs: List<EpgProgram>, val readAtMs: Long)

@Serializable
data class EpgSourceConfig(
    val Name: String = "",
    val Url: String = "",
    val CountryCode: String = "ALL",
    val IsSportsFocused: Boolean = false,
    val Enabled: Boolean = true,
    val Priority: Int = 10
)

@Serializable
data class EpgOverride(
    val xmltvChannelId: String = "",
    val offsetMinutes: Int = 0
)

/** The guide of one channel. The times are the ones to show: the shift the user chose is already included. */
data class EpgResolution(
    val programs: List<EpgProgram> = emptyList(),
    val sourceLabel: String = "",
    val matchType: String = "None",
    val matchedXmltvId: String = "",
    val matchedXmltvName: String = ""
) {
    companion object {
        val EMPTY = EpgResolution()
    }
}

@Serializable
data class ImdbMeta(
    val imdbId: String = "",
    val title: String = "",
    val year: String = "",
    val rating: String = "",
    val genres: String = "",
    val cast: String = "",
    val plot: String = "",
    val posterUrl: String = ""
)

data class SubtitleItem(
    val id: String,
    val title: String,
    val language: String,
    val source: String,
    val downloadUrl: String,
    val isZip: Boolean = false,
    val isMachine: Boolean = false
)

data class RecordingFileItem(
    val filePath: String,
    val fileName: String,
    val channelName: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long
)

@Serializable
data class CustomGroup(
    val id: String = UUID.randomUUID().toString().replace("-", ""),
    val name: String = "",
    val channelKeys: List<String> = emptyList()
)

@Serializable
data class WatchProgressEntry(
    val mediaKey: String = "",
    val serverId: String = "",
    val mediaType: String = "vod", // "vod" or "episode"
    val itemId: String = "",
    val seriesId: String = "",
    val title: String = "",
    val subtitle: String = "",
    val posterUrl: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val seasonNumber: Int = 0,
    val episodeNumber: Int = 0,
    val updatedAtMs: Long = 0L,
    val cmd: String = "",
    val streamUrl: String = "",
    val containerExtension: String = "mp4"
) {
    val progressFraction: Float
        get() = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f

    /** Kept after the end, so the list still shows where the viewer is in the series. */
    val isFinishedEpisode: Boolean get() = mediaType == "episode" && progressFraction >= EPISODE_FINISHED_AT

    companion object {
        const val EPISODE_FINISHED_AT = 0.90f
    }
}

@Serializable
data class WatchlistEntry(
    val mediaKey: String = "",
    val serverId: String = "",
    val mediaType: String = "vod", // "vod" or "series"
    val itemId: String = "",
    val title: String = "",
    val posterUrl: String = "",
    val year: String = "",
    val rating: String = "",
    val originalName: String = "",
    val categoryId: String = "",
    val categoryName: String = "",
    val cmd: String = "",
    val streamUrl: String = "",
    val containerExtension: String = "mp4"
)

@Serializable
data class AppSettings(
    val language: String = "en",
    val languageChosenByUser: Boolean = false,
    val autoSyncEpg: Boolean = true,
    val hideEpg: Boolean = false,
    val lastServerId: String = "",
    val lastChannelByServer: Map<String, String> = emptyMap(),
    val lastCategoryByServer: Map<String, String> = emptyMap(),
    val themeId: String = "obsidian",
    val themeChosenByUser: Boolean = false,
    // v2.0 Player & Power-User settings
    val bufferSize: String = "medium", // small, medium, large
    val decoderMode: String = "hardware", // hardware, software
    val enableAfr: Boolean = false,
    val enableTunneling: Boolean = false,
    val enableAudioPassthrough: Boolean = false,
    val audioOffsetMs: Int = 0,
    val globalUserAgent: String = "",
    // v2.0 Parental Controls
    val parentalPin: String = "",
    val parentalLockVod: Boolean = false,
    val parentalLockSettings: Boolean = false,
    val lockedCategories: Set<String> = emptySet(), // "serverId|categoryId"
    val lockedChannels: Set<String> = emptySet(),
    val largeText: Boolean = false,
    val menuAlwaysOpen: Boolean = false,
    val liveAsList: Boolean = false, // channels without the hours
    val pinFailures: Int = 0,
    val pinBlockedUntilMs: Long = 0L,
    // v2.0 Recent channel history
    val recentChannelKeys: List<String> = emptyList(),
    // v2.1 System, PVR, Remote Mapping & Custom XMLTV
    val autoStartOnBoot: Boolean = false,
    val recordingFolderPath: String = "",
    val remoteRightAction: String = "previous_channel", // the id of a RemoteAction, like the next two
    val remoteHoldOkAction: String = "channel_menu",
    val remoteButtons: Map<String, String> = emptyMap(), // by the id of the button
    val remoteLeftAction: String = "channel_drawer",    // channel_drawer, previous_channel
    val customXmltvUrls: List<String> = emptyList()
) {
    /** Up to 2.26 the default was Coronation, and it was saved also when nobody chose it. */
    fun withDefaultTheme(): AppSettings =
        if (!themeChosenByUser && themeId == "coronation") copy(themeId = "obsidian") else this
}

/** The program of the archive that was watched last, until a live channel is watched after it. */
@Serializable
data class ArchivePlace(
    val serverId: String = "",
    val channelId: String = "",
    val program: EpgProgram = EpgProgram(0L, 0L, ""),
    val positionMs: Long = 0L
)

@Serializable
data class ScheduledRecording(
    val id: String = UUID.randomUUID().toString().replace("-", ""),
    val serverId: String = "",
    val channelId: String = "",
    val channelKey: String = "",
    val channelName: String = "",
    val programTitle: String = "",
    val startUtcMs: Long = 0L,
    val endUtcMs: Long = 0L,
    val started: Boolean = false,
    // Why there is no recording, as a key of Loc. Empty while there still can be one.
    val problem: String = ""
)

@Serializable
data class ProgramReminder(
    val id: String = UUID.randomUUID().toString().replace("-", ""),
    val serverId: String = "",
    val channelId: String = "",
    val channelKey: String = "",
    val channelName: String = "",
    val programTitle: String = "",
    val startUtcMs: Long = 0L,
    val triggered: Boolean = false
)

@Serializable
data class BackupBundle(
    val version: Int = 2,
    val exportedAtMs: Long = 0L,
    val settings: AppSettings = AppSettings(),
    val servers: List<ServerProfile> = emptyList(),
    val favorites: Set<String> = emptySet(),
    val customGroups: List<CustomGroup> = emptyList(),
    val hiddenCategories: Set<String> = emptySet(),
    val hiddenChannels: Set<String> = emptySet(),
    val watchProgress: Map<String, WatchProgressEntry> = emptyMap(),
    val watchedEpisodes: Set<String> = emptySet(),
    val watchlist: List<WatchlistEntry> = emptyList(),
    val epgOverrides: Map<String, EpgOverride> = emptyMap(),
    // Only inside a backup that is locked with a password
    val secrets: List<ServerSecret> = emptyList()
)

@Serializable
data class ServerSecret(
    val serverId: String = "",
    val mac: String = "",
    val password: String = "",
    // This device could no longer read the password when the backup was made
    val incomplete: Boolean = false
)

data class UpdateReleaseInfo(
    val tagName: String,
    val version: String,
    val title: String,
    val releaseNotes: String,
    val htmlUrl: String,
    val apkName: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
    val hasUpdate: Boolean
)

@Serializable
data class ServerRecipe(
    val serverId: String = "",
    val resolvedEndpoint: String = "",
    val seriesUsesVodModule: Boolean = false,
    val vodVariant: Int = -1,
    val vodUsesFileLookup: Boolean = false,
    val epVariant: Int = -1,
    val epModule: String = "",
    val epUsesFileLookup: Boolean = false,
    val consecutiveFailures: Int = 0,
    val updatedAtMs: Long = 0L
)
