package com.chosenplayer.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.window.DialogProperties
import com.chosenplayer.tv.FaultReport
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.ui.components.AppDialog
import com.chosenplayer.tv.ui.components.TvActionButton
import com.chosenplayer.tv.ui.theme.*
import kotlinx.coroutines.delay

/** The whole report goes to the phone. Its last lines are also here, for a photo of the screen. */
@Composable
internal fun FaultReportDialog(report: FaultReport, lang: String, onClose: () -> Unit) {
    val close = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(120)
        runCatching { close.requestFocus() }
    }
    AppDialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            modifier = Modifier
                .widthIn(min = 380.dp, max = 760.dp)
                .heightIn(max = 510.dp)
                .background(NavyPanel, RoundedCornerShape(18.dp))
                .border(2.dp, RoyalGold.copy(alpha = 0.85f), RoundedCornerShape(18.dp))
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            DialogTitle(Loc.t("Fault Report", lang))
            DialogText(Loc.t("Open the page on the phone, download the report and send it. The user name, the password and the server address are not in it. The names of the channels are.", lang))
            if (report.url.isNotEmpty()) PhoneAddress(report.url, lang)
            else DialogText(Loc.t("The TV is not connected to a home network. Take a photo of the lines below.", lang))
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Column(modifier = Modifier.fillMaxWidth().background(NavyDeep, RoundedCornerShape(8.dp)).padding(8.dp)) {
                    report.lastLines.forEach {
                        Text(it, color = TextSecondary, fontSize = 9.sp, lineHeight = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            ButtonRow {
                TvActionButton(text = Loc.t("Close", lang), accentColor = NavySurface, modifier = Modifier.focusRequester(close), onClick = onClose)
            }
        }
    }
}
