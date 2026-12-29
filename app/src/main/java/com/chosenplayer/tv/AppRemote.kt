package com.chosenplayer.tv

import android.view.KeyEvent
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.model.AppSettings
import com.chosenplayer.tv.player.NowPlaying
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ==================== PROGRAMMING THE BUTTONS OF THE REMOTE ====================

/** What a button can do. The [id] is saved in the settings and must not change. */
enum class RemoteAction(val id: String, val title: String) {
    PREVIOUS_CHANNEL("previous_channel", "Previous Channel"),
    NEXT_IN_LIST("channel_up", "Next channel in the list"),
    BACK_IN_LIST("channel_down", "Channel before it in the list"),
    CHANNEL_LIST("channel_list", "Channel List"),
    FAVORITE_CHANNELS("favorites", "Favorite channels"),
    TOGGLE_FAVORITE("toggle_favorite", "Add to the favorites or remove"),
    INFO("epg_info", "What is on now"),
    CHANNEL_MENU("channel_menu", "Menu of the channel"),
    CHANNEL_ARCHIVE("channel_archive", "Archive of the channel"),
    RECORD("record", "Start or stop recording"),
    PLAY_PAUSE("play_pause", "Pause or go on (movie and archive)"),
    MINUTE_FORWARD("minute_forward", "A minute forward (movie and archive)"),
    MINUTE_BACK("minute_back", "A minute back (movie and archive)"),
    TRACKS("tracks", "Audio, subtitles and picture"),
    PICTURE_SIZE("picture_size", "Picture size"),
    PIP("pip", "Picture-in-Picture"),
    HOME("home", "Home"),
    LIVE_TV("live_tv", "Live TV"),
    GUIDE("guide", "EPG Guide"),
    SEARCH("search", "Open the search"),
    MOVIES("movies", "VOD"),
    SERIES("series", "Series"),
    RECORDINGS("recordings", "Recordings"),
    NOTHING("nothing", "Nothing");

    companion object {
        fun of(id: String?): RemoteAction? = entries.firstOrNull { it.id == id }
    }
}

/** What only the full screen can show, because its lists and bars are its own. */
internal enum class PlayerCommand { CHANNELS, CHANNELS_AGAIN, INFO, TRACKS }

/** A button is known by its code, and one without a code by the number that the remote sends. */
internal object RemoteButtons {
    /** The app cannot be used without these, and the sound and the power belong to the TV. */
    private val FIXED = setOf(
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_HOME
    )
    private val OF_THE_TV = setOf(
        KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE, KeyEvent.KEYCODE_MUTE,
        KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_SLEEP, KeyEvent.KEYCODE_WAKEUP, KeyEvent.KEYCODE_SOFT_SLEEP
    )

    /** What buttons with a clear name do until they are programmed. */
    private val USUAL = mapOf(
        KeyEvent.KEYCODE_GUIDE to RemoteAction.GUIDE,
        KeyEvent.KEYCODE_INFO to RemoteAction.INFO,
        KeyEvent.KEYCODE_LAST_CHANNEL to RemoteAction.PREVIOUS_CHANNEL,
        KeyEvent.KEYCODE_CAPTIONS to RemoteAction.TRACKS,
        KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK to RemoteAction.TRACKS,
        KeyEvent.KEYCODE_SEARCH to RemoteAction.SEARCH
    ).mapKeys { "${it.key}" }

    private val NAMES = mapOf(
        KeyEvent.KEYCODE_PROG_RED to "Red button", KeyEvent.KEYCODE_PROG_GREEN to "Green button",
        KeyEvent.KEYCODE_PROG_YELLOW to "Yellow button", KeyEvent.KEYCODE_PROG_BLUE to "Blue button",
        KeyEvent.KEYCODE_MENU to "Menu button", KeyEvent.KEYCODE_GUIDE to "Guide button", KeyEvent.KEYCODE_INFO to "Info button",
        KeyEvent.KEYCODE_SEARCH to "Search button", KeyEvent.KEYCODE_LAST_CHANNEL to "Last channel button",
        KeyEvent.KEYCODE_CHANNEL_UP to "Channel up button", KeyEvent.KEYCODE_CHANNEL_DOWN to "Channel down button",
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE to "Play / pause button", KeyEvent.KEYCODE_MEDIA_PLAY to "Play button",
        KeyEvent.KEYCODE_MEDIA_PAUSE to "Pause button", KeyEvent.KEYCODE_MEDIA_STOP to "Stop button",
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD to "Fast forward button", KeyEvent.KEYCODE_MEDIA_REWIND to "Rewind button",
        KeyEvent.KEYCODE_MEDIA_NEXT to "Next button", KeyEvent.KEYCODE_MEDIA_PREVIOUS to "Previous button",
        KeyEvent.KEYCODE_MEDIA_RECORD to "Record button", KeyEvent.KEYCODE_CAPTIONS to "Subtitles button",
        KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK to "Audio button", KeyEvent.KEYCODE_SETTINGS to "Settings button",
        KeyEvent.KEYCODE_BOOKMARK to "Bookmark button"
    ).mapKeys { "${it.key}" }

    fun belongsToTheTv(event: KeyEvent): Boolean = event.keyCode in OF_THE_TV

    /** Null for a button that cannot be programmed. */
    fun idOf(event: KeyEvent): String? = when {
        event.keyCode in FIXED || event.keyCode in OF_THE_TV -> null
        event.keyCode != KeyEvent.KEYCODE_UNKNOWN -> "${event.keyCode}"
        event.scanCode != 0 -> "scan:${event.scanCode}"
        else -> null
    }

    fun actionOf(id: String, settings: AppSettings): RemoteAction? = RemoteAction.of(settings.remoteButtons[id]) ?: USUAL[id]

    fun isDigit(id: String): Boolean = digitOf(id) != null

    private fun digitOf(id: String): Int? = id.toIntOrNull()?.minus(KeyEvent.KEYCODE_0)?.takeIf { it in 0..9 }

    fun nameOf(id: String, lang: String): String {
        NAMES[id]?.let { return Loc.t(it, lang) }
        val shown = digitOf(id)?.toString() ?: id.toIntOrNull()?.let { code ->
            KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_").replace('_', ' ')
        } ?: id.substringAfter(':')
        return Loc.t("Button {0}", lang).replace("{0}", shown)
    }
}

/**
 * Every button comes here before the screen gets it. True when it was programmed and has done its work.
 * An open dialog is a window of its own and keeps all the buttons for itself.
 */
internal fun AppViewModel.onRemoteButton(event: KeyEvent): Boolean {
    val button = RemoteButtons.idOf(event) ?: return false
    if (event.action == KeyEvent.ACTION_UP) {
        if (heldButton != button) return false
        heldButton = null
        return true
    }
    if (event.action != KeyEvent.ACTION_DOWN) return false
    if (event.repeatCount > 0) return heldButton == button
    val state = _ui.value
    if (state.showSplash) return false
    val action = RemoteButtons.actionOf(button, state.appSettings) ?: return false
    // Outside the full screen digits and letters are for writing
    if (event.unicodeChar != 0 && !state.isFullscreen) return false
    heldButton = button
    runRemoteAction(action)
    return true
}

/** An action that does not fit what is on the screen says so, and does not look like a broken button. */
internal fun AppViewModel.runRemoteAction(action: RemoteAction) {
    val state = _ui.value
    val playing = state.nowPlaying
    val watching = state.isFullscreen && playing != null
    val live = state.playingChannel.takeIf { state.isFullscreen }
    // In the list of the channels it is the channel that is marked
    val channel = live ?: (playing as? NowPlaying.Catchup)?.channel?.takeIf { state.isFullscreen }
        ?: state.selectedChannel.takeIf { !state.isFullscreen && state.section == MainSection.LIVE_TV }
    val canPause = watching && playing?.isLive == false
    var done = true
    when (action) {
        RemoteAction.PREVIOUS_CHANNEL -> if (!switchToPreviousChannel()) {
            if (live != null) command(PlayerCommand.INFO) else done = false
        }
        RemoteAction.NEXT_IN_LIST -> if (live != null) zapChannel(+1) else done = false
        RemoteAction.BACK_IN_LIST -> if (live != null) zapChannel(-1) else done = false
        RemoteAction.CHANNEL_LIST -> if (live != null) command(PlayerCommand.CHANNELS) else goTo(MainSection.LIVE_TV)
        RemoteAction.FAVORITE_CHANNELS -> {
            selectCategory(FAVORITES_CATEGORY)
            if (live != null) command(PlayerCommand.CHANNELS_AGAIN) else goTo(MainSection.LIVE_TV)
        }
        RemoteAction.TOGGLE_FAVORITE -> if (channel != null) {
            toggleFavorite(channel)
            showBanner(if (channel.uniqueKey in _ui.value.favorites) "Added to the favorites" else "Removed from the favorites", channel.name)
        } else done = false
        RemoteAction.INFO -> if (watching) command(PlayerCommand.INFO) else done = false
        RemoteAction.CHANNEL_MENU -> if (channel != null) openChannelContextMenu(channel) else done = false
        RemoteAction.CHANNEL_ARCHIVE -> when {
            channel == null -> done = false
            channel.hasArchive -> openCatchupForChannel(channel)
            else -> showBanner("This channel has no archive", channel.name)
        }
        RemoteAction.RECORD -> if (channel != null) toggleRecordChannel(channel) else done = false
        RemoteAction.PLAY_PAUSE -> if (canPause) {
            player.togglePlayPause()
            command(PlayerCommand.INFO)
        } else done = false
        RemoteAction.MINUTE_FORWARD, RemoteAction.MINUTE_BACK -> if (canPause) {
            player.seekBy(if (action == RemoteAction.MINUTE_FORWARD) 60_000L else -60_000L)
            command(PlayerCommand.INFO)
        } else done = false
        RemoteAction.TRACKS -> if (watching) command(PlayerCommand.TRACKS) else done = false
        RemoteAction.PICTURE_SIZE -> if (watching) changePictureSize() else done = false
        RemoteAction.PIP -> if (watching) requestPipMode() else done = false
        RemoteAction.HOME -> goTo(MainSection.HOME)
        RemoteAction.LIVE_TV -> goTo(MainSection.LIVE_TV)
        RemoteAction.GUIDE -> goTo(MainSection.EPG_GRID)
        RemoteAction.SEARCH -> goTo(MainSection.SEARCH)
        RemoteAction.MOVIES -> goTo(MainSection.VOD)
        RemoteAction.SERIES -> goTo(MainSection.SERIES)
        RemoteAction.RECORDINGS -> goTo(MainSection.RECORDINGS)
        RemoteAction.NOTHING -> Unit
    }
    if (!done) showBanner("This button has nothing to do here")
}

private fun AppViewModel.command(what: PlayerCommand) {
    playerCommands.tryEmit(what)
}

private fun AppViewModel.goTo(section: MainSection) {
    if (_ui.value.isFullscreen) setFullscreen(false)
    if (_ui.value.section != section) setSection(section)
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun AppViewModel.changePictureSize() {
    val sizes = listOf(
        AspectRatioFrameLayout.RESIZE_MODE_FIT to "Fit",
        AspectRatioFrameLayout.RESIZE_MODE_FILL to "Stretch",
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM to "Zoom"
    )
    val (mode, name) = sizes[(sizes.indexOfFirst { it.first == player.state.value.resizeMode } + 1) % sizes.size]
    player.setResizeMode(mode)
    showBanner("Picture size", tr(name))
}

/** The line of the menus is not seen over the video, so there it is shown for a moment by itself. */
internal fun AppViewModel.showOverVideo(text: String) {
    videoNoticeJob?.cancel()
    videoNoticeJob = viewModelScope.launch {
        _ui.value = _ui.value.copy(screenNotice = text)
        delay(2_500L)
        if (_ui.value.screenNotice == text) _ui.value = _ui.value.copy(screenNotice = "")
    }
}

/** [action] is null to give the button back what it did before. */
internal fun AppViewModel.programButton(id: String, action: RemoteAction?) = updatePlayerSettings {
    it.copy(remoteButtons = if (action == null) it.remoteButtons - id else it.remoteButtons + (id to action.id))
}
