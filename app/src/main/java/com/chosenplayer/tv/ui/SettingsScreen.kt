package com.chosenplayer.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chosenplayer.tv.*
import com.chosenplayer.tv.BuildConfig
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.player.ScreenRate
import com.chosenplayer.tv.ui.components.TvActionButton
import com.chosenplayer.tv.ui.components.TvFocusCard
import com.chosenplayer.tv.ui.theme.*

// ==================== 9. SETTINGS, EPG SYNC & APK AUTO-UPDATER ====================

private enum class SettingsPage(val title: String, val icon: ImageVector) {
    SERVERS("Servers", Icons.Default.Dns),
    DISPLAY("Display", Icons.Default.Palette),
    PLAYBACK("Playback", Icons.Default.PlayCircle),
    GUIDE("Guide", Icons.Default.CalendarMonth),
    LOCK("Parental Controls", Icons.Default.Lock),
    BACKUP("Backup & Restore", Icons.Default.Backup),
    SYSTEM("System", Icons.Default.Tune),
    HELP("Updates & Help", Icons.Default.SystemUpdate)
}

@Composable
internal fun SettingsWorkspace(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    val screenFocus = LocalScreenFocus.current
    var chosen by rememberSaveable { mutableStateOf(if (state.servers.isEmpty()) SettingsPage.SERVERS else SettingsPage.DISPLAY) }
    // The servers can be opened without the PIN of the settings, and only they
    val page = if (state.section == MainSection.SERVERS) SettingsPage.SERVERS else chosen
    fun open(next: SettingsPage) {
        chosen = next
        if (state.section == MainSection.SERVERS && next != SettingsPage.SERVERS) vm.setSection(MainSection.SETTINGS)
    }

    Row(modifier = Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(
            modifier = Modifier
                .enterFromSideAt { screenFocus?.requester("page_$page") }
                .focusGroup()
                .width(204.dp)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState())
                .padding(4.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            SettingsPage.entries.forEach { entry ->
                TvFocusCard(
                    onClick = { open(entry) },
                    // Moving over the list must not ask for a PIN
                    onFocused = { if (state.section != MainSection.SERVERS || !vm.isSectionLocked(MainSection.SETTINGS)) open(entry) },
                    selected = entry == page,
                    focusedScale = 1.02f,
                    modifier = Modifier
                        .fillMaxWidth()
                        .staysInList(first = entry.ordinal == 0, last = entry.ordinal == SettingsPage.entries.lastIndex)
                        .focusSpot("page_$entry", start = entry == page && state.servers.isNotEmpty())
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(entry.icon, contentDescription = null, tint = RoyalGold, modifier = Modifier.size(19.dp))
                        Text(Loc.t(entry.title, lang), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if (page == SettingsPage.SERVERS) {
            Box(modifier = Modifier.weight(1f)) { ServersWorkspace(vm, state) }
        } else key(page) {
            Column(
                modifier = Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(horizontal = 4.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                when (page) {
                    SettingsPage.SERVERS -> Unit
                    SettingsPage.DISPLAY -> DisplayPage(vm, state)
                    SettingsPage.PLAYBACK -> PlaybackPage(vm, state)
                    SettingsPage.GUIDE -> GuidePage(vm, state)
                    SettingsPage.LOCK -> LockPage(vm, state)
                    SettingsPage.BACKUP -> BackupPage(vm, state)
                    SettingsPage.SYSTEM -> SystemPage(vm, state)
                    SettingsPage.HELP -> HelpPage(vm, state)
                }
            }
        }
    }
}

@Composable
private fun DisplayPage(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    SettingsCard(title = Loc.t("Themes", lang)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(AppThemePreset.entries, key = { idx, p -> "${idx}_${p.id}" }) { _, preset ->
                val isSel = preset.id.equals(state.themeId, ignoreCase = true)
                TvActionButton(
                    text = preset.displayTitle(lang),
                    icon = Icons.Default.Palette,
                    accentColor = if (isSel) RoyalGold else NavySurface,
                    contentColor = if (isSel) NavyDeep else Color.White,
                    onClick = { vm.setTheme(preset.id) }
                )
            }
        }
    }

    SettingsCard(title = Loc.t("Language", lang)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TvActionButton(
                text = "English",
                icon = Icons.Default.Language,
                accentColor = if (lang == "en") RoyalGold else NavySurface,
                contentColor = if (lang == "en") NavyDeep else Color.White,
                onClick = { vm.setLanguage("en") }
            )
            TvActionButton(
                text = "עברית",
                icon = Icons.Default.Language,
                accentColor = if (lang == "he") RoyalGold else NavySurface,
                contentColor = if (lang == "he") NavyDeep else Color.White,
                onClick = { vm.setLanguage("he") }
            )
        }
    }

    SettingsCard(title = Loc.t("Text Size", lang)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf(false to "Normal", true to "Large").forEach { (large, name) ->
                val chosen = state.appSettings.largeText == large
                TvActionButton(
                    text = Loc.t(name, lang),
                    accentColor = if (chosen) RoyalGold else NavySurface,
                    contentColor = if (chosen) NavyDeep else Color.White,
                    onClick = { vm.updatePlayerSettings { it.copy(largeText = large) } }
                )
            }
        }
    }

    SettingsCard(title = Loc.t("Menu", lang)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf(false to "Opens When Needed", true to "Always Open").forEach { (pinned, name) ->
                ChoiceButton(Loc.t(name, lang), state.sidebarPinned == pinned) { if (state.sidebarPinned != pinned) vm.toggleSidebarPinned() }
            }
        }
    }

    SettingsCard(title = Loc.t("Live TV Screen", lang)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf(true to "Channels with Hours", false to "Channel List").forEach { (hours, name) ->
                ChoiceButton(Loc.t(name, lang), state.liveWideEpgMode == hours) { if (state.liveWideEpgMode != hours) vm.toggleLiveWideEpgMode() }
            }
        }
    }
}

@Composable
private fun PlaybackPage(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    SettingsCard(
        title = Loc.t("Sleep Timer", lang) + if (state.sleepTimerRemainingMin > 0) " · ${state.sleepTimerRemainingMin} ${Loc.t("min", lang)}" else ""
    ) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val options = listOf(0, 15, 30, 45, 60, 90, 120)
            itemsIndexed(options, key = { _, m -> "st_$m" }) { _, mins ->
                val isSel = (mins == 0 && state.sleepTimerRemainingMin == 0) ||
                    (mins > 0 && state.sleepTimerRemainingMin in (mins - 5)..mins)
                TvActionButton(
                    text = if (mins == 0) Loc.t("Off", lang) else "$mins ${Loc.t("min", lang)}",
                    accentColor = if (isSel) RoyalGold else NavySurface,
                    contentColor = if (isSel) NavyDeep else Color.White,
                    onClick = { vm.setSleepTimerMinutes(mins) }
                )
            }
        }
    }

    SettingsCard(title = Loc.t("Player Settings", lang)) {
        val s = state.appSettings
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${Loc.t("Buffer Size", lang)}:", color = TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            listOf("small" to Loc.t("Small", lang), "medium" to Loc.t("Medium", lang), "large" to Loc.t("Large", lang)).forEach { (id, lbl) ->
                TvActionButton(
                    text = lbl,
                    accentColor = if (s.bufferSize == id) TurqAccent else NavySurface,
                    onClick = { vm.updatePlayerSettings { it.copy(bufferSize = id) } }
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${Loc.t("Decoder", lang)}:", color = TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            listOf("hardware" to Loc.t("Hardware", lang), "software" to Loc.t("Software", lang)).forEach { (id, lbl) ->
                TvActionButton(
                    text = lbl,
                    accentColor = if (s.decoderMode == id) TurqAccent else NavySurface,
                    onClick = { vm.updatePlayerSettings { it.copy(decoderMode = id) } }
                )
            }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item(key = "ps_afr") {
                TvActionButton(
                    text = (if (s.enableAfr) "✓ " else "") + Loc.t("Auto Frame Rate (AFR)", lang),
                    accentColor = if (s.enableAfr) TurqAccent else NavySurface,
                    onClick = { vm.updatePlayerSettings { it.copy(enableAfr = !it.enableAfr) } }
                )
            }
            item(key = "ps_tun") {
                TvActionButton(
                    text = (if (s.enableTunneling) "✓ " else "") + Loc.t("Tunneling", lang),
                    accentColor = if (s.enableTunneling) TurqAccent else NavySurface,
                    onClick = { vm.updatePlayerSettings { it.copy(enableTunneling = !it.enableTunneling) } }
                )
            }
        }
        if (s.enableAfr) {
            val context = LocalContext.current
            Text(Loc.t(remember { ScreenRate.note(context) }, lang), color = TextMuted, fontSize = 12.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${Loc.t("Audio Offset", lang)}: ${s.audioOffsetMs} ms", color = TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            TvActionButton(text = "\u200E-50ms", accentColor = NavySurface, onClick = { vm.updatePlayerSettings { it.copy(audioOffsetMs = (it.audioOffsetMs - 50).coerceAtLeast(-2000)) } })
            TvActionButton(text = "0ms", accentColor = NavySurface, onClick = { vm.updatePlayerSettings { it.copy(audioOffsetMs = 0) } })
            TvActionButton(text = "\u200E+50ms", accentColor = NavySurface, onClick = { vm.updatePlayerSettings { it.copy(audioOffsetMs = (it.audioOffsetMs + 50).coerceAtMost(2000)) } })
        }
    }

    SettingsCard(title = Loc.t("Remote Control Mapping", lang)) {
        val s = state.appSettings
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${Loc.t("Right Button (Fullscreen)", lang)}:", color = TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            listOf(
                "previous_channel" to Loc.t("Previous Channel", lang),
                "epg_info" to Loc.t("EPG Info Banner", lang),
                "pip" to Loc.t("PiP", lang)
            ).forEach { (id, lbl) ->
                TvActionButton(
                    text = lbl,
                    accentColor = if (s.remoteRightAction == id) RoyalGold else NavySurface,
                    contentColor = if (s.remoteRightAction == id) NavyDeep else Color.White,
                    onClick = { vm.updatePlayerSettings { it.copy(remoteRightAction = id) } }
                )
            }
        }
    }
}

@Composable
private fun GuidePage(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    SettingsCard(title = Loc.t("EPG Sync", lang)) {
        Text(state.epgStatus, color = TurqBright, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TvActionButton(
                text = Loc.t("Sync EPG Now", lang),
                icon = Icons.Default.Sync,
                accentColor = TurqAccent,
                onClick = { vm.syncEpg(force = true) }
            )
            val activeSrv = state.servers.firstOrNull { it.profile.id == state.activeServerId }
            if (activeSrv != null) {
                Text("${Loc.t("EPG Offset", lang)}: ${activeSrv.profile.epgOffsetMinutes}m", color = TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                TvActionButton(text = "\u200E-30m", accentColor = NavySurface, onClick = { vm.adjustServerEpgOffset(activeSrv.profile.id, -30) })
                TvActionButton(text = "\u200E+30m", accentColor = NavySurface, onClick = { vm.adjustServerEpgOffset(activeSrv.profile.id, +30) })
            }
        }
        var customXmlUrl by remember { mutableStateOf("") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = customXmlUrl,
                onValueChange = { customXmlUrl = it },
                placeholder = { Text(Loc.t("Add Custom XMLTV URL", lang), color = TextMuted, fontSize = 13.sp) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = RoyalGold,
                    unfocusedBorderColor = NavyBorder,
                    focusedTextColor = Color.White,
                    unfocusedTextColor = TextPrimary
                ),
                modifier = Modifier.weight(1f)
            )
            TvActionButton(
                text = Loc.t("Add", lang),
                accentColor = RoyalGold,
                contentColor = NavyDeep,
                enabled = customXmlUrl.trim().startsWith("http", ignoreCase = true),
                onClick = {
                    vm.addCustomXmltvUrl(customXmlUrl)
                    customXmlUrl = ""
                }
            )
        }
        state.appSettings.customXmltvUrls.forEach { url ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    url,
                    color = TextSecondary,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                TvActionButton(
                    text = Loc.t("Remove", lang),
                    accentColor = NavySurface,
                    onClick = { vm.removeCustomXmltvUrl(url) }
                )
            }
        }
    }
}

@Composable
private fun LockPage(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    SettingsCard(title = Loc.t("Parental Controls", lang)) {
        val s = state.appSettings
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TvActionButton(
                text = if (s.parentalPin.isEmpty()) Loc.t("Set PIN", lang) else "${Loc.t("Set PIN", lang)} (✓)",
                icon = Icons.Default.Lock,
                accentColor = if (s.parentalPin.isNotEmpty()) TurqAccent else NavySurface,
                onClick = { vm.openSetPinDialog() }
            )
            if (s.parentalPin.isNotEmpty()) {
                TvActionButton(
                    text = (if (s.parentalLockVod) "✓ " else "") + Loc.t("Lock VOD & Series", lang),
                    accentColor = if (s.parentalLockVod) RoyalGold else NavySurface,
                    contentColor = if (s.parentalLockVod) NavyDeep else Color.White,
                    onClick = { vm.toggleLockVod() }
                )
                TvActionButton(
                    text = (if (s.parentalLockSettings) "✓ " else "") + Loc.t("Lock Settings", lang),
                    accentColor = if (s.parentalLockSettings) RoyalGold else NavySurface,
                    contentColor = if (s.parentalLockSettings) NavyDeep else Color.White,
                    onClick = { vm.toggleLockSettings() }
                )
                if (state.parentalUnlocked) {
                    TvActionButton(
                        text = Loc.t("Lock Now", lang),
                        accentColor = TurqAccent,
                        onClick = { vm.lockNow() }
                    )
                }
                TvActionButton(
                    text = Loc.t("Clear PIN", lang),
                    accentColor = DangerRed.copy(alpha = 0.8f),
                    onClick = { vm.clearParentalPin() }
                )
            }
        }
        Text(
            Loc.t("Single channels are locked from the long-press menu, and groups in Manage Groups", lang),
            color = TextMuted,
            fontSize = 13.sp
        )
    }
}

@Composable
private fun BackupPage(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    SettingsCard(title = Loc.t("Backup & Restore", lang)) {
        val backupState by vm.backup.state.collectAsState()
        if (backupState.message.isNotBlank()) {
            Text(
                "${Loc.t(backupState.message, lang)} ${backupState.detail}".trim(),
                color = RoyalGoldLight,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TvActionButton(
                text = Loc.t("Create Backup", lang),
                icon = Icons.Default.Backup,
                accentColor = RoyalGold,
                contentColor = NavyDeep,
                onClick = { vm.backup.startCreate() }
            )
            TvActionButton(
                text = Loc.t("Restore Backup", lang),
                icon = Icons.Default.Restore,
                accentColor = TurqAccent,
                onClick = { vm.backup.startRestore() }
            )
        }
    }
}

@Composable
private fun SystemPage(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    SettingsCard(title = Loc.t("Startup", lang)) {
        val s = state.appSettings
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TvActionButton(
                text = (if (s.autoStartOnBoot) "✓ " else "") + Loc.t("Auto-start on Boot", lang),
                accentColor = if (s.autoStartOnBoot) TurqAccent else NavySurface,
                onClick = { vm.toggleAutoStartOnBoot() }
            )
            if (s.autoStartOnBoot && !vm.canStartOnBoot()) {
                TvActionButton(
                    text = Loc.t("Needs approval in the TV settings", lang),
                    accentColor = DangerRed.copy(alpha = 0.8f),
                    onClick = { vm.askToStartOnBoot() }
                )
            }
        }
    }

    SettingsCard(title = Loc.t("Recording Folder", lang)) {
        val s = state.appSettings
        var recPathInput by remember(s.recordingFolderPath) { mutableStateOf(s.recordingFolderPath) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = recPathInput,
                onValueChange = { recPathInput = it },
                placeholder = { Text(Loc.t("Default Storage", lang) + " (/storage/...)", color = TextMuted, fontSize = 13.sp) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = RoyalGold,
                    unfocusedBorderColor = NavyBorder,
                    focusedTextColor = Color.White,
                    unfocusedTextColor = TextPrimary
                ),
                modifier = Modifier.weight(1f)
            )
            TvActionButton(
                text = Loc.t("Save", lang),
                accentColor = TurqAccent,
                onClick = { vm.setRecordingFolderPath(recPathInput) }
            )
        }
    }
}

@Composable
private fun HelpPage(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    SettingsCard(title = "${Loc.t("Check for Updates", lang)} · v${BuildConfig.VERSION_NAME}") {
        if (state.updateMessage.isNotBlank()) {
            Text(state.updateMessage, color = RoyalGoldLight, fontSize = 13.sp)
        }
        if (state.updateDownloadPct != null) {
            LinearProgressIndicator(
                progress = { (state.updateDownloadPct / 100f).coerceIn(0f, 1f) },
                color = RoyalGold,
                trackColor = NavyDeep,
                modifier = Modifier.fillMaxWidth().height(8.dp)
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TvActionButton(
                text = if (state.updateChecking) Loc.t("Checking for updates...", lang) else Loc.t("Check for Updates", lang),
                icon = Icons.Default.SystemUpdate,
                accentColor = NavySurface,
                enabled = !state.updateChecking && state.updateDownloadPct == null,
                onClick = { vm.checkForUpdates(silent = false) }
            )
            if (state.updateInfo?.hasUpdate == true) {
                TvActionButton(
                    text = "${Loc.t("Download & Install APK", lang)} (v${state.updateInfo.version})",
                    icon = Icons.Default.CheckCircle,
                    accentColor = RoyalGold,
                    contentColor = NavyDeep,
                    enabled = state.updateDownloadPct == null,
                    onClick = { vm.downloadAndInstallApkUpdate() }
                )
            }
        }
    }

    SettingsCard(title = Loc.t("Fault Report", lang)) {
        Text(Loc.t("Something does not play? Open it once more, wait for the message, and then send the report from here.", lang), color = TextSecondary, fontSize = 13.sp, lineHeight = 20.sp)
        TvActionButton(
            text = Loc.t("Send Report", lang),
            icon = Icons.Default.BugReport,
            accentColor = TurqAccent,
            onClick = { vm.openFaultReport() }
        )
    }

    SettingsCard(title = Loc.t("Android TV Remote", lang)) {
        Text(Loc.t("Arrows move, OK selects, a long press on OK opens recording and archive. In full screen Up and Down change the channel, the arrow to the side of the list opens the channels, and Back closes. In a movie Left and Right move 15 seconds.", lang), color = TextSecondary, fontSize = 13.sp, lineHeight = 20.sp)
    }
}

@Composable
private fun ChoiceButton(text: String, chosen: Boolean, onClick: () -> Unit) {
    TvActionButton(
        text = text,
        accentColor = if (chosen) RoyalGold else NavySurface,
        contentColor = if (chosen) NavyDeep else Color.White,
        onClick = onClick
    )
}

@Composable
private fun SettingsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(NavyPanel, RoundedCornerShape(14.dp))
            .border(1.dp, NavyBorder.copy(alpha = 0.85f), RoundedCornerShape(14.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
        content()
    }
}
