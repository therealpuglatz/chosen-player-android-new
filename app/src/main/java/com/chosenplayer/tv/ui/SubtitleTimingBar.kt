package com.chosenplayer.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.ui.components.TvActionButton
import com.chosenplayer.tv.ui.theme.*
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs

/** The marks keep the sign beside the number also inside Hebrew. */
internal fun delayText(delayMs: Long, lang: String): String {
    val sign = if (delayMs > 0L) "+" else if (delayMs < 0L) "-" else ""
    return "\u2066$sign${"%.1f".format(Locale.US, abs(delayMs) / 1000f)}\u2069 ${Loc.t("sec", lang)}"
}

/** At the top of the screen, so that the subtitles at the bottom are seen while they are moved. */
@Composable
internal fun SubtitleTimingBar(
    delayMs: Long,
    lang: String,
    onChange: (Long) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier
) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(60)
        runCatching { first.requestFocus() }
    }
    Column(
        modifier = modifier
            .padding(top = 18.dp)
            .background(NavyDeep.copy(alpha = 0.93f), RoundedCornerShape(14.dp))
            .border(1.5.dp, RoyalGold.copy(alpha = 0.75f), RoundedCornerShape(14.dp))
            .padding(horizontal = 18.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        Text("${Loc.t("Subtitle Timing", lang)}: ${delayText(delayMs, lang)}", color = RoyalGoldLight, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold)
        // Time runs from left to right in every language
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(Loc.t("Earlier", lang), color = Color.White, fontSize = 13.sp)
                TvActionButton(text = "-5", accentColor = NavySurface, onClick = { onChange(delayMs - 5_000L) })
                TvActionButton(text = "-0.5", accentColor = NavySurface, onClick = { onChange(delayMs - 500L) })
                TvActionButton(text = Loc.t("Reset", lang), accentColor = NavySurface, onClick = { onChange(0L) })
                TvActionButton(text = "+0.5", accentColor = NavySurface, modifier = Modifier.focusRequester(first), onClick = { onChange(delayMs + 500L) })
                TvActionButton(text = "+5", accentColor = NavySurface, onClick = { onChange(delayMs + 5_000L) })
                Text(Loc.t("Later", lang), color = Color.White, fontSize = 13.sp)
                TvActionButton(text = Loc.t("Done", lang), accentColor = TurqAccent, onClick = onDone)
            }
        }
    }
}
