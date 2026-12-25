package com.chosenplayer.tv.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chosenplayer.tv.ui.components.TvActionButton
import com.chosenplayer.tv.ui.theme.*
import java.util.Locale

private val CLEAN_YEAR_REGEX = Regex("\\b((?:19|20)\\d{2})\\b")

internal fun formatCleanYear(raw: String): String {
    if (raw.isBlank()) return ""
    return CLEAN_YEAR_REGEX.find(raw)?.groupValues?.getOrNull(1).orEmpty()
}

internal fun formatCleanRating(raw: String): String {
    val s = raw.trim()
    if (s.isEmpty() || s.equals("N/A", true) || s == "0" || s == "0.0") return ""
    val num = s.toDoubleOrNull()
    if (num != null) {
        if (num <= 0.0 || num > 10.0) return ""
        return String.format(Locale.US, "%.1f", num)
    }
    return if (s.length <= 4) s else ""
}

/** Keeps a name in one piece: "HD" at its end would otherwise move to the other side of the hour that follows. */
internal fun isolated(name: String): String = "\u2068$name\u2069"

@Composable
internal fun EmptyStatePrompt(message: String, buttonText: String, onClick: () -> Unit) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(message, color = TextSecondary, fontSize = 15.sp)
            TvActionButton(
                text = buttonText,
                accentColor = RoyalGold,
                contentColor = NavyDeep,
                modifier = Modifier.focusSpot("empty", start = true),
                onClick = onClick
            )
        }
    }
}
