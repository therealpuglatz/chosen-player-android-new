package com.chosenplayer.tv

import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.player.NowPlaying
import com.chosenplayer.tv.telegram.TelegramAd
import com.chosenplayer.tv.telegram.TelegramVideo

enum class MainSection {
    HOME,
    SEARCH,
    LIVE_TV,
    EPG_GRID,
    LIVE_SPORTS,
    ARCHIVE,
    VOD,
    SERIES,
    RADIO,
    TELEGRAM,
    FAVORITES,
    HISTORY,
    RECORDINGS,
    SERVERS,
    SETTINGS
}

data class SportsGuideRow(
    val serverId: String,
    val serverName: String,
    val channel: ChannelItem,
    val current: EpgProgram?,
    val next: EpgProgram?,
    val sourceLabel: String
)

/** What can be done with a movie or a series of the watch list, or with an item of "continue watching". */
data class WatchMenu(
    val title: String,
    val posterUrl: String,
    val movie: VodItem? = null,
    val series: SeriesItem? = null,
    val progress: WatchProgressEntry? = null,
    val fromHome: Boolean = false,
    val online: Boolean = true,
    val nextEpisode: EpisodeItem? = null,
    val nextNote: String = "", // a key of Loc, while there is no next episode to offer
    val playNextWhenFound: Boolean = false
) {
    val lookingForNext: Boolean get() = nextNote == LOOKING_FOR_NEXT

    companion object {
        const val LOOKING_FOR_NEXT = "Looking for the next episode..."
    }
}

/** The videos of one chat of Telegram that is open on the screen. [chatId] is 0 for all the chats together. */
data class TelegramPage(
    val chatId: Long,
    val title: String,
    val query: String = "",
    val videos: List<TelegramVideo> = emptyList(),
    val loading: Boolean = true,
    val hasMore: Boolean = false,
    val error: String = "", // a key of Loc
    val ad: TelegramAd? = null
)

/** The page of the report on the home network (empty without a network), and its last lines for a photo of the screen. */
data class FaultReport(val url: String, val lastLines: List<String>)

data class AppUiState(
    val showSplash: Boolean = true,
    val showExitDialog: Boolean = false,
    val deleteQuestion: String = "", // a key of Loc, empty while nothing is asked
    val deleteName: String = "",
    val showManageGroupsDialog: Boolean = false,
    val showPinDialog: Boolean = false,
    val pinDialogMode: String = "", // "set_pin" or "unlock"
    val pinError: String = "",
    val parentalUnlocked: Boolean = false,
    val themeId: String = "obsidian",
    val appSettings: AppSettings = AppSettings(),
    // v2.0 Custom Groups, Hidden, History, Watch Progress, Watchlist, Sleep Timer, Backup
    val customGroups: List<CustomGroup> = emptyList(),
    val hiddenCategories: Set<String> = emptySet(),
    val hiddenChannels: Set<String> = emptySet(),
    val recentChannelKeys: List<String> = emptyList(),
    val previousChannelKey: String? = null,
    val watchProgress: Map<String, WatchProgressEntry> = emptyMap(),
    val watchedEpisodes: Set<String> = emptySet(),
    val watchlist: List<WatchlistEntry> = emptyList(),
    val watchMenu: WatchMenu? = null,
    val sleepTimerEndMs: Long = 0L,
    val sleepTimerRemainingMin: Int = 0,
    // v2.1 EPG Grid, Manual Assign EPG, Scheduled Recordings & Reminders
    val assignEpgChannel: ChannelItem? = null,
    val scheduledRecordings: List<ScheduledRecording> = emptyList(),
    val reminders: List<ProgramReminder> = emptyList(),
    val epgGridOffsetHours: Int = 0,
    val epgGridProgramAction: Pair<ChannelItem, EpgProgram>? = null,
    // v2.2 VesperTV Shell, QR Phone Pairing, 4.5h Wide EPG & Infinite Scroll
    val faultReport: FaultReport? = null,
    val showQrPairingDialog: Boolean = false,
    val qrPairingUrl: String = "",
    val qrPairingMessage: String = "",
    val inlineEpgOffsetHours: Int = 0,
    val vodNextPage: Int = 1,
    val vodHasMore: Boolean = false,
    val vodLoadingMore: Boolean = false,
    val seriesNextPage: Int = 1,
    val seriesHasMore: Boolean = false,
    val seriesLoadingMore: Boolean = false,
    val section: MainSection = MainSection.HOME,
    val language: String = "en",
    val statusBanner: String = "",
    val screenNotice: String = "", // shown over the video
    val epgStatus: String = "",
    val epgRevision: Int = 0,
    // Changes once a minute, so "now playing" and the progress bars move on also when nothing is pressed
    val clockMinute: Long = 0L,
    val servers: List<RuntimeServerState> = emptyList(),
    val activeServerId: String? = null,
    val selectedCategoryId: String = "*",
    val categorySwitchNonce: Int = 0,
    val liveSearchQuery: String = "",
    val liveSearchEpgHits: Map<String, EpgProgram> = emptyMap(),
    val liveSearchingEpg: Boolean = false,
    val liveCategoryLoading: Boolean = false,
    val selectedChannel: ChannelItem? = null,
    val previewingChannelKey: String? = null,
    val favorites: Set<String> = emptySet(),
    val isFullscreen: Boolean = false,
    val fullscreenExitNonce: Int = 0,
    val zapNonce: Int = 0,
    val autoConnectingOnStartup: Boolean = false,
    // Channel long-press context menu
    val contextMenuChannel: ChannelItem? = null,
    // Radio
    val selectedRadioCategoryId: String = "*",
    val radioSearchQuery: String = "",
    val playingRadioStation: ChannelItem? = null,
    // Telegram
    val hasTelegram: Boolean = false,
    val telegramPage: TelegramPage? = null,
    // Live Sports
    val sportsRows: List<SportsGuideRow> = emptyList(),
    val sportsLoading: Boolean = false,
    val sportsOnlyWithEpg: Boolean = true,
    val sportsQuery: String = "",
    // Archive (Catchup-enabled channels)
    val archiveCategoryId: String = "*",
    val archiveSearchQuery: String = "",
    val archiveSearchEpgHits: Map<String, EpgProgram> = emptyMap(),
    val archiveSearchingEpg: Boolean = false,
    val archiveScanStatus: String = "",
    // The item that really plays (selectedChannel is only the highlighted one)
    val nowPlaying: NowPlaying? = null,
    // VOD & Series + Autocomplete Suggestions
    val vodItems: List<VodItem> = emptyList(),
    val vodSuggestions: List<VodItem> = emptyList(),
    val vodSearching: Boolean = false,
    val vodCategoryId: String = "*",
    val vodSearchQuery: String = "",
    val vodWatchlistOnly: Boolean = false,
    val vodLoading: Boolean = false,
    val selectedVod: VodItem? = null,
    val vodDetailsItem: VodItem? = null,
    val seriesItems: List<SeriesItem> = emptyList(),
    val seriesSuggestions: List<SeriesItem> = emptyList(),
    val seriesSearching: Boolean = false,
    val seriesCategoryId: String = "*",
    val seriesSearchQuery: String = "",
    val seriesWatchlistOnly: Boolean = false,
    val seriesLoading: Boolean = false,
    val selectedSeries: SeriesItem? = null,
    val seriesDetailsItem: SeriesItem? = null,
    val seasonsLoading: Boolean = false,
    val episodesLoading: Boolean = false,
    val seasons: List<SeasonItem> = emptyList(),
    val selectedSeason: SeasonItem? = null,
    val episodes: List<EpisodeItem> = emptyList(),
    val selectedImdbForKey: String = "",
    val selectedImdb: ImdbMeta? = null,
    val imdbLoading: Boolean = false,
    // Subtitles
    val showSubtitlesDialog: Boolean = false,
    val subtitleHeaderContext: String = "",
    val subtitleResults: List<SubtitleItem> = emptyList(),
    val subtitlesLoading: Boolean = false,
    val subtitleMessage: String = "",
    // Catchup
    val showCatchupDialog: Boolean = false,
    val catchupLoading: Boolean = false,
    val catchupChannel: ChannelItem? = null,
    val catchupPrograms: List<EpgProgram> = emptyList(),
    // Server Editor Dialog
    val editingServer: ServerProfile? = null,
    val showServerDialog: Boolean = false,
    // Updates
    val updateInfo: UpdateReleaseInfo? = null,
    val updateChecking: Boolean = false,
    val updateDownloadPct: Int? = null,
    val updateMessage: String = ""
) {
    val liveWideEpgMode: Boolean get() = !appSettings.liveAsList
    val sidebarPinned: Boolean get() = appSettings.menuAlwaysOpen
    val playingAccount: AccountInfo? get() = nowPlaying?.let { p -> servers.firstOrNull { it.profile.id == p.serverId }?.account }
    val playingChannel: ChannelItem? get() = (nowPlaying as? NowPlaying.Live)?.channel
}
