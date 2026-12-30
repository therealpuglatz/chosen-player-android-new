package com.chosenplayer.tv.ui

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chosenplayer.tv.*
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.model.ChannelItem
import com.chosenplayer.tv.model.EpgProgram
import com.chosenplayer.tv.ui.components.TvActionButton
import com.chosenplayer.tv.ui.components.TvFocusCard
import com.chosenplayer.tv.ui.components.TvFocusCardStateful
import com.chosenplayer.tv.ui.components.TvMarqueeText
import com.chosenplayer.tv.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val HOUR_MS = 3_600_000L
private const val HALF_HOUR_MS = HOUR_MS / 2
private const val WINDOW_MS = 3 * HOUR_MS
private val CHANNEL_WIDTH = 196.dp
private val ROW_HEIGHT = 46.dp

/** Where a program lies in the shown hours, as parts of their whole width. */
internal data class GuideBlock(val program: EpgProgram, val from: Float, val to: Float)

/** The programs that touch the shown hours. A program ends at the latest where the next one starts, so they never cover each other. */
internal fun guideBlocks(programs: List<EpgProgram>, windowStartMs: Long, windowMs: Long): List<GuideBlock> {
    val shown = programs.filter { it.endUtcMs > windowStartMs && it.startUtcMs < windowStartMs + windowMs && it.endUtcMs > it.startUtcMs }
        .sortedBy { it.startUtcMs }.distinctBy { it.startUtcMs }
    fun part(ms: Long) = ((ms - windowStartMs).toFloat() / windowMs).coerceIn(0f, 1f)
    return shown.mapIndexed { i, p ->
        GuideBlock(p, part(p.startUtcMs), part(minOf(p.endUtcMs, shown.getOrNull(i + 1)?.startUtcMs ?: Long.MAX_VALUE)))
    }.filter { it.to > it.from }
}

/** By how many hours the guide has to move so that [startMs] is seen well. */
internal fun hoursToShow(startMs: Long, windowStartMs: Long): Int =
    (((startMs - windowStartMs - HOUR_MS / 2) + HOUR_MS - 1) / HOUR_MS).toInt().coerceAtLeast(1)

// ==================== 1B. THE FULL GUIDE ====================

@Composable
internal fun EpgGridWorkspace(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    val connectedServers = state.servers.filter { it.connected }
    val activeServer = connectedServers.firstOrNull { it.profile.id == state.activeServerId } ?: connectedServers.firstOrNull()
    if (activeServer == null) {
        EmptyStatePrompt(Loc.t("Connect a server first", lang), Loc.t("Servers", lang)) { vm.setSection(MainSection.SERVERS) }
        return
    }
    val channels = remember(state.activeServerId, state.selectedCategoryId, activeServer.liveChannels, state.hiddenChannels, state.hiddenCategories, state.customGroups, state.favorites) {
        vm.getDisplayedLiveChannels()
    }
    if (channels.isEmpty()) {
        EmptyStatePrompt(noChannelsText(state), Loc.t("Live TV", lang)) { vm.setSection(MainSection.LIVE_TV) }
        return
    }

    val offsetMinutes = activeServer.profile.epgOffsetMinutes
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val dayFmt = remember { SimpleDateFormat("dd/MM", Locale.getDefault()) }
    val nowMs = remember(state.clockMinute, state.epgGridOffsetHours) { System.currentTimeMillis() }
    val windowStartMs = nowMs / HALF_HOUR_MS * HALF_HOUR_MS + state.epgGridOffsetHours * HOUR_MS
    val listState = rememberLazyListState()
    // Read only by the line above the guide, so that an arrow does not draw all the programs again
    val marked = remember { mutableStateOf<Pair<ChannelItem, EpgProgram?>?>(null) }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().height(82.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            MarkedProgram(vm, marked, channels.first(), offsetMinutes, state.epgRevision, state.clockMinute, timeFmt, Modifier.weight(1f))
            TvActionButton(text = "\u200E-2h", accentColor = NavySurface, onClick = { vm.shiftEpgGridHours(-2) })
            TvActionButton(
                text = Loc.t("Now", lang),
                accentColor = if (state.epgGridOffsetHours == 0) RoyalGold else NavySurface,
                contentColor = if (state.epgGridOffsetHours == 0) NavyDeep else Color.White,
                onClick = { vm.resetEpgGridNow() }
            )
            TvActionButton(text = "\u200E+2h", accentColor = NavySurface, onClick = { vm.shiftEpgGridHours(+2) })
        }

        BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
            val timeWidth = maxWidth - CHANNEL_WIDTH
            Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().background(NavyDeep, RoundedCornerShape(8.dp)).padding(vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${dayFmt.format(Date(windowStartMs))}  ·  ${channels.size} ${Loc.t("Channels", lang)}",
                        color = RoyalGoldLight, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1,
                        modifier = Modifier.width(CHANNEL_WIDTH).padding(horizontal = 10.dp)
                    )
                    for (slot in 0 until (WINDOW_MS / HALF_HOUR_MS).toInt()) {
                        Text(
                            text = timeFmt.format(Date(windowStartMs + slot * HALF_HOUR_MS)),
                            color = TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        itemsIndexed(channels, key = { idx, ch -> "grid_${idx}_${ch.uniqueKey}" }) { idx, ch ->
                            GuideRow(
                                vm = vm,
                                channel = ch,
                                isFirst = idx == 0,
                                offsetMinutes = offsetMinutes,
                                revision = state.epgRevision,
                                windowStartMs = windowStartMs,
                                timeWidth = timeWidth,
                                nowMs = nowMs,
                                lang = lang,
                                marked = marked
                            )
                        }
                    }
                    val nowPart = (nowMs - windowStartMs).toFloat() / WINDOW_MS
                    if (nowPart in 0f..1f) {
                        Box(Modifier.offset(x = CHANNEL_WIDTH + timeWidth * nowPart).width(2.dp).fillMaxHeight().background(DangerRed.copy(alpha = 0.85f)))
                    }
                }
            }
        }
    }
}

/** What is marked in the guide, above it. */
@Composable
private fun MarkedProgram(
    vm: AppViewModel,
    marked: State<Pair<ChannelItem, EpgProgram?>?>,
    first: ChannelItem,
    offsetMinutes: Int,
    revision: Int,
    minute: Long,
    timeFmt: SimpleDateFormat,
    modifier: Modifier
) {
    val (channel, program) = marked.value ?: (first to null)
    val now = rememberProgramNow(vm, offsetMinutes, channel, revision, minute)
    val shown = program ?: now
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            text = shown?.title ?: channel.name,
            color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Black, maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        Text(
            text = isolated(channel.name) + if (shown != null) "  ·  ${timeFmt.format(Date(shown.startUtcMs))}–${timeFmt.format(Date(shown.endUtcMs))}" else "",
            color = RoyalGoldLight, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        Text(
            text = shown?.description.orEmpty(),
            color = TextSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
        )
    }
}

private fun programSpot(channel: ChannelItem, program: EpgProgram) = "p_${channel.uniqueKey}_${program.startUtcMs}"

@Composable
private fun GuideRow(
    vm: AppViewModel,
    channel: ChannelItem,
    isFirst: Boolean,
    offsetMinutes: Int,
    revision: Int,
    windowStartMs: Long,
    timeWidth: Dp,
    nowMs: Long,
    lang: String,
    marked: MutableState<Pair<ChannelItem, EpgProgram?>?>
) {
    val screenFocus = LocalScreenFocus.current
    val programs = rememberGuide(vm, offsetMinutes, channel, revision)?.programs.orEmpty()
    val blocks = remember(programs, windowStartMs) { guideBlocks(programs, windowStartMs, WINDOW_MS) }
    fun goPast(last: EpgProgram) {
        val next = programs.filter { it.startUtcMs > last.startUtcMs }.minByOrNull { it.startUtcMs } ?: return
        vm.shiftEpgGridHours(hoursToShow(next.startUtcMs, windowStartMs))
        screenFocus?.jumpTo(programSpot(channel, next))
    }
    val forward = if (LocalLayoutDirection.current == LayoutDirection.Rtl) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
    Row(modifier = Modifier.fillMaxWidth().height(ROW_HEIGHT)) {
        TvFocusCardStateful(
            onClick = { vm.playChannel(channel, goFullscreen = true) },
            onLongClick = { vm.openChannelContextMenu(channel) },
            onFocused = { marked.value = channel to null },
            focusedScale = 1f,
            modifier = Modifier.width(CHANNEL_WIDTH - 5.dp).fillMaxHeight().focusSpot("ch_${channel.uniqueKey}", start = isFirst)
        ) { focused ->
            Row(
                modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ChannelLogo(channel.logoUrl, 32.dp)
                TvMarqueeText(text = channel.name, isFocused = focused, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            }
        }
        Spacer(modifier = Modifier.width(5.dp))
        Box(modifier = Modifier.width(timeWidth).fillMaxHeight().clipToBounds()) {
            if (blocks.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize().background(NavyPanel, RoundedCornerShape(8.dp)).padding(horizontal = 12.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Text(Loc.t("No guide data", lang), color = TextMuted, fontSize = 12.sp)
                }
            }
            blocks.forEachIndexed { i, block ->
                val program = block.program
                key(program.startUtcMs) {
                    val isLive = program.isLiveAt(nowMs)
                    val isPast = program.endUtcMs <= nowMs
                    val width = (timeWidth * (block.to - block.from) - 3.dp).coerceAtLeast(4.dp)
                    TvFocusCard(
                        onClick = {
                            when {
                                isPast && channel.hasArchive -> vm.playCatchupProgram(channel, program)
                                isLive || isPast -> vm.playChannel(channel, goFullscreen = true)
                                else -> vm.openEpgProgramAction(channel, program)
                            }
                        },
                        onLongClick = { vm.openChannelContextMenu(channel) },
                        onFocused = { marked.value = channel to program },
                        selected = isLive,
                        containerColor = if (isPast) NavyPanel else NavySurface,
                        cornerRadius = 8.dp,
                        focusedScale = 1f,
                        modifier = Modifier
                            .offset(x = timeWidth * block.from)
                            .width(width)
                            .fillMaxHeight()
                            .focusSpot(programSpot(channel, program))
                            .onPreviewKeyEvent {
                                val past = i == blocks.lastIndex && it.type == KeyEventType.KeyDown && it.nativeKeyEvent.keyCode == forward
                                if (past) goPast(program)
                                past
                            }
                    ) {
                        if (width > 34.dp) {
                            Box(modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp), contentAlignment = Alignment.CenterStart) {
                                Text(
                                    text = program.title,
                                    color = if (isPast) TextMuted else Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = if (isLive) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
