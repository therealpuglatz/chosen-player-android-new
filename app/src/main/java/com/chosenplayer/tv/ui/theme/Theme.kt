package com.chosenplayer.tv.ui.theme

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

data class AppColorPalette(
    val bgDeep: Color,
    val bgMain: Color,
    val bgPanel: Color,
    val bgSurface: Color,
    val cardIdle: Color,
    val border: Color,
    val accentPrimary: Color,
    val accentPrimaryLight: Color,
    val accentPrimaryDark: Color,
    val accentSecondary: Color,
    val accentSecondaryBright: Color,
    val focusedSurface: Color,
    val pressedSurface: Color,
    val selectedSurface: Color,
    val epgPanelBg: Color,
    val epgPanelFocusedBg: Color,
    val splashTop: Color,
    val splashMid: Color,
    val splashEdge: Color,
    val sportsAccent: Color,
    val textPrimary: Color = Color(0xFFFFFFFF),
    val textSecondary: Color = Color(0xFFEDF4FA),
    val textMuted: Color = Color(0xFFC8DAE8)
)

enum class AppThemePreset(
    val id: String,
    val titleEn: String,
    val titleHe: String,
    val subtitleEn: String,
    val subtitleHe: String,
    val swatches: List<Color>,
    val palette: AppColorPalette
) {
    OBSIDIAN(
        id = "obsidian",
        titleEn = "Obsidian (Vesper Dark)",
        titleHe = "אובסידיאן (כהה בסגנון Vesper)",
        subtitleEn = "Charcoal Graphite & Crimson Glow",
        subtitleHe = "גרפיט כהה קריא במיוחד והדגשות ארגמן",
        swatches = listOf(Color(0xFF12141B), Color(0xFF262A38), Color(0xFFE1485C)),
        palette = AppColorPalette(
            bgDeep = Color(0xFF0B0D12),
            bgMain = Color(0xFF12141C),
            bgPanel = Color(0xFF1B1E29),
            bgSurface = Color(0xFF262B3A),
            cardIdle = Color(0xFF202432),
            border = Color(0xFF3E455C),
            accentPrimary = Color(0xFFE54D62),
            accentPrimaryLight = Color(0xFFFF96A4),
            accentPrimaryDark = Color(0xFFB32A3E),
            accentSecondary = Color(0xFFE54D62),
            accentSecondaryBright = Color(0xFFFFB2BC),
            focusedSurface = Color(0xFF362834),
            pressedSurface = Color(0xFF472E3B),
            selectedSurface = Color(0xFF3F1E2A),
            epgPanelBg = Color(0xFF161922),
            epgPanelFocusedBg = Color(0xFF24202C),
            splashTop = Color(0xFF24141C),
            splashMid = Color(0xFF141118),
            splashEdge = Color(0xFF090A0E),
            sportsAccent = Color(0xFFF59E0B),
            textPrimary = Color(0xFFFFFFFF),
            textSecondary = Color(0xFFEDF0F8),
            textMuted = Color(0xFFB5BCD0)
        )
    ),
    CORONATION(
        id = "coronation",
        titleEn = "Coronation (Default)",
        titleHe = "הכתרה (ברירת מחדל)",
        subtitleEn = "Slate Teal & Royal Gold",
        subtitleHe = "טורקיז-צפחה וזהב מלכותי",
        swatches = listOf(Color(0xFF273947), Color(0xFF17A59D), Color(0xFFF6CE6E)),
        palette = AppColorPalette(
            bgDeep = Color(0xFF1E2D38),
            bgMain = Color(0xFF273947),
            bgPanel = Color(0xFF314657),
            bgSurface = Color(0xFF3B5468),
            cardIdle = Color(0xFF364D60),
            border = Color(0xFF5D7B94),
            accentPrimary = Color(0xFFF6CE6E),
            accentPrimaryLight = Color(0xFFFEE8A6),
            accentPrimaryDark = Color(0xFFD4A742),
            accentSecondary = Color(0xFF17A59D),
            accentSecondaryBright = Color(0xFF67F3DF),
            focusedSurface = Color(0xFF4B6B85),
            pressedSurface = Color(0xFF567996),
            selectedSurface = Color(0xFF21626E),
            epgPanelBg = Color(0xFF223342),
            epgPanelFocusedBg = Color(0xFF283E50),
            splashTop = Color(0xFF283E52),
            splashMid = Color(0xFF1A2A38),
            splashEdge = Color(0xFF0E1720),
            sportsAccent = Color(0xFFF59E0B)
        )
    ),
    LAKERS(
        id = "lakers",
        titleEn = "LA Lakers",
        titleHe = "לוס אנג׳לס לייקרס",
        subtitleEn = "Showtime Purple & Gold",
        subtitleHe = "סגול וצהוב-זהב",
        swatches = listOf(Color(0xFF3B1F6E), Color(0xFF6D3BB8), Color(0xFFFDB927)),
        palette = AppColorPalette(
            bgDeep = Color(0xFF21123D),
            bgMain = Color(0xFF2E1A54),
            bgPanel = Color(0xFF3C236B),
            bgSurface = Color(0xFF4C2E85),
            cardIdle = Color(0xFF432878),
            border = Color(0xFF8A68CC),
            accentPrimary = Color(0xFFFDB927),
            accentPrimaryLight = Color(0xFFFFE082),
            accentPrimaryDark = Color(0xFFC98B0C),
            accentSecondary = Color(0xFF7C3AED),
            accentSecondaryBright = Color(0xFFFDE047),
            focusedSurface = Color(0xFF623EA6),
            pressedSurface = Color(0xFF724BB8),
            selectedSurface = Color(0xFF5E319E),
            epgPanelBg = Color(0xFF28164A),
            epgPanelFocusedBg = Color(0xFF361F63),
            splashTop = Color(0xFF4C248A),
            splashMid = Color(0xFF2E1657),
            splashEdge = Color(0xFF180B30),
            sportsAccent = Color(0xFFFDB927),
            textSecondary = Color(0xFFF5EEFF),
            textMuted = Color(0xFFD8C7F5)
        )
    ),
    BARCELONA(
        id = "barcelona",
        titleEn = "FC Barcelona",
        titleHe = "ברצלונה (בלאוגרנה)",
        subtitleEn = "Blaugrana Blue, Purple-Garnet & Gold",
        subtitleHe = "כחול, סגול-בורדו וזהב",
        swatches = listOf(Color(0xFF16326E), Color(0xFFA50044), Color(0xFFEDBB00)),
        palette = AppColorPalette(
            bgDeep = Color(0xFF112046),
            bgMain = Color(0xFF182E61),
            bgPanel = Color(0xFF223D7A),
            bgSurface = Color(0xFF2D4B8F),
            cardIdle = Color(0xFF274482),
            border = Color(0xFF6B84C2),
            accentPrimary = Color(0xFFEDBB00),
            accentPrimaryLight = Color(0xFFFFE066),
            accentPrimaryDark = Color(0xFFC29600),
            accentSecondary = Color(0xFFA50044),
            accentSecondaryBright = Color(0xFFFF6B9D),
            focusedSurface = Color(0xFF5D2963),
            pressedSurface = Color(0xFF733078),
            selectedSurface = Color(0xFF7A1449),
            epgPanelBg = Color(0xFF192854),
            epgPanelFocusedBg = Color(0xFF2A265E),
            splashTop = Color(0xFF283A7A),
            splashMid = Color(0xFF2B1B4C),
            splashEdge = Color(0xFF0E1736),
            sportsAccent = Color(0xFFEDBB00),
            textSecondary = Color(0xFFEEF3FF),
            textMuted = Color(0xFFC8D6F5)
        )
    ),
    OLIVE_PLUM(
        id = "olive_plum",
        titleEn = "Olive & Plum",
        titleHe = "זית ושזיף",
        subtitleEn = "Warm Olive Green & Rich Plum",
        subtitleHe = "ירוק זית חמים ושזיף עמוק",
        swatches = listOf(Color(0xFF3D4F35), Color(0xFF7B336B), Color(0xFFE8C87A)),
        palette = AppColorPalette(
            bgDeep = Color(0xFF202A1D),
            bgMain = Color(0xFF2C3927),
            bgPanel = Color(0xFF384832),
            bgSurface = Color(0xFF46593E),
            cardIdle = Color(0xFF3F5138),
            border = Color(0xFF7E9474),
            accentPrimary = Color(0xFFE8C87A),
            accentPrimaryLight = Color(0xFFF8E6B0),
            accentPrimaryDark = Color(0xFFC4A252),
            accentSecondary = Color(0xFF7B336B),
            accentSecondaryBright = Color(0xFFE69BD4),
            focusedSurface = Color(0xFF61365A),
            pressedSurface = Color(0xFF75406C),
            selectedSurface = Color(0xFF6B2D5D),
            epgPanelBg = Color(0xFF293325),
            epgPanelFocusedBg = Color(0xFF3A3442),
            splashTop = Color(0xFF424E3B),
            splashMid = Color(0xFF382738),
            splashEdge = Color(0xFF1A2118),
            sportsAccent = Color(0xFFE8A948),
            textSecondary = Color(0xFFF4F7F0),
            textMuted = Color(0xFFD2DEC9)
        )
    ),
    EMERALD_GOLD(
        id = "emerald_gold",
        titleEn = "Emerald & Gold",
        titleHe = "אמרלד וזהב",
        subtitleEn = "Forest Emerald & Bright Gold",
        subtitleHe = "ירוק אמרלד וזהב בוהק",
        swatches = listOf(Color(0xFF193C31), Color(0xFF10B981), Color(0xFFF5C542)),
        palette = AppColorPalette(
            bgDeep = Color(0xFF122B23),
            bgMain = Color(0xFF193B30),
            bgPanel = Color(0xFF224D3F),
            bgSurface = Color(0xFF2C6150),
            cardIdle = Color(0xFF275747),
            border = Color(0xFF5A9682),
            accentPrimary = Color(0xFFF5C542),
            accentPrimaryLight = Color(0xFFFEE799),
            accentPrimaryDark = Color(0xFFCA9B1E),
            accentSecondary = Color(0xFF10B981),
            accentSecondaryBright = Color(0xFF6EE7B7),
            focusedSurface = Color(0xFF357561),
            pressedSurface = Color(0xFF418A73),
            selectedSurface = Color(0xFF196E55),
            epgPanelBg = Color(0xFF18362C),
            epgPanelFocusedBg = Color(0xFF224A3D),
            splashTop = Color(0xFF225444),
            splashMid = Color(0xFF16382D),
            splashEdge = Color(0xFF0C2019),
            sportsAccent = Color(0xFFF5C542),
            textSecondary = Color(0xFFECFDF5),
            textMuted = Color(0xFFC2E5D8)
        )
    );

    fun displayTitle(lang: String): String = if (lang.equals("he", true)) titleHe else titleEn
    fun displaySubtitle(lang: String): String = if (lang.equals("he", true)) subtitleHe else subtitleEn

    companion object {
        fun fromId(id: String?): AppThemePreset =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: CORONATION
    }
}

var activeThemePreset by mutableStateOf(AppThemePreset.CORONATION)
    private set

fun applyAppThemePreset(themeId: String?) {
    activeThemePreset = AppThemePreset.fromId(themeId)
}

// Reactive palette getters — every composable reading these updates immediately on theme change!
val NavyDeep: Color get() = activeThemePreset.palette.bgDeep
val NavyMain: Color get() = activeThemePreset.palette.bgMain
val NavyPanel: Color get() = activeThemePreset.palette.bgPanel
val NavySurface: Color get() = activeThemePreset.palette.bgSurface
val NavyCardIdle: Color get() = activeThemePreset.palette.cardIdle
val NavyBorder: Color get() = activeThemePreset.palette.border

val RoyalGold: Color get() = activeThemePreset.palette.accentPrimary
val RoyalGoldLight: Color get() = activeThemePreset.palette.accentPrimaryLight
val RoyalGoldDark: Color get() = activeThemePreset.palette.accentPrimaryDark

val TurqAccent: Color get() = activeThemePreset.palette.accentSecondary
val TurqBright: Color get() = activeThemePreset.palette.accentSecondaryBright
val FocusBg: Color get() = activeThemePreset.palette.focusedSurface
val PressedBg: Color get() = activeThemePreset.palette.pressedSurface
val SelectedBg: Color get() = activeThemePreset.palette.selectedSurface
val EpgPanelBg: Color get() = activeThemePreset.palette.epgPanelBg
val EpgPanelFocusedBg: Color get() = activeThemePreset.palette.epgPanelFocusedBg

val SportsOrange: Color get() = activeThemePreset.palette.sportsAccent
val DangerRed = Color(0xFFEF4444)

val TextPrimary: Color get() = activeThemePreset.palette.textPrimary
val TextSecondary: Color get() = activeThemePreset.palette.textSecondary
val TextMuted: Color get() = activeThemePreset.palette.textMuted

@Composable
fun ChosenPlayerTheme(
    themeId: String = activeThemePreset.id,
    content: @Composable () -> Unit
) {
    val preset = AppThemePreset.fromId(themeId)
    if (activeThemePreset != preset) {
        activeThemePreset = preset
    }
    val p = preset.palette
    val colors = darkColorScheme(
        primary = p.accentPrimary,
        onPrimary = p.bgDeep,
        secondary = p.accentSecondary,
        onSecondary = Color.White,
        background = p.bgMain,
        onBackground = p.textPrimary,
        surface = p.bgPanel,
        onSurface = p.textPrimary,
        surfaceVariant = p.bgSurface,
        onSurfaceVariant = p.textMuted,
        outline = p.border,
        error = DangerRed
    )
    MaterialTheme(colorScheme = colors) {
        CompositionLocalProvider(LocalContentColor provides p.textPrimary) {
            content()
        }
    }
}
