package com.chosenplayer.tv.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chosenplayer.tv.*
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.ui.components.TvActionButton
import com.chosenplayer.tv.ui.theme.*

// ==================== 6. FAVORITES WORKSPACE ====================

@Composable
internal fun FavoritesWorkspace(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    val favChannels = remember(state.favorites, state.servers) { vm.getFavoriteChannels() }

    if (favChannels.isEmpty()) {
        EmptyStatePrompt(Loc.t("No favorites yet", lang), Loc.t("Live TV", lang)) {
            vm.setSection(MainSection.LIVE_TV)
        }
        return
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 230.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(4.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        itemsIndexed(favChannels, key = { idx, ch -> "${idx}_${ch.uniqueKey}" }) { idx, ch ->
            ChannelCard(
                vm = vm,
                state = state,
                channel = ch,
                modifier = Modifier.fillMaxWidth().focusSpot("ch_${ch.uniqueKey}", start = idx == 0),
                onLongClick = { if (!ch.isRadio) vm.openChannelContextMenu(ch) },
                onClick = {
                    if (ch.isRadio) {
                        vm.setSection(MainSection.RADIO)
                        vm.playRadioStation(ch)
                    } else {
                        vm.playChannel(ch, goFullscreen = true)
                    }
                }
            )
        }
    }
}

// ==================== 6B. HISTORY / RECENT CHANNELS WORKSPACE (v2.0) ====================

@Composable
internal fun HistoryWorkspace(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    val recentChannels = remember(state.recentChannelKeys, state.servers) { vm.getRecentChannels() }

    if (recentChannels.isEmpty()) {
        EmptyStatePrompt(Loc.t("No recent channels", lang), Loc.t("Live TV", lang)) {
            vm.setSection(MainSection.LIVE_TV)
        }
        return
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "${Loc.t("Recent Channels", lang)} (${recentChannels.size})",
                color = RoyalGoldLight,
                fontSize = 16.sp,
                fontWeight = FontWeight.ExtraBold
            )
            if (state.previousChannelKey != null) {
                TvActionButton(
                    text = Loc.t("Previous Channel", lang),
                    icon = Icons.Default.History,
                    accentColor = TurqAccent,
                    onClick = { vm.switchToPreviousChannel() }
                )
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 230.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(4.dp),
            modifier = Modifier.weight(1f)
        ) {
            itemsIndexed(recentChannels, key = { idx, ch -> "hist_${idx}_${ch.uniqueKey}" }) { idx, ch ->
                ChannelCard(
                    vm = vm,
                    state = state,
                    channel = ch,
                    modifier = Modifier.fillMaxWidth().focusSpot("ch_${ch.uniqueKey}", start = idx == 0),
                    onLongClick = { vm.openChannelContextMenu(ch) },
                    onClick = { vm.playChannel(ch, goFullscreen = true) }
                )
            }
        }
    }
}
