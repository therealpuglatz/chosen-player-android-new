package com.chosenplayer.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.chosenplayer.tv.*
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.ui.components.TvActionButton
import com.chosenplayer.tv.ui.components.TvFocusCardStateful
import com.chosenplayer.tv.ui.components.TvMarqueeText
import com.chosenplayer.tv.ui.theme.*

// ==================== 5. RADIO WORKSPACE (FIX #4) ====================

@Composable
internal fun RadioWorkspace(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    val activeServer = state.servers.firstOrNull { it.profile.id == state.activeServerId && it.connected }
        ?: state.servers.firstOrNull { it.connected }
    if (activeServer == null) {
        EmptyStatePrompt(Loc.t("Connect a server first", lang), Loc.t("Servers", lang)) { vm.setSection(MainSection.SERVERS) }
        return
    }

    val stations = remember(state.activeServerId, state.selectedRadioCategoryId, state.radioSearchQuery, activeServer.radioChannels) {
        vm.getDisplayedRadioStations()
    }
    val pState by vm.player.state.collectAsState()

    if (activeServer.radioChannels.isEmpty()) {
        EmptyStatePrompt(Loc.t("No radio stations found", lang), Loc.t("Live TV", lang)) {
            vm.setSection(MainSection.LIVE_TV)
        }
        return
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = state.radioSearchQuery,
                onValueChange = { vm.setRadioSearch(it) },
                placeholder = { Text(Loc.t("Search radio...", lang), color = TextMuted, fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Default.Radio, contentDescription = null, tint = TurqBright) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = RoyalGold,
                    unfocusedBorderColor = NavyBorder,
                    focusedTextColor = Color.White,
                    unfocusedTextColor = TextPrimary
                ),
                modifier = Modifier.weight(1f)
            )
            if (state.radioSearchQuery.isNotEmpty()) {
                TvActionButton(
                    text = Loc.t("Clear", lang),
                    icon = Icons.Default.Close,
                    accentColor = NavySurface,
                    onClick = { vm.setRadioSearch("") }
                )
            }
        }

        Row(modifier = Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // Left: Radio Country/Category Column (instant focus-switch!)
            LazyColumn(
                modifier = Modifier
                    .width(200.dp)
                    .fillMaxHeight()
                    .background(NavyPanel, RoundedCornerShape(12.dp))
                    .border(1.dp, NavyBorder.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                item(key = "rad_all") {
                    TvFocusCardStateful(
                        onClick = { vm.selectRadioCategory("*") },
                        onFocused = { vm.selectRadioCategory("*") },
                        selected = state.selectedRadioCategoryId == "*",
                        modifier = Modifier.fillMaxWidth()
                    ) { focused ->
                        TvMarqueeText(
                            text = "${Loc.t("All Stations", lang)} (${activeServer.radioChannels.size})",
                            isFocused = focused,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
                        )
                    }
                }
                itemsIndexed(activeServer.radioCategories, key = { idx, c -> "${idx}_${c.id}" }) { _, cat ->
                    TvFocusCardStateful(
                        onClick = { vm.selectRadioCategory(cat.id) },
                        onFocused = { vm.selectRadioCategory(cat.id) },
                        selected = state.selectedRadioCategoryId == cat.id,
                        modifier = Modifier.fillMaxWidth()
                    ) { focused ->
                        TvMarqueeText(
                            text = cat.name,
                            isFocused = focused,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
                        )
                    }
                }
            }

            // Middle: Stations list
            Column(
                modifier = Modifier
                    .weight(1.2f)
                    .fillMaxHeight()
                    .background(NavyPanel, RoundedCornerShape(12.dp))
                    .border(1.dp, NavyBorder.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "${stations.size} ${Loc.t("Radio Stations", lang)}",
                    color = RoyalGoldLight,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 6.dp)
                )
                LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(stations, key = { idx, st -> "${idx}_${st.uniqueKey}" }) { idx, station ->
                        val isPlaying = state.playingRadioStation?.uniqueKey == station.uniqueKey
                        val isFav = station.uniqueKey in state.favorites
                        TvFocusCardStateful(
                            onClick = { vm.playRadioStation(station) },
                            selected = isPlaying,
                            modifier = Modifier.fillMaxWidth().focusSpot("st_${station.uniqueKey}", start = idx == 0)
                        ) { focused ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = if (isPlaying) Icons.Default.GraphicEq else Icons.Default.Radio,
                                    contentDescription = null,
                                    tint = if (isPlaying) RoyalGold else TurqBright,
                                    modifier = Modifier.size(22.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    TvMarqueeText(
                                        text = station.name,
                                        isFocused = focused,
                                        color = Color.White,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(station.categoryName, color = TextMuted, fontSize = 12.sp)
                                }
                                if (isFav) Text("★", color = RoyalGold, fontSize = 14.sp)
                            }
                        }
                    }
                }
            }

            // Right: Radio Now Playing Card
            val playing = state.playingRadioStation
            Column(
                modifier = Modifier
                    .weight(0.95f)
                    .fillMaxHeight()
                    .background(NavyPanel, RoundedCornerShape(12.dp))
                    .border(1.5.dp, RoyalGold.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(116.dp)
                        .clip(CircleShape)
                        .background(NavySurface)
                        .border(2.dp, if (playing != null) RoyalGold else NavyBorder, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    if (!playing?.logoUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = playing?.logoUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.size(84.dp)
                        )
                    } else {
                        Icon(
                            imageVector = if (playing != null) Icons.Default.GraphicEq else Icons.Default.Radio,
                            contentDescription = null,
                            tint = if (playing != null) RoyalGold else TextMuted,
                            modifier = Modifier.size(54.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
                if (playing != null) {
                    Text(
                        text = when {
                            pState.errorMessage != null -> Loc.t(pState.errorMessage ?: "", lang)
                            pState.isReconnecting -> Loc.t("Reconnecting...", lang)
                            pState.isBuffering -> Loc.t("Loading...", lang)
                            else -> "● ${Loc.t("Now Playing", lang)}"
                        },
                        color = TurqBright,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = playing.name,
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Black,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = playing.categoryName,
                        color = RoyalGoldLight,
                        fontSize = 13.sp
                    )
                    Spacer(modifier = Modifier.height(18.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TvActionButton(
                            text = Loc.t("Stop", lang),
                            icon = Icons.Default.Stop,
                            accentColor = DangerRed,
                            onClick = { vm.stopRadio() }
                        )
                        TvActionButton(
                            text = if (playing.uniqueKey in state.favorites) "★" else "☆",
                            accentColor = NavySurface,
                            onClick = { vm.toggleFavorite(playing) }
                        )
                    }
                } else {
                    Text(
                        text = Loc.t("Radio", lang),
                        color = TextSecondary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}
