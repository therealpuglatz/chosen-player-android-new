package com.chosenplayer.tv.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chosenplayer.tv.AppUiState
import com.chosenplayer.tv.BuildConfig
import com.chosenplayer.tv.MainSection
import com.chosenplayer.tv.R
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.ui.components.TvNavRailButton
import com.chosenplayer.tv.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

private val LIBRARY = MainSection.FAVORITES

/** The entry of the menu that stands for this screen. */
internal val MainSection.menuEntry: MainSection get() = when (this) {
    MainSection.HISTORY, MainSection.RECORDINGS -> LIBRARY
    MainSection.SERVERS -> MainSection.SETTINGS
    else -> this
}

@Composable
internal fun NavigationSidebar(
    state: AppUiState,
    isRecording: Boolean,
    compact: Boolean,
    expanded: Boolean,
    onFocusStateChanged: (Boolean) -> Unit,
    onSelectSection: (MainSection) -> Unit
) {
    val lang = state.language
    val activeSrv = state.servers.firstOrNull { it.profile.id == state.activeServerId && it.connected }
        ?: state.servers.firstOrNull { it.connected }
    val radioCount = activeSrv?.radioChannels?.size ?: 0

    var clockText by remember { mutableStateOf(SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())) }
    LaunchedEffect(Unit) {
        val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        while (true) {
            clockText = fmt.format(Date())
            delay(15_000)
        }
    }

    val selectedItem = remember { FocusRequester() }
    // The arrows go round: down from the last entry to the first one, and up from the first to the last
    val firstItem = remember { FocusRequester() }
    val lastItem = remember { FocusRequester() }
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
            .padding(horizontal = if (isCollapsed) 6.dp else 10.dp, vertical = 6.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(0.dp)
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
                if (isRecording) Text("● REC", color = DangerRed, fontSize = 12.sp, fontWeight = FontWeight.Black)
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
            val selected = state.section.menuEntry == section
            TvNavRailButton(
                label = Loc.t(label, lang),
                icon = icon,
                selected = selected,
                badge = badge,
                collapsed = isCollapsed,
                modifier = when (section) {
                    MainSection.HOME -> Modifier.focusRequester(firstItem).focusProperties { up = lastItem }
                    MainSection.SETTINGS -> Modifier.focusRequester(lastItem).focusProperties { down = firstItem }
                    else -> Modifier
                }.then(if (selected) Modifier.focusRequester(selectedItem) else Modifier),
                onClick = { onSelectSection(if (section == LIBRARY && isRecording) MainSection.RECORDINGS else section) }
            )
        }
        fun count(n: Int) = n.takeIf { it > 0 }?.toString()

        item(MainSection.HOME, "Home", Icons.Default.Home, null)
        item(MainSection.LIVE_TV, "Live TV", Icons.Default.LiveTv, null)
        item(MainSection.EPG_GRID, "EPG Guide", Icons.Default.CalendarMonth, null)
        item(MainSection.LIVE_SPORTS, "Live Sports", Icons.Default.SportsSoccer, null)
        item(MainSection.ARCHIVE, "Archive", Icons.Default.Replay, count(archiveCount))
        item(MainSection.VOD, "VOD", Icons.Default.Movie, null)
        item(MainSection.SERIES, "Series", Icons.Default.Tv, null)
        item(MainSection.RADIO, "Radio", Icons.Default.Radio, count(radioCount))
        if (state.hasTelegram) item(MainSection.TELEGRAM, "Telegram", Icons.Default.Forum, null)
        item(LIBRARY, "My Library", Icons.Default.VideoLibrary, if (isRecording) "REC" else null)

        Spacer(modifier = Modifier.height(3.dp))
        HorizontalDivider(color = NavyBorder.copy(alpha = 0.7f))
        Spacer(modifier = Modifier.height(3.dp))

        // Down here nobody passes over it on the way to the channels
        item(MainSection.SEARCH, "Search", Icons.Default.Search, null)
        item(MainSection.SETTINGS, "Settings", Icons.Default.Settings, if (state.updateInfo?.hasUpdate == true) Loc.t("New", lang) else null)
    }
}
