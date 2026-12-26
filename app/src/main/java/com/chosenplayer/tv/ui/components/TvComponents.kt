package com.chosenplayer.tv.ui.components

import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Glow
import androidx.tv.material3.Surface as TvSurface
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.chosenplayer.tv.ui.theme.*

/** How much bigger than usual the texts are. */
val LocalTextScale = compositionLocalOf { 1f }

/** A dialog window starts again from the text size of the system, so ours has to be passed into it. */
@Composable
fun AppDialog(onDismissRequest: () -> Unit, properties: DialogProperties, content: @Composable () -> Unit) {
    val scale = LocalTextScale.current
    Dialog(onDismissRequest = onDismissRequest, properties = properties) { ScaledTexts(scale, content) }
}

@Composable
fun ScaledTexts(scale: Float, content: @Composable () -> Unit) {
    val system = LocalDensity.current
    CompositionLocalProvider(
        LocalTextScale provides scale,
        LocalDensity provides Density(system.density, system.fontScale * scale),
        content = content
    )
}

@Composable
fun TvMarqueeText(
    text: String,
    isFocused: Boolean,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontSize: TextUnit = 14.sp,
    fontWeight: FontWeight? = null
) {
    val mod = if (isFocused) {
        modifier.basicMarquee(
            iterations = Int.MAX_VALUE,
            initialDelayMillis = 350,
            velocity = 48.dp
        )
    } else {
        modifier
    }
    Text(
        text = text,
        color = color,
        fontSize = fontSize,
        fontWeight = fontWeight,
        maxLines = 1,
        overflow = if (isFocused) TextOverflow.Clip else TextOverflow.Ellipsis,
        modifier = mod
    )
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun TvFocusCardStateful(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onFocused: (() -> Unit)? = null,
    selected: Boolean = false,
    containerColor: Color = NavySurface,
    focusedContainerColor: Color = FocusBg,
    cornerRadius: Dp = 12.dp,
    focusedScale: Float = 1.03f,
    content: @Composable BoxScope.(isFocused: Boolean) -> Unit
) {
    val shape = RoundedCornerShape(cornerRadius)
    var lastLongClickAt by remember { mutableLongStateOf(0L) }
    var isFocused by remember { mutableStateOf(false) }

    var cardMod = modifier.onFocusChanged { fs ->
        isFocused = fs.isFocused
        if (fs.isFocused) onFocused?.invoke()
    }
    if (onLongClick != null) {
        cardMod = cardMod.onKeyEvent { ev ->
            if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_MENU) {
                lastLongClickAt = SystemClock.elapsedRealtime()
                onLongClick()
                true
            } else {
                false
            }
        }
    }

    TvSurface(
        onClick = {
            if (SystemClock.elapsedRealtime() - lastLongClickAt > 700L) {
                onClick()
            }
        },
        onLongClick = if (onLongClick != null) {
            {
                lastLongClickAt = SystemClock.elapsedRealtime()
                onLongClick()
            }
        } else null,
        modifier = cardMod,
        shape = ClickableSurfaceDefaults.shape(shape = shape, focusedShape = shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) SelectedBg else containerColor,
            contentColor = TextPrimary,
            focusedContainerColor = focusedContainerColor,
            focusedContentColor = Color.White,
            pressedContainerColor = PressedBg,
            pressedContentColor = Color.White
        ),
        border = ClickableSurfaceDefaults.border(
            border = if (selected) {
                Border(border = BorderStroke(2.dp, TurqBright), shape = shape)
            } else {
                Border(border = BorderStroke(1.dp, NavyBorder.copy(alpha = 0.85f)), shape = shape)
            },
            focusedBorder = Border(border = BorderStroke(2.8.dp, RoyalGold), shape = shape)
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = focusedScale),
        glow = ClickableSurfaceDefaults.glow(
            focusedGlow = Glow(elevationColor = RoyalGold.copy(alpha = 0.48f), elevation = 10.dp)
        )
    ) {
        val effectiveFg = if (isFocused) Color.White else TextPrimary
        CompositionLocalProvider(LocalContentColor provides effectiveFg) {
            content(isFocused)
        }
    }
}

@Composable
fun TvFocusCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onFocused: (() -> Unit)? = null,
    selected: Boolean = false,
    containerColor: Color = NavySurface,
    focusedContainerColor: Color = FocusBg,
    cornerRadius: Dp = 12.dp,
    focusedScale: Float = 1.03f,
    content: @Composable BoxScope.() -> Unit
) {
    TvFocusCardStateful(
        onClick = onClick,
        modifier = modifier,
        onLongClick = onLongClick,
        onFocused = onFocused,
        selected = selected,
        containerColor = containerColor,
        focusedContainerColor = focusedContainerColor,
        cornerRadius = cornerRadius,
        focusedScale = focusedScale
    ) { _ ->
        content()
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun TvActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    description: String? = null, // for a button that has only an icon
    accentColor: Color = TurqAccent,
    contentColor: Color = Color.White,
    enabled: Boolean = true
) {
    val shape = RoundedCornerShape(10.dp)
    var isFocused by remember { mutableStateOf(false) }
    val focusedBg = RoyalGold
    val focusedFg = if (activeThemePreset == AppThemePreset.OBSIDIAN) Color.White else NavyDeep
    val finalFg = when {
        !enabled -> TextMuted
        isFocused -> focusedFg
        else -> contentColor
    }

    TvSurface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.onFocusChanged { isFocused = it.isFocused },
        shape = ClickableSurfaceDefaults.shape(shape = shape, focusedShape = shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = accentColor,
            contentColor = contentColor,
            focusedContainerColor = focusedBg,
            focusedContentColor = focusedFg,
            disabledContainerColor = NavySurface.copy(alpha = 0.55f),
            disabledContentColor = TextMuted
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border(border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)), shape = shape),
            focusedBorder = Border(border = BorderStroke(2.5.dp, Color.White), shape = shape)
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
        glow = ClickableSurfaceDefaults.glow(
            focusedGlow = Glow(elevationColor = RoyalGold.copy(alpha = 0.55f), elevation = 10.dp)
        )
    ) {
        CompositionLocalProvider(LocalContentColor provides finalFg) {
            Row(
                modifier = Modifier.heightIn(min = 41.dp).padding(horizontal = 13.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (icon != null) {
                    Icon(imageVector = icon, contentDescription = description, tint = finalFg, modifier = Modifier.size(17.dp))
                }
                if (text.isNotEmpty()) {
                    Text(
                        text = text,
                        color = finalFg,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun TvNavRailButton(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    badge: String? = null,
    collapsed: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(12.dp)
    var isFocused by remember { mutableStateOf(false) }
    val focusedFg = if (activeThemePreset == AppThemePreset.OBSIDIAN) Color.White else NavyDeep
    val finalFg = when {
        isFocused -> focusedFg
        selected -> Color.White
        else -> TextSecondary
    }

    TvSurface(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 1.dp) // all the entries have to fit without scrolling
            .onFocusChanged { isFocused = it.isFocused },
        shape = ClickableSurfaceDefaults.shape(shape = shape, focusedShape = shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) TurqAccent.copy(alpha = 0.55f) else NavyCardIdle,
            contentColor = if (selected) Color.White else TextSecondary,
            focusedContainerColor = RoyalGold,
            focusedContentColor = focusedFg
        ),
        border = ClickableSurfaceDefaults.border(
            border = if (selected) {
                Border(border = BorderStroke(2.dp, TurqBright), shape = shape)
            } else {
                Border(border = BorderStroke(1.dp, NavyBorder.copy(alpha = 0.8f)), shape = shape)
            },
            focusedBorder = Border(border = BorderStroke(2.5.dp, Color.White), shape = shape)
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.04f),
        glow = ClickableSurfaceDefaults.glow(
            focusedGlow = Glow(elevationColor = RoyalGold.copy(alpha = 0.5f), elevation = 10.dp)
        )
    ) {
        CompositionLocalProvider(LocalContentColor provides finalFg) {
            if (collapsed) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(35.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(imageVector = icon, contentDescription = label, tint = finalFg, modifier = Modifier.size(22.dp))
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(35.dp)
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(imageVector = icon, contentDescription = label, tint = finalFg, modifier = Modifier.size(20.dp))
                    Text(
                        text = label,
                        color = finalFg,
                        fontSize = 14.sp,
                        fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (!badge.isNullOrBlank()) {
                        Text(
                            text = badge,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = if (isFocused) focusedFg else RoyalGoldLight
                        )
                    }
                }
            }
        }
    }
}
