package com.chosenplayer.tv

import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.player.NowPlaying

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

data class AppUiState(
    val showSplash: Boolean = true,
    val showExitDialog: Boolean = false,
    val deleteQuestion: String = "", // a key of Loc, empty while nothing is asked
    val deleteName: String = "",
    val showThemesDialog: Boolean = false,
    val showManageGroupsDialog: Boolean = false,
    val showPinDialog: Boolean = false,
    val pinDialogMode: String = "", // "set_pin" or "unlock"
    val pinError: String = "",
    val parentalUnlocked: Boolean = false,
    val themeId: String = "coronation",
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
    val sleepTimerEndMs: Long = 0L,
    val sleepTimerRemainingMin: Int = 0,
    // v2.1 EPG Grid, Manual Assign EPG, Scheduled Recordings & Reminders
    val assignEpgChannel: ChannelItem? = null,
    val scheduledRecordings: List<ScheduledRecording> = emptyList(),
    val reminders: List<ProgramReminder> = emptyList(),
    val epgGridOffsetHours: Int = 0,
    val epgGridProgramAction: Pair<ChannelItem, EpgProgram>? = null,
    // v2.2 VesperTV Shell, QR Phone Pairing, 4.5h Wide EPG & Infinite Scroll
    val showQrPairingDialog: Boolean = false,
    val qrPairingUrl: String = "",
    val qrPairingMessage: String = "",
    val liveWideEpgMode: Boolean = true,
    val sidebarPinned: Boolean = false,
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
    val epgStatus: String = "EPG: ...",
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
    val playingChannel: ChannelItem? get() = (nowPlaying as? NowPlaying.Live)?.channel
}
