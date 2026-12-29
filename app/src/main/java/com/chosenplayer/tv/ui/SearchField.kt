package com.chosenplayer.tv.ui

import android.view.KeyEvent
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.ui.theme.*

/**
 * A search field for a remote. The mark passes over it on the way to other places, so the keyboard opens only with OK
 * (or a touch, or a letter of a real keyboard), and not as soon as the field is marked.
 */
@Composable
internal fun TvSearchField(
    text: String,
    hint: String,
    lang: String,
    modifier: Modifier = Modifier,
    icon: ImageVector = Icons.Default.Search,
    tint: Color = TurqBright,
    busy: Boolean = false,
    onChange: (String) -> Unit
) {
    var typing by remember { mutableStateOf(false) }
    var marked by remember { mutableStateOf(false) }
    var opening by remember { mutableStateOf(false) } // the button that opened the keyboard is still down
    val keyboard = LocalSoftwareKeyboardController.current
    val touches = remember { MutableInteractionSource() }

    LaunchedEffect(touches) { touches.interactions.collect { if (it is PressInteraction.Press) typing = true } }
    // The field itself asks for the keyboard when it becomes writable. Some keyboards need to be asked again.
    LaunchedEffect(typing) { if (typing && marked) keyboard?.show() }

    OutlinedTextField(
        value = text,
        onValueChange = onChange,
        readOnly = !typing,
        placeholder = {
            Text(
                text = if (marked && !typing) "$hint · ${Loc.t("OK to type", lang)}" else hint,
                color = TextMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        },
        leadingIcon = {
            if (busy) CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            else Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        },
        singleLine = true,
        interactionSource = touches,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = {
            keyboard?.hide()
            typing = false
        }),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = RoyalGold,
            unfocusedBorderColor = NavyBorder,
            focusedContainerColor = NavySurface,
            unfocusedContainerColor = NavyPanel,
            focusedTextColor = Color.White,
            unfocusedTextColor = TextPrimary,
            cursorColor = RoyalGold
        ),
        modifier = modifier
            .onFocusChanged {
                marked = it.hasFocus
                if (!it.hasFocus) typing = false
            }
            .onPreviewKeyEvent { event ->
                val code = event.nativeKeyEvent.keyCode
                val isOk = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER
                val down = event.type == KeyEventType.KeyDown
                when {
                    isOk && down && !typing -> {
                        typing = true
                        opening = true
                        true
                    }
                    isOk && opening -> {
                        if (!down) opening = false
                        true
                    }
                    // The keyboard was closed with Back
                    code == KeyEvent.KEYCODE_DPAD_CENTER && typing -> {
                        if (down) keyboard?.show()
                        true
                    }
                    else -> {
                        if (down && !typing && event.nativeKeyEvent.unicodeChar >= ' '.code) typing = true
                        false
                    }
                }
            }
            .leaveWithArrows(if (typing) text else "")
    )
}
