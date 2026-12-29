package com.chosenplayer.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chosenplayer.tv.FaultReport
import com.chosenplayer.tv.StartMode
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.ui.components.TvActionButton
import com.chosenplayer.tv.ui.theme.*
import kotlinx.coroutines.delay

/**
 * The first screen after the app closed by itself. Nothing is connected and nothing plays behind it,
 * so the report can be sent also when the app falls again at every start.
 */
@Composable
internal fun ClosedScreen(reason: String, report: FaultReport?, lang: String, onGoOn: (StartMode) -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(120)
        runCatching { first.requestFocus() }
    }
    Column(
        modifier = Modifier.fillMaxSize().background(NavyDeep).verticalScroll(rememberScrollState()).padding(horizontal = 40.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        DialogTitle(Loc.t("Chosen Player closed by itself last time", lang))
        DialogText(Loc.t(reason, lang), RoyalGoldLight)
        ButtonRow {
            TvActionButton(
                text = Loc.t("Go on", lang), accentColor = RoyalGold, contentColor = NavyDeep,
                modifier = Modifier.focusRequester(first), onClick = { onGoOn(StartMode.NOTHING_PLAYS) }
            )
            TvActionButton(text = Loc.t("Open without connecting to the server", lang), accentColor = NavySurface, onClick = { onGoOn(StartMode.WITHOUT_SERVER) })
        }
        DialogText(Loc.t("Closes again and again? Choose to open without connecting. The settings can be reached that way.", lang))
        if (report != null) {
            DialogText(Loc.t("Please send the report, it tells what has to be repaired. Open the page on the phone and download it. The user name, the password and the server address are not in it. The names of the channels are.", lang))
            if (report.url.isNotEmpty()) PhoneAddress(report.url, lang)
            else DialogText(Loc.t("The TV is not connected to a home network. Take a photo of the lines below.", lang))
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Column(modifier = Modifier.fillMaxWidth().background(NavyPanel, RoundedCornerShape(8.dp)).padding(8.dp)) {
                    report.lastLines.forEach {
                        Text(it, color = TextSecondary, fontSize = 9.sp, lineHeight = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
