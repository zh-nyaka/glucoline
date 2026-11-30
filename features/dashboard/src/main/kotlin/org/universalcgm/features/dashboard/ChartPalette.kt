package org.universalcgm.features.dashboard

import androidx.compose.ui.graphics.Color

/**
 * The action-curve color palettes (owner feature 2026-11-26): one color per entry,
 * bolus and basal never merged; the palettes cycle when entries outnumber colors.
 */
/** Insulin curve palette (shared with the legend lines under the chart). */
internal val InsulinCurveColors = listOf(
    Color(0xFF7C4DFF), // violet
    Color(0xFF00897B), // teal
    Color(0xFFFF7043), // orange
    Color(0xFF3949AB), // indigo
    Color(0xFFD81B60), // pink
    Color(0xFF43A047), // green
    Color(0xFF00ACC1), // cyan
    Color(0xFF8D6E63), // brown
    Color(0xFF5C6BC0),
    Color(0xFFF06292),
    Color(0xFF26A69A),
    Color(0xFF7CB342),
    Color(0xFFFFB300),
    Color(0xFF9575CD),
)

/** Carb curve palette (fast/medium/slow), shared with the legend. */
internal val CarbCurveColors = listOf(
    Color(0xFFEF6C00), // orange — fast
    Color(0xFFF9A825), // amber — medium
    Color(0xFF558B2F), // olive — slow
)
