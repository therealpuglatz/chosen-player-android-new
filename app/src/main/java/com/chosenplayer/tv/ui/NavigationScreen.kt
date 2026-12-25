package com.chosenplayer.tv.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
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
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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

        TvNavRailButton(
            label = Loc.t("Home", lang),
            icon = Icons.Default.Home,
            selected = state.section == MainSection.HOME,
            collapsed = isCollapsed,
            onClick = { onSelectSection(MainSection.HOME) }
        )
        TvNavRailButton(
            label = Loc.t("Search", lang),
            icon = Icons.Default.Search,
            selected = state.section == MainSection.SEARCH,
            collapsed = isCollapsed,
            onClick = { onSelectSection(MainSection.SEARCH) }
        )
        TvNavRailButton(
            label = Loc.t("Live TV", lang),
            icon = Icons.Default.LiveTv,
            selected = state.section == MainSection.LIVE_TV,
            collapsed = isCollapsed,
            onClick = { onSelectSection(MainSection.LIVE_TV) }
        )
        TvNavRailButton(
            label = Loc.t("EPG Guide", lang),
            icon = Icons.Default.CalendarMonth,
            selected = state.section == MainSection.EPG_GRID,
            collapsed = isCollapsed,
            onClick = { onSelectSection(MainSection.EPG_GRID) }
        )
        TvNavRailButton(
            label = Loc.t("Live Sports", lang),
            icon = Icons.Default.SportsSoccer,
            selected = state.section == MainSection.LIVE_SPORTS,
            collapsed = isCollapsed,
            onClick = { onSelectSection(MainSection.LIVE_SPORTS) }
        )
        val archiveCount = activeSrv?.liveChannels?.count { it.hasArchive && it.uniqueKey !in state.hiddenChannels } ?: 0
        TvNavRailButton(
            label = Loc.t("Archive", lang),
            icon = Icons.Default.Replay,
            selected = state.section == MainSection.ARCHIVE,
            badge = if (archiveCount > 0) archiveCount.toString() else null,
            collapsed = isCollapsed,
            onClick = { onSelectSection(MainSection.ARCHIVE) }
        )
        TvNavRailButton(
            label = Loc.t("VOD", lang),
            icon = Icons.Default.Movie,
            selected = state.section == MainSection.VOD,
            collapsed = isCollapsed,
            onClick = { onSelectSection(MainSection.VOD) }
        )
        TvNavRailButton(
            label = Loc.t("Series", lang),
            icon = Icons.Default.Tv,
            selected = state.section == MainSection.SERIES,
            collapsed = isCollapsed,
            onClick = { onSelectSection(MainSection.SERIES) }
        )
        TvNavRailButton(
            label = Loc.t("Radio", lang),
            icon = Icons.Default.Radio,
            selected = state.section == MainSection.RADIO,
            badge = radioCount.takeIf { it > 0 }?.toString(),
            collapsed = isCollapsed,
            onClick = { onSelectSection(MainSection.RADIO) }
        )
        TvNavRailButton(
            label = Loc.t("Favorites", lang),
            icon = Icons.Default.Star,
            selected = state.section == MainSection.FAVORITES,
            badge = state.favorites.size.takeIf { it > 0 }?.toString(),
            collapsed = isCollapsed,
            onClick = { onSelectSection(MainSection.FAVORITES) }
        )
        TvNavRailButton(
            label = Loc.t("History", lang),
            icon = Icons.Default.History,
            selected = state.section == MainSection.HISTORY,
            badge = state.recentChannelKeys.size.takeIf { it > 0 }?.toString(),
            collapsed = isCollapsed,
            onClick = { onSelectSection(MainSection.HISTORY) }
        )
        TvNavRailButton(
            label = Loc.t("Recordings", lang),
            icon = Icons.Default.FiberManualRecord,
            selected = state.section == MainSection.RECORDINGS,
            badge = if (isRecording) "REC" else recordingsCount.takeIf { it > 0 }?.toString(),
            collapsed = isCollapsed,
            onClick = { onSelectSection(MainSection.RECORDINGS) }
        )
        TvNavRailButton(
            label = Loc.t("Servers", lang),
            icon = Icons.Default.Dns,
            selected = state.section == MainSection.SERVERS,
            badge = "$onlineCount/${state.servers.size}",
            collapsed = isCollapsed,
            onClick = { onSelectSection(MainSection.SERVERS) }
        )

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
        TvNavRailButton(
            label = Loc.t("Settings", lang),
            icon = Icons.Default.Settings,
            selected = state.section == MainSection.SETTINGS,
            badge = updateBadge,
            collapsed = isCollapsed,
            onClick = { onSelectSection(MainSection.SETTINGS) }
        )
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
