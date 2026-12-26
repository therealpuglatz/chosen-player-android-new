package com.chosenplayer.tv.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.chosenplayer.tv.*
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.pairing.QrCodeGenerator
import com.chosenplayer.tv.telegram.*
import com.chosenplayer.tv.ui.components.*
import com.chosenplayer.tv.ui.theme.*
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun TelegramWorkspace(vm: AppViewModel, state: AppUiState) {
    val client = vm.telegram ?: return
    val lang = state.language
    val login by client.login.collectAsState()
    val focus = LocalScreenFocus.current
    val step = login.javaClass.simpleName
    var lastStep by rememberSaveable { mutableStateOf(step) }
    LaunchedEffect(step) {
        if (lastStep != step) {
            lastStep = step
            focus?.startOver()
        }
    }
    when (val now = login) {
        TelegramLogin.Ready -> TelegramLibraryScreen(vm, state, client)
        TelegramLogin.Off -> TelegramWelcome(vm, lang, "")
        is TelegramLogin.Failed -> TelegramWelcome(vm, lang, Loc.t(now.text, lang))
        is TelegramLogin.Qr -> TelegramQr(vm, lang, now.link)
        is TelegramLogin.Password -> TelegramPassword(vm, lang, now, client::sendPassword)
        TelegramLogin.Starting, TelegramLogin.Leaving -> Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically)
        ) {
            CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(36.dp))
            Text(Loc.t(if (now == TelegramLogin.Leaving) "Disconnecting from Telegram..." else "Connecting to Telegram...", lang), color = TextSecondary, fontSize = 15.sp)
        }
    }
}

// ==================== CONNECTING ====================

@Composable
private fun TelegramWelcome(vm: AppViewModel, lang: String, problem: String) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically)
    ) {
        Icon(Icons.Default.Forum, contentDescription = null, tint = TurqBright, modifier = Modifier.size(54.dp))
        Text(Loc.t("Movies and series from your Telegram", lang), color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Black)
        Text(Loc.t("Your channels and groups on the TV, and every video in them plays with one press", lang), color = TextSecondary, fontSize = 15.sp)
        if (problem.isNotEmpty()) Text(problem, color = DangerRed, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        TvActionButton(
            text = Loc.t(if (problem.isEmpty()) "Connect to Telegram" else "Try again", lang),
            icon = Icons.Default.QrCode2,
            accentColor = RoyalGold,
            contentColor = NavyDeep,
            modifier = Modifier.focusSpot("tg_connect", start = true),
            onClick = { vm.connectTelegram() }
        )
        Text(
            text = Loc.t("This app is not an official app of Telegram. It uses the Telegram API", lang),
            color = TextMuted,
            fontSize = 12.sp
        )
    }
}

@Composable
private fun QrPicture(content: String, modifier: Modifier) {
    val picture = remember(content) { QrCodeGenerator.generateBitmap(content, sizePx = 480) }
    Box(modifier = modifier.clip(RoundedCornerShape(16.dp)).background(Color.White).padding(10.dp), contentAlignment = Alignment.Center) {
        if (picture != null) Image(bitmap = picture.asImageBitmap(), contentDescription = "QR", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
    }
}

@Composable
private fun TelegramQr(vm: AppViewModel, lang: String, link: String) {
    Row(
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(32.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        QrPicture(link, Modifier.size(270.dp))
        Column(modifier = Modifier.widthIn(max = 400.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(Loc.t("Scan with Telegram on your phone", lang), color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Black)
            listOf(
                "Open Telegram on the phone",
                "Go to Settings, and then to Devices",
                "Press \"Link Desktop Device\" and point the phone at the code"
            ).forEachIndexed { index, step ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("${index + 1}.", color = RoyalGold, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
                    Text(Loc.t(step, lang), color = TextPrimary, fontSize = 16.sp)
                }
            }
            Text(Loc.t("The ordinary camera of the phone will not do. The code changes every half a minute", lang), color = TextMuted, fontSize = 13.sp)
            TvActionButton(
                text = Loc.t("Cancel", lang),
                accentColor = NavySurface,
                modifier = Modifier.focusSpot("tg_cancel", start = true),
                onClick = { vm.cancelTelegramSignIn() }
            )
        }
    }
}

@Composable
private fun TelegramPassword(vm: AppViewModel, lang: String, asked: TelegramLogin.Password, send: (String) -> Unit) {
    // Not saved anywhere, also not when the screen is built again
    var password by remember { mutableStateOf("") }
    val submit = {
        if (password.isNotEmpty() && !asked.checking) {
            send(password)
            password = ""
        }
    }
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically)
    ) {
        Icon(Icons.Default.Lock, contentDescription = null, tint = RoyalGold, modifier = Modifier.size(40.dp))
        Text(Loc.t("The code was scanned. Your account has two-step verification", lang), color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Black)
        Text(Loc.t("Type the password you chose in Telegram. It goes only to Telegram and is not kept here", lang), color = TextSecondary, fontSize = 14.sp)
        if (asked.hint.isNotBlank()) Text("${Loc.t("Your hint", lang)}: ${isolated(asked.hint)}", color = RoyalGoldLight, fontSize = 14.sp)
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            placeholder = { Text(Loc.t("Password", lang), color = TextMuted, fontSize = 13.sp) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            colors = fieldColors(),
            modifier = Modifier.width(380.dp).leaveWithArrows(password).focusSpot("tg_password", start = true)
        )
        if (asked.wrong) Text(Loc.t("The password is not right. Try again", lang), color = DangerRed, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TvActionButton(
                text = Loc.t(if (asked.checking) "Checking..." else "Connect", lang),
                accentColor = RoyalGold,
                contentColor = NavyDeep,
                modifier = Modifier.focusSpot("tg_send"),
                onClick = submit
            )
            TvActionButton(text = Loc.t("Cancel", lang), accentColor = NavySurface, onClick = { vm.cancelTelegramSignIn() })
        }
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = RoyalGold,
    unfocusedBorderColor = NavyBorder,
    focusedContainerColor = NavySurface,
    unfocusedContainerColor = NavyPanel,
    focusedTextColor = Color.White,
    unfocusedTextColor = TextPrimary,
    cursorColor = RoyalGold
)

@Composable
private fun SearchField(text: String, hint: String, modifier: Modifier, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = text,
        onValueChange = onChange,
        placeholder = { Text(hint, color = TextMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = TurqBright, modifier = Modifier.size(18.dp)) },
        singleLine = true,
        colors = fieldColors(),
        modifier = modifier.leaveWithArrows(text)
    )
}

// ==================== CHANNELS AND GROUPS ====================

private const val ALL_CHATS = 0L

@Composable
private fun TelegramLibraryScreen(vm: AppViewModel, state: AppUiState, client: TelegramClient) {
    val page = state.telegramPage
    val chatsGrid = rememberLazyGridState()
    val videosGrid = rememberLazyGridState()
    val focus = LocalScreenFocus.current
    var openedChat by rememberSaveable { mutableStateOf<Long?>(null) }
    LaunchedEffect(page?.chatId) {
        val before = openedChat
        openedChat = page?.chatId
        if (page != null && before != page.chatId) {
            focus?.startOver()
            videosGrid.scrollToItem(0) // waits until there is something to show
        } else if (page == null && before != null) {
            focus?.jumpTo("tg_chat_$before")
        }
    }
    if (page == null) TelegramChats(vm, state.language, client, chatsGrid) else TelegramVideos(vm, state, client, page, videosGrid)
}

@Composable
private fun TelegramChats(vm: AppViewModel, lang: String, client: TelegramClient, grid: LazyGridState) {
    val chats by client.chats.collectAsState()
    val loading by client.chatsLoading.collectAsState()
    val online by client.online.collectAsState()
    var filter by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    val shown = remember(chats, filter, query) {
        chats.filter { chat ->
            (filter.isEmpty() || chat.kind.name == filter) && (query.isBlank() || chat.title.contains(query.trim(), ignoreCase = true))
        }
    }
    val showAll = filter.isEmpty() && query.isBlank()

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("" to "All", TelegramChatKind.CHANNEL.name to "Channels", TelegramChatKind.GROUP.name to "Groups").forEach { (kind, label) ->
                TvActionButton(
                    text = Loc.t(label, lang),
                    accentColor = if (filter == kind) TurqAccent else NavySurface,
                    modifier = Modifier.focusSpot("tg_filter_$kind", fallback = kind.isEmpty()),
                    onClick = { filter = kind }
                )
            }
            SearchField(query, Loc.t("Search a channel or a group...", lang), Modifier.weight(1f).focusSpot("tg_find")) { query = it }
            TvActionButton(
                text = Loc.t("Disconnect", lang),
                icon = Icons.Default.LinkOff,
                accentColor = NavySurface,
                onClick = { vm.askToDisconnectTelegram() }
            )
        }
        Text(
            text = when {
                !online && !loading && chats.isEmpty() -> Loc.t("Connecting to Telegram...", lang)
                loading -> Loc.t("Loading your channels and groups...", lang) + if (chats.isEmpty()) "" else " (${chats.size})"
                shown.isEmpty() -> Loc.t("No channel or group was found", lang)
                else -> Loc.t("OK shows the videos of the channel or the group", lang)
            },
            color = if (loading) RoyalGoldLight else TextMuted,
            fontSize = 13.sp,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        RevealLast(
            indexOf = { key -> if (key == "tg_chat_$ALL_CHATS") 0 else shown.indexOfFirst { "tg_chat_${it.id}" == key }.let { if (it >= 0 && showAll) it + 1 else it } },
            scrollTo = { grid.scrollToItem(it) }
        )
        LazyVerticalGrid(
            state = grid,
            columns = GridCells.Adaptive(minSize = 226.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 18.dp),
            modifier = Modifier.weight(1f).fillMaxWidth()
        ) {
            if (showAll) {
                item(key = "all") {
                    ChatCard(client, Loc.t("All the videos", lang), Loc.t("From all the channels and groups", lang), 0, Icons.Default.VideoLibrary, Modifier.focusSpot("tg_chat_$ALL_CHATS", start = true)) {
                        vm.openTelegramChat(null)
                    }
                }
            }
            itemsIndexed(shown, key = { _, chat -> chat.id }) { index, chat ->
                val saved = chat.kind == TelegramChatKind.SAVED
                ChatCard(
                    client = client,
                    title = if (saved) Loc.t("Saved Messages", lang) else chat.title,
                    note = Loc.t(when (chat.kind) { TelegramChatKind.CHANNEL -> "Channel"; TelegramChatKind.GROUP -> "Group"; TelegramChatKind.SAVED -> "What you sent to yourself" }, lang),
                    photo = if (saved) 0 else chat.photoFile,
                    sign = when (chat.kind) { TelegramChatKind.CHANNEL -> Icons.Default.Campaign; TelegramChatKind.GROUP -> Icons.Default.Groups; TelegramChatKind.SAVED -> Icons.Default.Bookmark },
                    modifier = Modifier.focusSpot("tg_chat_${chat.id}", start = !showAll && index == 0)
                ) { vm.openTelegramChat(if (saved) chat.copy(title = Loc.t("Saved Messages", lang)) else chat) }
            }
        }
    }
}

@Composable
private fun ChatCard(client: TelegramClient, title: String, note: String, photo: Int, sign: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    TvFocusCardStateful(onClick = onClick, modifier = modifier.fillMaxWidth()) { focused ->
        Row(
            modifier = Modifier.fillMaxWidth().padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            TelegramPicture(client, photo, sign, CircleShape, Modifier.size(42.dp), 22)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                TvMarqueeText(text = title, isFocused = focused, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text(note, color = TextMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** A picture that Telegram brings when it is shown for the first time. */
@Composable
private fun TelegramPicture(client: TelegramClient, file: Int, sign: ImageVector, shape: Shape, modifier: Modifier, signSize: Int) {
    var path by remember(file) { mutableStateOf(client.picturePath(file)) }
    LaunchedEffect(file) { if (path == null) path = client.picture(file) }
    Box(modifier = modifier.clip(shape).background(NavyDeep), contentAlignment = Alignment.Center) {
        Icon(sign, contentDescription = null, tint = TextMuted.copy(alpha = 0.6f), modifier = Modifier.size(signSize.dp))
        path?.let { AsyncImage(model = File(it), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
    }
}

// ==================== VIDEOS ====================

@Composable
private fun TelegramVideos(vm: AppViewModel, state: AppUiState, client: TelegramClient, page: TelegramPage, grid: LazyGridState) {
    val lang = state.language
    val dates = remember { SimpleDateFormat("dd/MM/yy", Locale.getDefault()) }
    OnRealChange("${page.chatId}|${page.query}") { grid.scrollToItem(0) }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TvActionButton(
                text = Loc.t("Back to the channels", lang),
                accentColor = NavySurface,
                modifier = Modifier.focusSpot("tg_back", fallback = true),
                onClick = { vm.closeTelegramPage() }
            )
            Text(page.title, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Black, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            SearchField(page.query, Loc.t("Search a movie or a series here...", lang), Modifier.width(300.dp).focusSpot("tg_search")) { vm.searchTelegram(it) }
        }
        page.ad?.let { AdCard(vm, client, page.chatId, it, lang) }

        if (page.videos.isEmpty()) {
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically)
            ) {
                if (page.loading) {
                    CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(34.dp))
                    Text(Loc.t("Looking for videos...", lang), color = TextSecondary, fontSize = 15.sp)
                } else {
                    Text(page.error.ifEmpty { Loc.t(if (page.hasMore) "No video was found yet" else "There are no videos here", lang) }, color = TextSecondary, fontSize = 15.sp)
                    if (page.error.isNotEmpty() || page.hasMore) {
                        TvActionButton(
                            text = Loc.t(if (page.error.isNotEmpty()) "Try again" else "Look further", lang),
                            accentColor = RoyalGold,
                            contentColor = NavyDeep,
                            modifier = Modifier.focusSpot("tg_more", start = true),
                            onClick = { if (page.error.isNotEmpty()) vm.retryTelegram() else vm.loadMoreTelegram() }
                        )
                    }
                }
            }
            return@Column
        }

        val nearEnd by remember(page.videos.size) {
            derivedStateOf { (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= page.videos.size - 8 }
        }
        LaunchedEffect(nearEnd, page.hasMore, page.loading) { if (nearEnd && page.hasMore && !page.loading) vm.loadMoreTelegram() }
        RevealLast(
            indexOf = { key -> page.videos.indexOfFirst { "tg_video_${it.mediaKey}" == key } },
            scrollTo = { grid.scrollToItem(it) }
        )
        LazyVerticalGrid(
            state = grid,
            columns = GridCells.Adaptive(minSize = 186.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 18.dp),
            modifier = Modifier.weight(1f).fillMaxWidth()
        ) {
            itemsIndexed(page.videos, key = { _, video -> video.mediaKey }) { index, video ->
                VideoCard(
                    client = client,
                    video = video,
                    title = video.title.ifEmpty { Loc.t("Video", lang) },
                    note = if (page.chatId == ALL_CHATS) video.chatTitle else video.note,
                    date = dates.format(Date(video.dateSec * 1000L)),
                    progress = state.watchProgress[video.mediaKey]?.progressFraction,
                    modifier = Modifier.focusSpot("tg_video_${video.mediaKey}", start = index == 0),
                    onLongClick = { vm.openTelegramDetails(video) },
                    onClick = { vm.playTelegram(video) }
                )
            }
            if (page.loading || page.error.isNotEmpty()) {
                item(key = "more", span = { GridItemSpan(maxLineSpan) }) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (page.loading) CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(20.dp), strokeWidth = 2.2.dp)
                        Text(if (page.loading) Loc.t("Loading more...", lang) else page.error, color = RoyalGoldLight, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoCard(
    client: TelegramClient,
    video: TelegramVideo,
    title: String,
    note: String,
    date: String,
    progress: Float?,
    modifier: Modifier,
    onLongClick: () -> Unit,
    onClick: () -> Unit
) {
    TvFocusCardStateful(onClick = onClick, onLongClick = onLongClick, modifier = modifier.fillMaxWidth()) { focused ->
        Column {
            Box(modifier = Modifier.fillMaxWidth().height(104.dp)) {
                TelegramPicture(client, video.pictureFile, Icons.Default.Movie, RoundedCornerShape(0.dp), Modifier.fillMaxSize(), 36)
                val length = lengthText(video.durationSec)
                if (length.isNotEmpty()) PictureNote(length, Modifier.align(Alignment.BottomEnd))
                if (video.height >= 700) PictureNote(if (video.height >= 2000) "4K" else if (video.height >= 1000) "1080p" else "720p", Modifier.align(Alignment.TopEnd))
                if (progress != null && progress > 0f) {
                    LinearProgressIndicator(
                        progress = { progress },
                        color = RoyalGold,
                        trackColor = Color.Black.copy(alpha = 0.65f),
                        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp)
                    )
                }
            }
            Column(modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(title, color = Color.White, fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
                TvMarqueeText(text = note, isFocused = focused, color = RoyalGoldLight, fontSize = 12.sp)
                Text("${isolated(sizeText(video.sizeBytes))}  ·  $date", color = TextMuted, fontSize = 12.sp, maxLines = 1)
            }
        }
    }
}

@Composable
private fun PictureNote(text: String, modifier: Modifier) {
    Text(
        text = text,
        color = Color.White,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        modifier = modifier.padding(6.dp).background(Color.Black.copy(alpha = 0.74f), RoundedCornerShape(6.dp)).padding(horizontal = 5.dp, vertical = 1.dp)
    )
}

private fun lengthText(seconds: Int): String = when {
    seconds <= 0 -> ""
    seconds >= 3600 -> "%d:%02d:%02d".format(Locale.US, seconds / 3600, seconds / 60 % 60, seconds % 60)
    else -> "%d:%02d".format(Locale.US, seconds / 60, seconds % 60)
}

private fun sizeText(bytes: Long): String {
    val mb = bytes / 1_048_576.0
    return if (mb >= 1000) "%.1f GB".format(Locale.US, mb / 1024) else "%.0f MB".format(Locale.US, mb)
}

// ==================== ADVERTISEMENTS OF TELEGRAM ====================

/** Telegram asks every app to show the advertisements of the channels as they are. */
@Composable
private fun AdCard(vm: AppViewModel, client: TelegramClient, chatId: Long, ad: TelegramAd, lang: String) {
    var open by remember(ad.messageId) { mutableStateOf(false) }
    LaunchedEffect(ad.messageId) { client.viewed(chatId, ad.messageId, isAd = true) }
    TvFocusCard(
        onClick = {
            vm.telegramAdOpened()
            open = true
        },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp).focusSpot("tg_ad")
    ) {
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(Loc.t(if (ad.recommended) "Recommended" else "Sponsored", lang), color = TextMuted, fontSize = 12.sp)
            Column(modifier = Modifier.weight(1f)) {
                Text(ad.title, color = TurqBright, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(ad.text, color = TextPrimary, fontSize = 13.sp)
            }
            if (ad.button.isNotEmpty()) Text(ad.button, color = RoyalGoldLight, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
    }
    if (open) {
        AppDialog(onDismissRequest = { open = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Column(
                modifier = Modifier
                    .widthIn(max = 460.dp)
                    .background(NavyPanel, RoundedCornerShape(18.dp))
                    .border(2.dp, RoyalGold.copy(alpha = 0.85f), RoundedCornerShape(18.dp))
                    .padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(ad.title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Black)
                Text(Loc.t("Scan with the phone to open", lang), color = TextSecondary, fontSize = 14.sp)
                if (ad.url.isNotEmpty()) QrPicture(ad.url, Modifier.size(200.dp))
                Text(ad.url, color = TurqBright, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                TvActionButton(text = Loc.t("Close", lang), accentColor = NavySurface, onClick = { open = false })
            }
        }
    }
}
