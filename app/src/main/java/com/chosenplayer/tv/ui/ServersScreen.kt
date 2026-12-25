package com.chosenplayer.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chosenplayer.tv.*
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.ui.components.TvActionButton
import com.chosenplayer.tv.ui.theme.*

// ==================== 8. SERVERS MANAGER WORKSPACE ====================

@Composable
internal fun ServersWorkspace(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TvActionButton(
                text = Loc.t("Add Server", lang),
                icon = Icons.Default.Add,
                accentColor = RoyalGold,
                contentColor = NavyDeep,
                modifier = Modifier.focusSpot("add", start = true),
                onClick = { vm.openAddServer() }
            )
            TvActionButton(
                text = Loc.t("Add via Phone QR", lang),
                icon = Icons.Default.QrCode2,
                accentColor = NavySurface,
                onClick = { vm.openQrPairingDialog() }
            )
            if (state.servers.isNotEmpty()) {
                TvActionButton(
                    text = Loc.t("Connect All", lang),
                    icon = Icons.Default.Link,
                    accentColor = TurqAccent,
                    onClick = { vm.connectAllServers() }
                )
            }
        }

        if (state.servers.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(Loc.t("No servers configured", lang), color = TextSecondary, fontSize = 15.sp)
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                itemsIndexed(state.servers, key = { idx, st -> "${idx}_${st.profile.id}" }) { _, st ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(NavyPanel, RoundedCornerShape(14.dp))
                            .border(
                                1.4.dp,
                                if (st.connected) TurqBright.copy(alpha = 0.85f) else NavyBorder,
                                RoundedCornerShape(14.dp)
                            )
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = st.profile.name,
                                    color = Color.White,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                                Text(
                                    text = "${st.profile.type.name}  ·  ${Loc.t(st.statusText, lang)}" +
                                        (if (st.expiryText.isNotBlank()) "  ·  ${Loc.t("Expires", lang)}: ${st.expiryText}" else "") +
                                        accountText(st.account.takeIf { st.connected }, lang).let { if (it.isEmpty()) "" else "  ·  $it" },
                                    color = if (st.connected) TurqBright else TextSecondary,
                                    fontSize = 13.sp
                                )
                            }
                            if (st.busy) {
                                val pct = (st.connectProgress.coerceIn(0.05f, 1.0f) * 100).toInt()
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text("$pct%", color = RoyalGoldLight, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
                                    CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp)
                                }
                            }
                        }
                        if (st.busy) {
                            LinearProgressIndicator(
                                progress = { st.connectProgress.coerceIn(0.05f, 1.0f) },
                                color = RoyalGold,
                                trackColor = NavyDeep,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(4.dp))
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!st.connected) {
                                TvActionButton(
                                    text = Loc.t("Connect", lang),
                                    icon = Icons.Default.Link,
                                    accentColor = TurqAccent,
                                    enabled = !st.busy,
                                    onClick = { vm.connectServer(st.profile.id, autoOpenLastChannel = true) }
                                )
                            } else {
                                TvActionButton(
                                    text = Loc.t("Disconnect", lang),
                                    icon = Icons.Default.LinkOff,
                                    accentColor = NavySurface,
                                    onClick = { vm.disconnectServer(st.profile.id) }
                                )
                            }
                            TvActionButton(
                                text = Loc.t("Edit", lang),
                                icon = Icons.Default.Edit,
                                accentColor = NavySurface,
                                onClick = { vm.openEditServer(st.profile) }
                            )
                            TvActionButton(
                                text = Loc.t("Delete", lang),
                                icon = Icons.Default.Delete,
                                accentColor = DangerRed.copy(alpha = 0.8f),
                                onClick = { vm.askToDeleteServer(st.profile) }
                            )
                        }
                    }
                }
            }
        }
    }
}
