package com.chosenplayer.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.chosenplayer.tv.*
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.model.AccountInfo
import com.chosenplayer.tv.model.ChannelItem
import com.chosenplayer.tv.model.EpgProgram
import com.chosenplayer.tv.model.EpgResolution
import com.chosenplayer.tv.player.ChosenExoPlayer
import com.chosenplayer.tv.player.PlayerUiState
import com.chosenplayer.tv.ui.components.TvActionButton
import com.chosenplayer.tv.ui.components.TvFocusCardStateful
import com.chosenplayer.tv.ui.components.TvMarqueeText
import com.chosenplayer.tv.ui.theme.*
import java.util.Locale

private val CLEAN_YEAR_REGEX = Regex("\\b((?:19|20)\\d{2})\\b")

internal fun formatCleanYear(raw: String): String {
    if (raw.isBlank()) return ""
    return CLEAN_YEAR_REGEX.find(raw)?.groupValues?.getOrNull(1).orEmpty()
}

internal fun formatCleanRating(raw: String): String {
    val s = raw.trim()
    if (s.isEmpty() || s.equals("N/A", true) || s == "0" || s == "0.0") return ""
    val num = s.toDoubleOrNull()
    if (num != null) {
        if (num <= 0.0 || num > 10.0) return ""
        return String.format(Locale.US, "%.1f", num)
    }
    return if (s.length <= 4) s else ""
}

/** Keeps a name in one piece: "HD" at its end would otherwise move to the other side of the hour that follows. */
internal fun isolated(name: String): String = "\u2068$name\u2069"

/** What the viewer has to know about a stream that does not play. Null while there is nothing to tell. */
internal fun playerNote(player: PlayerUiState, account: AccountInfo?, lang: String): String? = when {
    player.errorMessage == ChosenExoPlayer.SERVER_REFUSED -> refusedText(account, lang)
    player.errorMessage != null -> player.errorMessage.split("\n").joinToString("\n") { Loc.t(it, lang) }
    player.isRefused -> refusedText(account, lang) + "\n" + Loc.t("Trying again soon...", lang)
    player.isReconnecting -> Loc.t("Reconnecting...", lang)
    else -> null
}

private fun refusedText(account: AccountInfo?, lang: String): String = listOfNotNull(
    Loc.t(ChosenExoPlayer.SERVER_REFUSED, lang),
    // Only a guess, so it is not said when the server itself tells something else
    Loc.t("The subscription is probably in use on another device", lang).takeIf { account == null || (account.isActive && !account.hasFreeConnection) },
    accountText(account, lang).ifEmpty { null }
).joinToString("\n")

internal fun accountText(account: AccountInfo?, lang: String): String = listOfNotNull(
    account?.takeIf { !it.isActive }?.let { "${Loc.t("Account status", lang)}: ${it.status}" },
    account?.takeIf { it.maxConnections != null }?.let { "${Loc.t("Connections in use", lang)}: ${it.activeConnections} ${Loc.t("of", lang)} ${it.maxConnections}" }
).joinToString("  ·  ")

/** The picture of a channel, or a small sign while there is none. */
@Composable
internal fun ChannelLogo(url: String, size: Dp, sign: ImageVector = Icons.Default.LiveTv) {
    var shown by remember(url) { mutableStateOf(false) }
    Box(
        modifier = Modifier.size(size).clip(RoundedCornerShape(7.dp)).background(NavyDeep),
        contentAlignment = Alignment.Center
    ) {
        if (!shown) Icon(sign, contentDescription = null, tint = TextMuted.copy(alpha = 0.6f), modifier = Modifier.size(size * 0.55f))
        if (url.isNotBlank()) {
            AsyncImage(
                model = url,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                onSuccess = { shown = true },
                modifier = Modifier.fillMaxSize().padding(2.dp)
            )
        }
    }
}

/**
 * The guide of a channel. The list is shown at once and the guide joins it: looking for it while a list is scrolled
 * would stop the list. Until a newer guide is found the one from before is shown.
 */
@Composable
internal fun rememberGuide(vm: AppViewModel, offsetMinutes: Int, channel: ChannelItem?, revision: Int): EpgResolution? {
    val known = remember(channel?.uniqueKey, offsetMinutes, revision) { channel?.let { vm.epgEngine.known(offsetMinutes, it) } }
    var found by remember(channel?.uniqueKey, offsetMinutes) { mutableStateOf(known) }
    LaunchedEffect(channel?.uniqueKey, offsetMinutes, revision) { found = channel?.let { vm.epgEngine.find(offsetMinutes, it) } }
    return known ?: found
}

/** What of the guide is on now. Asked again every minute. */
@Composable
internal fun rememberProgramNow(vm: AppViewModel, offsetMinutes: Int, channel: ChannelItem?, revision: Int, minute: Long): EpgProgram? {
    val guide = rememberGuide(vm, offsetMinutes, channel, revision)
    return remember(guide, minute) {
        val now = System.currentTimeMillis()
        guide?.programs?.firstOrNull { it.isLiveAt(now) }
    }
}

/** A channel with its logo and with what is on now. */
@Composable
internal fun ChannelCard(
    vm: AppViewModel,
    state: AppUiState,
    channel: ChannelItem,
    modifier: Modifier,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit
) {
    val offset = state.servers.firstOrNull { it.profile.id == channel.serverId }?.profile?.epgOffsetMinutes ?: 0
    val nowMs = System.currentTimeMillis()
    val program = rememberProgramNow(vm, offset, channel.takeIf { !it.isRadio }, state.epgRevision, state.clockMinute)
    TvFocusCardStateful(onClick = onClick, onLongClick = onLongClick, modifier = modifier) { focused ->
        Row(
            modifier = Modifier.fillMaxWidth().padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            ChannelLogo(channel.logoUrl, 42.dp, if (channel.isRadio) Icons.Default.Radio else Icons.Default.LiveTv)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                TvMarqueeText(text = channel.name, isFocused = focused, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text(
                    text = program?.title ?: channel.categoryName,
                    color = if (program != null) RoyalGoldLight else TextMuted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                LinearProgressIndicator(
                    progress = { program?.progressAt(nowMs) ?: 0f },
                    color = if (program != null) RoyalGold else Color.Transparent,
                    trackColor = if (program != null) NavyDeep else Color.Transparent,
                    modifier = Modifier.fillMaxWidth().height(3.dp)
                )
            }
        }
    }
}

/** Favorites, history and recordings are one entry of the menu, with these on top. */
@Composable
internal fun LibraryTabs(selected: MainSection, lang: String, onSelect: (MainSection) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(
            Triple(MainSection.FAVORITES, "Favorites", Icons.Default.Star),
            Triple(MainSection.HISTORY, "History", Icons.Default.History),
            Triple(MainSection.RECORDINGS, "Recordings", Icons.Default.FiberManualRecord)
        ).forEach { (section, title, icon) ->
            TvActionButton(
                text = Loc.t(title, lang),
                icon = icon,
                accentColor = if (section == selected) TurqAccent else NavySurface,
                onClick = { onSelect(section) }
            )
        }
    }
}

@Composable
internal fun EmptyStatePrompt(message: String, buttonText: String, onClick: () -> Unit) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(message, color = TextSecondary, fontSize = 15.sp)
            TvActionButton(
                text = buttonText,
                accentColor = RoyalGold,
                contentColor = NavyDeep,
                modifier = Modifier.focusSpot("empty", start = true),
                onClick = onClick
            )
        }
    }
}
