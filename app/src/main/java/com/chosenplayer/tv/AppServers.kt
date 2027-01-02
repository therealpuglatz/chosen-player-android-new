package com.chosenplayer.tv

import android.os.SystemClock
import androidx.lifecycle.viewModelScope
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.player.FaultLog
import com.chosenplayer.tv.sources.*
import com.chosenplayer.tv.storage.SecretStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale

// ==================== SERVERS ====================

fun AppViewModel.openAddServer() {
    _ui.value = _ui.value.copy(editingServer = null, showServerDialog = true)
}

fun AppViewModel.openEditServer(profile: ServerProfile) {
    _ui.value = _ui.value.copy(editingServer = profile, showServerDialog = true)
}

fun AppViewModel.closeServerDialog() {
    _ui.value = _ui.value.copy(showServerDialog = false, editingServer = null)
}

fun AppViewModel.saveServer(
    existingId: String?,
    name: String,
    type: SourceType,
    url: String,
    username: String,
    passwordPlain: String,
    macPlain: String,
    customEpgUrl: String,
    customUserAgent: String = ""
) {
    try {
        var cleanUrl = url.trim().replace("\n", "").replace("\r", "")
        if (cleanUrl.isNotEmpty() && !cleanUrl.startsWith("http://", true) && !cleanUrl.startsWith("https://", true)) {
            cleanUrl = "http://$cleanUrl"
        }

        val current = _ui.value.servers.map { it.profile }.toMutableList()
        val prev = existingId?.let { id -> current.firstOrNull { it.id == id } }
        val profile = ServerProfile(
            id = prev?.id ?: ServerProfile().id,
            name = name.trim().ifEmpty { "My IPTV" },
            type = type,
            url = cleanUrl,
            username = username.trim(),
            protectedMac = if (macPlain.isNotBlank()) SecretStore.protect(macPlain.trim()) else (prev?.protectedMac ?: ""),
            protectedPassword = if (passwordPlain.isNotBlank()) SecretStore.protect(passwordPlain.trim()) else (prev?.protectedPassword ?: ""),
            customEpgUrl = customEpgUrl.trim(),
            epgOffsetMinutes = prev?.epgOffsetMinutes ?: 0,
            customUserAgent = customUserAgent.trim()
        )
        val idx = current.indexOfFirst { it.id == profile.id }
        if (idx >= 0) current[idx] = profile else current.add(profile)
        storage.saveServers(current)
        if (prev != null && (prev.type != type || prev.url != cleanUrl || prev.username != profile.username || macPlain.isNotBlank())) forgetPast(profile.id)

        val updatedStates = _ui.value.servers.toMutableList()
        val sIdx = updatedStates.indexOfFirst { it.profile.id == profile.id }
        if (sIdx >= 0) updatedStates[sIdx] = updatedStates[sIdx].copy(profile = profile)
        else updatedStates.add(RuntimeServerState(profile = profile, statusText = "Offline"))

        _ui.value = _ui.value.copy(
            servers = updatedStates,
            activeServerId = profile.id,
            showServerDialog = false,
            editingServer = null
        )
        connectServer(profile.id, autoOpenLastChannel = true)
    } catch (t: Throwable) {
        _ui.value = _ui.value.copy(
            showServerDialog = false,
            statusBanner = "${tr("The server could not be saved")}: ${describe(t)}"
        )
    }
}

fun AppViewModel.deleteServer(serverId: String) {
    providers.remove(serverId)
    epgEngine.removeServerGuide(serverId)
    forgetPast(serverId)
    if (_ui.value.nowPlaying?.serverId == serverId) stopPlayback()
    val remaining = _ui.value.servers.filterNot { it.profile.id == serverId }
    storage.saveServers(remaining.map { it.profile })
    val cur = storage.loadSettings()
    if (cur.lastServerId == serverId) {
        storage.saveSettings(cur.copy(lastServerId = ""))
    }
    _ui.value = _ui.value.copy(
        servers = remaining,
        activeServerId = if (_ui.value.activeServerId == serverId) remaining.firstOrNull()?.profile?.id else _ui.value.activeServerId
    )
}

fun AppViewModel.disconnectServer(serverId: String) {
    providers.remove(serverId)
    epgEngine.removeServerGuide(serverId)
    if (_ui.value.nowPlaying?.serverId == serverId) stopPlayback()
    updateServerState(serverId) {
        it.copy(
            connected = false,
            busy = false,
            statusText = "Offline",
            liveCategories = emptyList(),
            liveChannels = emptyList(),
            radioCategories = emptyList(),
            radioChannels = emptyList(),
            vodCategories = emptyList(),
            seriesCategories = emptyList()
        )
    }

    val curSettings = storage.loadSettings()
    val anotherOnline = _ui.value.servers.firstOrNull { it.connected && it.profile.id != serverId }?.profile?.id ?: ""
    if (curSettings.lastServerId == serverId || anotherOnline.isEmpty()) {
        storage.saveSettings(curSettings.copy(lastServerId = anotherOnline))
    }

    _ui.value = _ui.value.copy(
        selectedChannel = if (_ui.value.selectedChannel?.serverId == serverId) null else _ui.value.selectedChannel,
        vodItems = if (_ui.value.activeServerId == serverId) emptyList() else _ui.value.vodItems,
        seriesItems = if (_ui.value.activeServerId == serverId) emptyList() else _ui.value.seriesItems,
        statusBanner = tr("Offline")
    )
}

fun AppViewModel.connectAllServers() {
    var first = true
    _ui.value.servers.forEach { st ->
        if (!st.connected && !st.busy) {
            connectServer(st.profile.id, autoOpenLastChannel = first)
            first = false
        }
    }
}

internal fun AppViewModel.inferConnectProgress(msg: String): Float {
    val m = msg.lowercase(Locale.ROOT)
    return when {
        m.contains("handshake") || m.contains("authenticating") || m.contains("downloading") -> 0.22f
        m.contains("profile") -> 0.38f
        m.contains("genre") || m.contains("categor") -> 0.55f
        m.contains("channel") || m.contains("parsing") -> 0.78f
        else -> 0.30f
    }
}

fun AppViewModel.connectServer(serverId: String, autoOpenLastChannel: Boolean = true, retries: Int = 0) {
    val st = _ui.value.servers.firstOrNull { it.profile.id == serverId } ?: return
    if (st.busy) return
    val p = st.profile
    val secret = when (p.type) {
        SourceType.STALKER -> p.protectedMac
        SourceType.XTREAM -> p.protectedPassword
        SourceType.M3U -> ""
    }
    if (SecretStore.isUnreadable(secret)) {
        val text = Loc.t("The saved password or MAC cannot be read on this device. Edit the server and type it again.", _ui.value.language)
        updateServerState(serverId) { it.copy(statusText = text) }
        _ui.value = _ui.value.copy(autoConnectingOnStartup = false, statusBanner = "${p.name}: $text")
        return
    }
    updateServerState(serverId) { it.copy(busy = true, connectProgress = 0.10f, statusText = "Connecting...") }
    _ui.value = _ui.value.copy(statusBanner = "${p.name}: ${tr("Connecting...")}")

    viewModelScope.launch {
        try {
            val recipe = synchronized(recipeSaveLock) { serverRecipes[p.id] }
            val provider = createProvider(p, recipe) { rec ->
                synchronized(recipeSaveLock) {
                    serverRecipes[p.id] = rec
                    storage.saveServerRecipes(serverRecipes.toMap())
                }
            }
            provider.connect { msg ->
                val pct = inferConnectProgress(msg)
                updateServerState(serverId) { it.copy(connectProgress = maxOf(it.connectProgress, pct), statusText = tr(msg)) }
                _ui.value = _ui.value.copy(statusBanner = "${p.name}: ${tr(msg)}")
            }

            updateServerState(serverId) { it.copy(connectProgress = 0.86f, statusText = "Finalizing channel list...") }
            val liveCats = provider.getCategories("live")
            val liveChs = provider.getLiveChannels("*")

            followRenamedChannels(serverId, provider.renamedChannelIds)
            providers[serverId] = provider
            updateServerState(serverId) {
                it.copy(
                    connected = true,
                    busy = false,
                    connectProgress = 1.0f,
                    statusText = "${tr("Online")} (${liveChs.size})",
                    expiryText = provider.expiryText,
                    liveCategories = liveCats,
                    liveChannels = liveChs
                )
            }

            FaultLog.add("connected (${p.type}): ${liveChs.size} channels, ${liveChs.count { it.hasArchive }} with an archive, ${provider.providerEpgUrls.size} guides, ${memoryText()}")
            FaultLog.save()

            val curSettings = storage.loadSettings()
            storage.saveSettings(curSettings.copy(lastServerId = serverId))

            val savedCatId = curSettings.lastCategoryByServer[serverId]
                ?.takeIf { cid -> cid == "*" || cid == FAVORITES_CATEGORY && _ui.value.favorites.isNotEmpty() || liveCats.any { it.id == cid } }
                ?: "*"
            val savedChId = curSettings.lastChannelByServer[serverId]
            val lastCh = savedChId?.let { id -> liveChs.firstOrNull { it.id == id } }

            _ui.value = _ui.value.copy(
                activeServerId = serverId,
                selectedCategoryId = savedCatId,
                selectedRadioCategoryId = "*",
                liveSearchQuery = "",
                liveSearchEpgHits = emptyMap(),
                liveSearchingEpg = false,
                selectedChannel = lastCh ?: liveChs.firstOrNull(),
                vodCategoryId = "*",
                vodSearchQuery = "",
                vodItems = emptyList(),
                vodSuggestions = emptyList(),
                seriesCategoryId = "*",
                seriesSearchQuery = "",
                seriesItems = emptyList(),
                seriesSuggestions = emptyList(),
                autoConnectingOnStartup = false,
                statusBanner = "${p.name}: ${tr("Channels")}: ${liveChs.size}"
            )

            if (autoOpenLastChannel && liveChs.isNotEmpty()) {
                _ui.value = _ui.value.copy(section = MainSection.LIVE_TV)
                val archiveCh = archiveChannelToResume(serverId, liveChs)
                val targetCh = archiveCh ?: lastCh ?: liveChs.first()
                val wantFullscreen = lastCh != null
                val recording = recorder.active.value
                if (needsPin(targetCh)) {
                    // Nobody asked for it now, so the app does not open with a question
                    selectChannel(targetCh)
                } else if (recording.isRecording && recording.channelKey.startsWith("$serverId|") && !player.isBeingRecorded) {
                    // A second connection could cut the recording, so watching starts only when the viewer asks for it
                    selectChannel(targetCh)
                    showBanner("Recording...", recording.channelName)
                } else {
                    val open = {
                        FaultLog.add("opens by itself: ${if (archiveCh != null) "the program from the archive" else "the last channel"}")
                        FaultLog.save()
                        if (archiveCh != null) {
                            playCatchupProgram(archiveCh, archivePlace.program, archivePlace.positionMs)
                        } else {
                            if (!wantFullscreen) selectChannel(targetCh)
                            playChannel(targetCh, goFullscreen = wantFullscreen)
                        }
                    }
                    if (_ui.value.showSplash) openAfterSplash = open else open()
                }
            }

            // Load VOD categories, Series categories, Radio stations & Bulk Provider EPG asynchronously in background
            // so adding/connecting a server completes 3x-5x faster without ever feeling frozen!
            viewModelScope.launch {
                val vodCats = runCatching { provider.getCategories("vod") }.getOrDefault(emptyList())
                val seriesCats = runCatching { provider.getCategories("series") }.getOrDefault(emptyList())
                if (providers[serverId] === provider) {
                    updateServerState(serverId) {
                        it.copy(
                            vodCategories = if (vodCats.isNotEmpty()) vodCats else it.vodCategories,
                            seriesCategories = if (seriesCats.isNotEmpty()) seriesCats else it.seriesCategories
                        )
                    }
                }
                val radioChs = runCatching { provider.getRadioChannels() }.getOrDefault(emptyList())
                if (radioChs.isNotEmpty() && providers[serverId] === provider) {
                    val radioCats = radioChs
                        .map { it.categoryName.ifBlank { it.countryHint.ifBlank { "Radio" } } }
                        .distinct()
                        .sorted()
                        .map { CategoryInfo(id = it, name = it, mediaType = "radio") }
                    updateServerState(serverId) {
                        it.copy(radioCategories = radioCats, radioChannels = radioChs)
                    }
                }
            }

            viewModelScope.launch {
                loadPast(serverId, liveChs)

                if (_ui.value.appSettings.autoSyncEpg && providers[serverId] === provider) {
                    launch {
                        // The picture first: a big guide takes the whole line
                        delay(3_000L)
                        if (providers[serverId] !== provider) return@launch
                        val typed = p.customEpgUrl.trim()
                        epgEngine.setServerGuide(serverId, if (typed.isNotEmpty()) listOf(typed) else provider.providerEpgUrls, liveChs)
                        FaultLog.add("the guide of the server is ready: ${memoryText()}")
                        FaultLog.save()
                        retriggerLiveEpgSearchIfActive()
                    }
                }

                // Written before and after, because a big answer is what may fill the memory
                FaultLog.add("asking for the guide of all the channels: ${memoryText()}")
                FaultLog.save()
                val bulk = runCatching { provider.fetchBulkProviderEpg() }.getOrDefault(emptyMap())
                FaultLog.add("the server told ${bulk.values.sumOf { it.size }} programs of ${bulk.size} channels: ${memoryText()}")
                FaultLog.save()
                if (bulk.isNotEmpty() && providers[serverId] === provider) {
                    epgEngine.setBulkProviderPrograms(serverId, bulk)
                    _ui.value = _ui.value.copy(epgRevision = _ui.value.epgRevision + 1)
                    retriggerLiveEpgSearchIfActive()
                }

                delay(15_000L)
                if (providers[serverId] === provider) {
                    withContext(Dispatchers.Default) { epgEngine.prepareSearch(serverId, liveChs) }
                    readPast(serverId, searching = false)
                }
            }
        } catch (t: Throwable) {
            if (retries > 0 && t is IOException) {
                delay(5_000L)
                updateServerState(serverId) { it.copy(busy = false) }
                connectServer(serverId, autoOpenLastChannel, retries - 1)
                return@launch
            }
            updateServerState(serverId) {
                it.copy(connected = false, busy = false, connectProgress = 0f, statusText = "${tr("Error")}: ${describe(t)}")
            }
            _ui.value = _ui.value.copy(
                autoConnectingOnStartup = false,
                statusBanner = "${p.name}: ${describe(t)}"
            )
        }
    }
}

/** Moves everything that was saved for the channels of a list to the ids they have now. */
internal fun AppViewModel.followRenamedChannels(serverId: String, renamed: Map<String, String>) {
    if (renamed.isEmpty()) return
    val byKey = renamed.entries.associate { (old, new) -> "$serverId|$old" to "$serverId|$new" }
    fun moved(key: String) = byKey[key] ?: key
    fun <T> ifChanged(old: T, new: T, save: (T) -> Unit): T = new.also { if (new != old) save(new) }

    val st = _ui.value
    val saved = storage.loadSettings()
    val settings = ifChanged(
        saved,
        saved.copy(
            recentChannelKeys = saved.recentChannelKeys.map(::moved),
            lockedChannels = saved.lockedChannels.map(::moved).toSet(),
            lastChannelByServer = saved.lastChannelByServer.mapValues { (srv, id) -> if (srv == serverId) renamed[id] ?: id else id }
        )
    ) { storage.saveSettings(it) }
    epgEngine.renameOverrides(byKey)
    recordings.renameChannels(::moved)
    _ui.value = st.copy(
        appSettings = settings,
        recentChannelKeys = settings.recentChannelKeys,
        favorites = ifChanged(st.favorites, st.favorites.map(::moved).toSet()) { storage.saveFavorites(it) },
        hiddenChannels = ifChanged(st.hiddenChannels, st.hiddenChannels.map(::moved).toSet()) { storage.saveHiddenChannels(it) },
        customGroups = ifChanged(st.customGroups, st.customGroups.map { it.copy(channelKeys = it.channelKeys.map(::moved)) }) {
            storage.saveCustomGroups(it)
        },
        reminders = ifChanged(
            st.reminders,
            st.reminders.map { it.copy(channelKey = moved(it.channelKey), channelId = moved(it.channelKey).substringAfter('|')) }
        ) { storage.saveReminders(it) }
    )
}

internal fun AppViewModel.updateServerState(serverId: String, transform: (RuntimeServerState) -> RuntimeServerState) {
    val list = _ui.value.servers.map { if (it.profile.id == serverId) transform(it) else it }
    _ui.value = _ui.value.copy(servers = list)
}

// Always returns a serverId that is ACTUALLY connected and present in providers!
internal fun AppViewModel.resolveConnectedServerId(): String? {
    val cur = _ui.value.activeServerId
    if (cur != null && providers.containsKey(cur) && _ui.value.servers.any { it.profile.id == cur && it.connected }) {
        return cur
    }
    return _ui.value.servers.firstOrNull { it.connected && providers.containsKey(it.profile.id) }?.profile?.id
}

/** How many connections of the subscription are taken now. Only some servers tell. */
internal fun AppViewModel.refreshAccount(serverId: String) {
    val provider = providers[serverId] ?: return
    val now = SystemClock.elapsedRealtime()
    if (now - (accountAskedAtMs[serverId] ?: -ACCOUNT_AGE_MS) < ACCOUNT_AGE_MS) return
    accountAskedAtMs[serverId] = now
    viewModelScope.launch {
        val account = runCatching { provider.readAccount() }.getOrNull() ?: return@launch
        updateServerState(serverId) { it.copy(account = account) }
    }
}

private const val ACCOUNT_AGE_MS = 4_000L
