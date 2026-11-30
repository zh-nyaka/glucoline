package org.universalcgm.core.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/*
 * One teal palette for every role (2026-11-30: «цветовая гамма сочетается друг с другом»).
 * Before, only primary/secondary/tertiary were set and every other role — background,
 * card surfaces, secondaryContainer (hints, selected chips, nav indicator) — fell back
 * to Material's baseline PURPLE, which clashed with the teal glucose line. Neutrals here
 * are teal-tinted greys; tertiary stays amber (warnings, demo series) as the one warm accent.
 */
private val Light = lightColorScheme(
    primary = Color(0xFF00696E),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFB4ECEF),
    onPrimaryContainer = Color(0xFF002022),
    inversePrimary = Color(0xFF80D4D9),
    secondary = Color(0xFF4A6365),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD3E8E9),
    onSecondaryContainer = Color(0xFF051F21),
    tertiary = Color(0xFF8A4F00),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFDCBE),
    onTertiaryContainer = Color(0xFF2C1600),
    background = Color(0xFFF4FBFA),
    onBackground = Color(0xFF161D1D),
    surface = Color(0xFFF4FBFA),
    onSurface = Color(0xFF161D1D),
    surfaceVariant = Color(0xFFDAE4E5),
    onSurfaceVariant = Color(0xFF3F4949),
    surfaceTint = Color(0xFF00696E),
    inverseSurface = Color(0xFF2B3232),
    inverseOnSurface = Color(0xFFECF2F1),
    outline = Color(0xFF6F7979),
    outlineVariant = Color(0xFFBEC8C9),
    surfaceBright = Color(0xFFF4FBFA),
    surfaceDim = Color(0xFFD5DBDB),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFEEF5F4),
    surfaceContainer = Color(0xFFE8EFEF),
    surfaceContainerHigh = Color(0xFFE3E9E9),
    surfaceContainerHighest = Color(0xFFDDE4E3),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF80D4D9),
    onPrimary = Color(0xFF003739),
    primaryContainer = Color(0xFF004F53),
    onPrimaryContainer = Color(0xFFB4ECEF),
    inversePrimary = Color(0xFF00696E),
    secondary = Color(0xFFB1CBCD),
    onSecondary = Color(0xFF1B3436),
    secondaryContainer = Color(0xFF324B4D),
    onSecondaryContainer = Color(0xFFCDE7E9),
    tertiary = Color(0xFFFFB870),
    onTertiary = Color(0xFF4A2800),
    tertiaryContainer = Color(0xFF693C00),
    onTertiaryContainer = Color(0xFFFFDCBE),
    background = Color(0xFF0E1415),
    onBackground = Color(0xFFDDE4E3),
    surface = Color(0xFF0E1415),
    onSurface = Color(0xFFDDE4E3),
    surfaceVariant = Color(0xFF3F4949),
    onSurfaceVariant = Color(0xFFBEC8C9),
    surfaceTint = Color(0xFF80D4D9),
    inverseSurface = Color(0xFFDDE4E3),
    inverseOnSurface = Color(0xFF2B3232),
    outline = Color(0xFF899393),
    outlineVariant = Color(0xFF3F4949),
    surfaceBright = Color(0xFF343A3A),
    surfaceDim = Color(0xFF0E1415),
    surfaceContainerLowest = Color(0xFF090F10),
    surfaceContainerLow = Color(0xFF161D1D),
    surfaceContainer = Color(0xFF1A2121),
    surfaceContainerHigh = Color(0xFF252B2B),
    surfaceContainerHighest = Color(0xFF2F3636),
)

@Composable
fun UniversalCgmTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (darkTheme) Dark else Light, content = content)
}

/** Per-source series colors. Always paired with a distinct glyph and text label. */
object SeriesColors {
    @Composable
    fun manual(): Color = MaterialTheme.colorScheme.primary

    @Composable
    fun demo(): Color = MaterialTheme.colorScheme.tertiary

    @Composable
    fun cgm(): Color = MaterialTheme.colorScheme.primary
}
