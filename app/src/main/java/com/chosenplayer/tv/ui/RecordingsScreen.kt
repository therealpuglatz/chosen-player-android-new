package com.chosenplayer.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chosenplayer.tv.*
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.player.ActiveRecordingState
import com.chosenplayer.tv.ui.components.TvActionButton
import com.chosenplayer.tv.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ==================== 7. RECORDINGS WORKSPACE ====================

@Composable
internal fun RecordingsWorkspace(
    vm: AppViewModel,
    recState: ActiveRecordingState,
    files: List<RecordingFileItem>,
    lang: String
) {
    val dateFmt = remember { SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()) }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (recState.isRecording) {
            val mb = String.format(Locale.US, "%.1f MB", recState.bytesWritten / (1024.0 * 1024.0))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(DangerRed.copy(alpha = 0.25f), RoundedCornerShape(14.dp))
                    .border(1.5.dp, DangerRed, RoundedCornerShape(14.dp))
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text("● ${Loc.t("Recording...", lang)}", color = Color(0xFFFECACA), fontWeight = FontWeight.Black, fontSize = 14.sp)
                    Text("${isolated(recState.channelName)}  ·  $mb", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
                TvActionButton(
                    text = Loc.t("Stop Recording", lang),
                    icon = Icons.Default.Stop,
                    accentColor = DangerRed,
                    onClick = { vm.stopRecording() }
                )
            }
        }

        if (!recState.isRecording && !recState.error.isNullOrBlank()) {
            Text(
                text = "⚠ ${recState.channelName}: ${Loc.t(recState.error.orEmpty(), lang)}",
                color = Color(0xFFFCA5A5),
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(DangerRed.copy(alpha = 0.22f), RoundedCornerShape(10.dp))
                    .border(1.dp, DangerRed.copy(alpha = 0.7f), RoundedCornerShape(10.dp))
                    .padding(12.dp)
            )
        }

        val schedList = vm.ui.collectAsState().value.scheduledRecordings
        val remList = vm.ui.collectAsState().value.reminders
        if (schedList.isNotEmpty() || remList.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(schedList, key = { idx, s -> "sch_${idx}_${s.id}" }) { _, s ->
                    TvActionButton(
                        text = if (s.problem.isEmpty()) "⏺ ${s.programTitle.take(18)} (${dateFmt.format(Date(s.startUtcMs))}) ✕"
                        else "⚠ ${s.programTitle.take(18)} (${dateFmt.format(Date(s.startUtcMs))}): ${Loc.t(s.problem, lang)} ✕",
                        accentColor = if (s.problem.isEmpty()) DangerRed.copy(alpha = 0.75f) else NavySurface,
                        onClick = { vm.cancelScheduledRecording(s.id) }
                    )
                }
                itemsIndexed(remList, key = { idx, r -> "rem_${idx}_${r.id}" }) { _, r ->
                    TvActionButton(
                        text = "🔔 ${r.programTitle.take(18)} (${dateFmt.format(Date(r.startUtcMs))}) ✕",
                        accentColor = TurqAccent,
                        onClick = { vm.cancelReminder(r.id) }
                    )
                }
            }
        }

        if (files.isEmpty()) {
            EmptyStatePrompt(Loc.t("No recordings yet", lang), Loc.t("Live TV", lang)) {
                vm.setSection(MainSection.LIVE_TV)
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                itemsIndexed(files, key = { idx, item -> "${idx}_${item.filePath}" }) { idx, item ->
                    val mb = String.format(Locale.US, "%.1f MB", item.sizeBytes / (1024.0 * 1024.0))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(NavyPanel, RoundedCornerShape(14.dp))
                            .border(1.dp, NavyBorder.copy(alpha = 0.8f), RoundedCornerShape(14.dp))
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(Icons.Default.Movie, contentDescription = null, tint = RoyalGold, modifier = Modifier.size(28.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.channelName, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            Text("${dateFmt.format(Date(item.lastModifiedMs))}  ·  $mb", color = TextMuted, fontSize = 13.sp)
                        }
                        TvActionButton(
                            text = Loc.t("Play Recording", lang),
                            icon = Icons.Default.PlayArrow,
                            accentColor = RoyalGold,
                            contentColor = NavyDeep,
                            modifier = Modifier.focusSpot("f_${item.filePath}", start = idx == 0),
                            onClick = { vm.playRecording(item) }
                        )
                        TvActionButton(
                            text = Loc.t("Delete", lang),
                            icon = Icons.Default.Delete,
                            accentColor = DangerRed.copy(alpha = 0.8f),
                            onClick = { vm.askToDeleteRecording(item) }
                        )
                    }
                }
            }
        }
    }
}
