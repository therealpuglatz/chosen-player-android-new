package com.chosenplayer.tv

import androidx.lifecycle.viewModelScope
import com.chosenplayer.tv.model.VodItem
import com.chosenplayer.tv.telegram.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

// ==================== TELEGRAM ====================

internal fun AppViewModel.watchTelegram() {
    val client = telegram ?: return
    _ui.value = _ui.value.copy(hasTelegram = true)
    player.telegramSource = { TelegramDataSource(client) }
    addTelegramProvider()
    client.onSignedOut = { viewModelScope.launch(Dispatchers.Main) { forgetTelegram() } }
    viewModelScope.launch {
        client.login.collect { if (it is TelegramLogin.Ready) addTelegramProvider() }
    }
}

/** With it the movies of Telegram can be continued from the home screen, also before the Telegram screen was opened. */
internal fun AppViewModel.addTelegramProvider() {
    val client = telegram ?: return
    if (client.wasConnected) providers[TelegramVideo.SERVER_ID] = TelegramProvider(client)
}

/** Nothing of the account stays on this TV after it was disconnected. */
private fun AppViewModel.forgetTelegram() {
    providers.remove(TelegramVideo.SERVER_ID)
    if (_ui.value.nowPlaying?.serverId == TelegramVideo.SERVER_ID) {
        stopPlayback()
        _ui.value = _ui.value.copy(isFullscreen = false)
    }
    closeTelegramPage()
    val st = _ui.value
    val progress = st.watchProgress.filterValues { it.serverId != TelegramVideo.SERVER_ID }
    val watchlist = st.watchlist.filter { it.serverId != TelegramVideo.SERVER_ID }
    storage.saveWatchProgress(progress)
    storage.saveWatchlist(watchlist)
    _ui.value = st.copy(
        watchProgress = progress,
        watchlist = watchlist,
        watchMenu = null,
        vodDetailsItem = st.vodDetailsItem?.takeIf { it.serverId != TelegramVideo.SERVER_ID }
    )
    showBanner("Telegram was disconnected from this TV")
}

fun AppViewModel.connectTelegram() {
    telegram?.start(signIn = true)
}

fun AppViewModel.cancelTelegramSignIn() {
    telegram?.cancelSignIn()
}

fun AppViewModel.askToDisconnectTelegram() =
    askToDelete("Disconnect Telegram from this TV?", tr("The videos you started and the watch list of Telegram will be removed from this TV")) { telegram?.signOut() }

internal fun AppViewModel.onTelegramOpened() {
    val client = telegram ?: return
    if (client.wasConnected) client.start(signIn = false)
    if (client.login.value is TelegramLogin.Ready && _ui.value.telegramPage == null) client.loadChats()
}

internal fun AppViewModel.onTelegramLeft() {
    // The QR code is a way into the account, so it does not go on behind another screen
    telegram?.cancelSignIn()
}

/** [chat] is null for the videos of all the channels and groups together. */
fun AppViewModel.openTelegramChat(chat: TelegramChat?) {
    val client = telegram ?: return
    closeTelegramPage()
    _ui.value = _ui.value.copy(telegramPage = TelegramPage(chat?.id ?: 0L, chat?.title ?: tr("All the videos")))
    readTelegram("", 0L)
    if (chat == null) return
    client.openChat(chat.id)
    if (chat.kind != TelegramChatKind.CHANNEL) return
    telegramAdJob = viewModelScope.launch {
        val ad = runCatching { client.advertisement(chat.id) }.getOrNull()
        ensureActive()
        _ui.value = _ui.value.copy(telegramPage = _ui.value.telegramPage?.copy(ad = ad))
    }
}

fun AppViewModel.closeTelegramPage() {
    telegramJob?.cancel()
    telegramAdJob?.cancel()
    telegramPager = null
    val page = _ui.value.telegramPage ?: return
    if (page.chatId != 0L) telegram?.closeChat(page.chatId)
    _ui.value = _ui.value.copy(telegramPage = null)
}

fun AppViewModel.searchTelegram(query: String) {
    if (query == _ui.value.telegramPage?.query) return
    readTelegram(query, 600L)
}

fun AppViewModel.retryTelegram() = readTelegram(_ui.value.telegramPage?.query.orEmpty(), 0L)

private fun AppViewModel.readTelegram(query: String, waitMs: Long) {
    val client = telegram ?: return
    val page = _ui.value.telegramPage ?: return
    _ui.value = _ui.value.copy(telegramPage = page.copy(query = query, videos = emptyList(), hasMore = false, loading = true, error = ""))
    telegramPager = TelegramPager(client, page.chatId, query.trim())
    readTelegramPage(waitMs)
}

fun AppViewModel.loadMoreTelegram() {
    val page = _ui.value.telegramPage ?: return
    if (page.loading || !page.hasMore) return
    _ui.value = _ui.value.copy(telegramPage = page.copy(loading = true, error = ""))
    readTelegramPage(0L)
}

private fun AppViewModel.readTelegramPage(waitMs: Long) {
    val pager = telegramPager ?: return
    telegramJob?.cancel()
    telegramJob = viewModelScope.launch {
        delay(waitMs)
        val found = runCatching { pager.next() }
        ensureActive()
        val page = _ui.value.telegramPage ?: return@launch
        _ui.value = _ui.value.copy(
            telegramPage = page.copy(
                videos = page.videos + found.getOrDefault(emptyList()),
                loading = false,
                // After an error the viewer decides when to ask again
                hasMore = found.isSuccess && pager.hasMore,
                error = found.exceptionOrNull()?.let { describe(it) }.orEmpty()
            )
        )
    }
}

/** From the place where it was stopped, if it was started before. */
fun AppViewModel.playTelegram(video: TelegramVideo) =
    playVod(movieOf(video), startPositionMs = _ui.value.watchProgress[video.mediaKey]?.positionMs ?: 0L)

fun AppViewModel.openTelegramDetails(video: TelegramVideo) = openVodDetails(movieOf(video))

private fun AppViewModel.movieOf(video: TelegramVideo): VodItem {
    val movie = video.asMovie(telegram?.picturePath(video.pictureFile).orEmpty())
    return if (movie.name.isNotEmpty()) movie else movie.copy(name = tr("Video"))
}

fun AppViewModel.telegramAdOpened() {
    val page = _ui.value.telegramPage ?: return
    page.ad?.let { telegram?.adOpened(page.chatId, it.messageId) }
}
