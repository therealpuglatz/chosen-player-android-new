package com.chosenplayer.tv.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chosenplayer.tv.AppUiState
import com.chosenplayer.tv.BuildConfig
import com.chosenplayer.tv.MainSection
import com.chosenplayer.tv.R
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.player.ActiveRecordingState
import com.chosenplayer.tv.ui.components.TvActionButton
import com.chosenplayer.tv.ui.components.TvNavRailButton
import com.chosenplayer.tv.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

@Composable
internal fun NavigationSidebar(
    state: AppUiState,
    recordingsCount: Int,
    isRecording: Boolean,
    compact: Boolean,
    expanded: Boolean,
    onFocusStateChanged: (Boolean) -> Unit,
    onTogglePin: () -> Unit,
    onSelectSection: (MainSection) -> Unit
) {
    val lang = state.language
    val onlineCount = state.servers.count { it.connected }
    val activeSrv = state.servers.firstOrNull { it.profile.id == state.activeServerId && it.connected }
        ?: state.servers.firstOrNull { it.connected }
    val radioCount = activeSrv?.radioChannels?.size ?: 0
    val updateBadge = if (state.updateInfo?.hasUpdate == true) "NEW" else null

    var clockText by remember { mutableStateOf(SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())) }
    LaunchedEffect(Unit) {
        val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        while (true) {
            clockText = fmt.format(Date())
            delay(15_000)
        }
    }

    val selectedItem = remember { FocusRequester() }
    val isCollapsed = !expanded
    val targetWidth = when {
        isCollapsed -> 64.dp
        compact -> 162.dp
        else -> 212.dp
    }
    val animWidth by animateDpAsState(targetValue = targetWidth, label = "sidebarWidth")

    Column(
        modifier = Modifier
            .width(animWidth)
            .fillMaxHeight()
            .background(NavyDeep)
            .border(1.dp, NavyBorder.copy(alpha = 0.75f))
            .onFocusChanged { onFocusStateChanged(it.hasFocus) }
            .enterFromSideAt { selectedItem }
            .focusGroup()
            .padding(horizontal = if (isCollapsed) 6.dp else 10.dp, vertical = 10.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        if (isCollapsed) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Image(
                    painter = painterResource(id = R.drawable.chosen_logo),
                    contentDescription = "Chosen Player",
                    modifier = Modifier.size(30.dp)
                )
                Text(
                    text = clockText,
                    color = TextMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.chosen_logo),
                        contentDescription = "Chosen Player",
                        modifier = Modifier.size(32.dp)
                    )
                    Column {
                        Text(
                            text = "CHOSEN",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Black,
                            letterSpacing = 0.8.sp
                        )
                        Text(
                            text = "v${BuildConfig.VERSION_NAME}",
                            color = RoyalGold,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Text(
                    text = clockText,
                    color = TextSecondary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        val archiveCount = activeSrv?.liveChannels?.count { it.hasArchive && it.uniqueKey !in state.hiddenChannels } ?: 0
        val item: @Composable (MainSection, String, ImageVector, String?) -> Unit = { section, label, icon, badge ->
            val selected = state.section == section
            TvNavRailButton(
                label = Loc.t(label, lang),
                icon = icon,
                selected = selected,
                badge = badge,
                collapsed = isCollapsed,
                modifier = if (selected) Modifier.focusRequester(selectedItem) else Modifier,
                onClick = { onSelectSection(section) }
            )
        }
        fun count(n: Int) = n.takeIf { it > 0 }?.toString()

        item(MainSection.HOME, "Home", Icons.Default.Home, null)
        item(MainSection.SEARCH, "Search", Icons.Default.Search, null)
        item(MainSection.LIVE_TV, "Live TV", Icons.Default.LiveTv, null)
        item(MainSection.EPG_GRID, "EPG Guide", Icons.Default.CalendarMonth, null)
        item(MainSection.LIVE_SPORTS, "Live Sports", Icons.Default.SportsSoccer, null)
        item(MainSection.ARCHIVE, "Archive", Icons.Default.Replay, count(archiveCount))
        item(MainSection.VOD, "VOD", Icons.Default.Movie, null)
        item(MainSection.SERIES, "Series", Icons.Default.Tv, null)
        item(MainSection.RADIO, "Radio", Icons.Default.Radio, count(radioCount))
        item(MainSection.FAVORITES, "Favorites", Icons.Default.Star, count(state.favorites.size))
        item(MainSection.HISTORY, "History", Icons.Default.History, count(state.recentChannelKeys.size))
        item(MainSection.RECORDINGS, "Recordings", Icons.Default.FiberManualRecord, if (isRecording) "REC" else count(recordingsCount))
        item(MainSection.SERVERS, "Servers", Icons.Default.Dns, "$onlineCount/${state.servers.size}")

        Spacer(modifier = Modifier.height(6.dp))
        HorizontalDivider(color = NavyBorder.copy(alpha = 0.7f))
        Spacer(modifier = Modifier.height(4.dp))

        TvNavRailButton(
            label = if (state.sidebarPinned) Loc.t("Pinned", lang) else Loc.t("Pin Sidebar", lang),
            icon = Icons.Default.PushPin,
            selected = state.sidebarPinned,
            collapsed = isCollapsed,
            onClick = onTogglePin
        )
        item(MainSection.SETTINGS, "Settings", Icons.Default.Settings, updateBadge)
    }
}

@Composable
internal fun TopHeaderStrip(
    state: AppUiState,
    recState: ActiveRecordingState,
    onStopRecording: () -> Unit,
    onOpenThemes: () -> Unit,
    onToggleLanguage: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(NavyPanel, RoundedCornerShape(12.dp))
            .border(1.dp, NavyBorder.copy(alpha = 0.85f), RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f)
        ) {
            Text(
                text = state.epgStatus,
                color = TurqBright,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (state.statusBanner.isNotBlank()) {
                Text(
                    text = "·  ${state.statusBanner}",
                    color = TextSecondary,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (recState.isRecording) {
                val mb = String.format(Locale.US, "%.1f MB", recState.bytesWritten / (1024.0 * 1024.0))
                TvActionButton(
                    text = "● REC $mb",
                    accentColor = DangerRed,
                    onClick = onStopRecording
                )
            }
            TvActionButton(
                text = Loc.t("Themes", state.language),
                icon = Icons.Default.Palette,
                accentColor = NavySurface,
                onClick = onOpenThemes
            )
            TvActionButton(
                text = if (state.language == "he") "🌐 עברית" else "🌐 English",
                accentColor = NavySurface,
                onClick = onToggleLanguage
            )
        }
    }
}
