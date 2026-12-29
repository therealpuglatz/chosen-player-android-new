package com.chosenplayer.tv.ui

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.SettingsRemote
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.chosenplayer.tv.*
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.ui.components.AppDialog
import com.chosenplayer.tv.ui.components.TvActionButton
import com.chosenplayer.tv.ui.components.TvFocusCard
import com.chosenplayer.tv.ui.theme.*
import kotlinx.coroutines.delay

// Which button is being programmed: one of these, or the id of a button
private const val NEW_BUTTON = "new"
private const val SIDE_ARROW = "side"
private const val HOLD_OK = "hold"

@Composable
internal fun RemotePage(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    val settings = state.appSettings
    var choosing by remember { mutableStateOf<String?>(null) }

    SettingsCard(title = Loc.t("My Buttons", lang)) {
        Text(
            Loc.t("Choose what every button of the remote does: the color buttons, the digits, Menu, Guide and others.", lang),
            color = TextSecondary, fontSize = 13.sp, lineHeight = 20.sp
        )
        settings.remoteButtons.forEach { (id, action) ->
            key(id) {
                ButtonLine(RemoteButtons.nameOf(id, lang), RemoteAction.of(action), lang) { choosing = id }
            }
        }
        TvActionButton(
            text = Loc.t("Program a Button", lang),
            icon = Icons.Default.Add,
            accentColor = RoyalGold,
            contentColor = NavyDeep,
            onClick = { choosing = NEW_BUTTON }
        )
    }

    SettingsCard(title = Loc.t("While Watching a Channel", lang)) {
        ButtonLine(Loc.t("Arrow to the other side of the list", lang), RemoteAction.of(settings.remoteRightAction), lang) { choosing = SIDE_ARROW }
        ButtonLine(Loc.t("Long press on OK", lang), RemoteAction.of(settings.remoteHoldOkAction), lang) { choosing = HOLD_OK }
    }

    choosing?.let { target ->
        RemoteButtonDialog(
            target = target,
            actionOf = { id ->
                when (id) {
                    SIDE_ARROW -> RemoteAction.of(settings.remoteRightAction)
                    HOLD_OK -> RemoteAction.of(settings.remoteHoldOkAction)
                    else -> RemoteButtons.actionOf(id, settings)
                }
            },
            isProgrammed = { it in settings.remoteButtons },
            lang = lang,
            onChoose = { id, action ->
                when (id) {
                    SIDE_ARROW -> vm.updatePlayerSettings { it.copy(remoteRightAction = (action ?: RemoteAction.PREVIOUS_CHANNEL).id) }
                    HOLD_OK -> vm.updatePlayerSettings { it.copy(remoteHoldOkAction = (action ?: RemoteAction.CHANNEL_MENU).id) }
                    else -> vm.programButton(id, action)
                }
                choosing = null
            },
            onClose = { choosing = null }
        )
    }
}

@Composable
private fun ButtonLine(name: String, action: RemoteAction?, lang: String, onClick: () -> Unit) {
    TvFocusCard(onClick = onClick, focusedScale = 1.01f, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(name, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(Loc.t((action ?: RemoteAction.NOTHING).title, lang), color = RoyalGoldLight, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun RemoteButtonDialog(
    target: String,
    actionOf: (String) -> RemoteAction?,
    isProgrammed: (String) -> Boolean,
    lang: String,
    onChoose: (String, RemoteAction?) -> Unit,
    onClose: () -> Unit
) {
    var button by remember { mutableStateOf(target.takeIf { it != NEW_BUTTON }) }
    AppDialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            modifier = Modifier
                .width(480.dp)
                .heightIn(max = 500.dp)
                .background(NavyPanel, RoundedCornerShape(18.dp))
                .border(2.dp, RoyalGold.copy(alpha = 0.85f), RoundedCornerShape(18.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val id = button
            if (id == null) WaitForButton(lang) { button = it }
            else {
                Text(
                    text = when (id) {
                        SIDE_ARROW -> Loc.t("Arrow to the other side of the list", lang)
                        HOLD_OK -> Loc.t("Long press on OK", lang)
                        else -> RemoteButtons.nameOf(id, lang)
                    },
                    color = RoyalGoldLight, fontSize = 19.sp, fontWeight = FontWeight.ExtraBold
                )
                if (RemoteButtons.isDigit(id)) {
                    Text(Loc.t("In full screen this digit will no longer take part in a channel number", lang), color = TextSecondary, fontSize = 13.sp)
                }
                ActionList(actionOf(id), canRemove = isProgrammed(id), lang) { onChoose(id, it) }
            }
        }
    }
}

/** Every button that is pressed here is caught, and only Back closes. */
@Composable
private fun WaitForButton(lang: String, onButton: (String) -> Unit) {
    val focus = remember { FocusRequester() }
    var refused by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(60)
        runCatching { focus.requestFocus() }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(focus)
            .onPreviewKeyEvent { ev ->
                val event = ev.nativeKeyEvent
                if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE || RemoteButtons.belongsToTheTv(event)) {
                    return@onPreviewKeyEvent false
                }
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    val id = RemoteButtons.idOf(event)
                    if (id != null) onButton(id) else refused = true
                }
                true
            }
            .focusable(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(Icons.Default.SettingsRemote, contentDescription = null, tint = RoyalGold, modifier = Modifier.size(46.dp))
        Text(Loc.t("Press the button on the remote", lang), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
        Text(
            Loc.t(if (refused) "The arrows and OK are needed to move in the app and cannot be changed. Press another button." else "Nothing happens? Then the TV keeps this button for itself and it cannot be programmed.", lang),
            color = if (refused) RoyalGoldLight else TextSecondary, fontSize = 14.sp, lineHeight = 21.sp, textAlign = TextAlign.Center
        )
        Text(Loc.t("Back closes", lang), color = TextMuted, fontSize = 13.sp)
    }
}

@Composable
private fun ActionList(current: RemoteAction?, canRemove: Boolean, lang: String, onChoose: (RemoteAction?) -> Unit) {
    val choices: List<RemoteAction?> = remember { (if (canRemove) listOf<RemoteAction?>(null) else emptyList<RemoteAction?>()) + RemoteAction.entries }
    val marked = remember { choices.indexOf(current).takeIf { current != null && it >= 0 } ?: 0 }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = marked)
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(120)
        runCatching { focus.requestFocus() }
    }
    LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(6.dp)) {
        itemsIndexed(choices, key = { _, action -> action?.id ?: "back" }) { index, action ->
            TvFocusCard(
                onClick = { onChoose(action) },
                selected = action != null && action == current,
                focusedScale = 1.01f,
                modifier = Modifier.fillMaxWidth().then(if (index == marked) Modifier.focusRequester(focus) else Modifier)
            ) {
                Text(
                    text = Loc.t(action?.title ?: "Cancel the programming of this button", lang),
                    color = if (action == null) RoyalGoldLight else Color.White,
                    fontSize = 14.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                )
            }
        }
    }
}
