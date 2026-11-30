package org.universalcgm.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/**
 * ONE font size for every label of a strip (owner request 2026-11-30: «размер шрифта в
 * одном и том же блоке должен быть одинаковый»): the largest size from [maxSp] down to
 * [minSp] at which the LONGEST label still fits [slotWidth] — no label is clipped, no two
 * labels in one strip differ in size.
 *
 * The caller passes the slot width it KNOWS (strip width / item count minus the item's
 * own padding). An earlier version let each label report its slot after layout, but M3
 * Tab / NavigationBarItem measure their label slot by its content, so the slot shrank
 * with the text and every strip collapsed to [minSp] (Здоровье tabs at 10sp next to
 * Настройки tabs at 14sp).
 */
@Composable
fun uniformLabelSize(
    labels: List<String>,
    slotWidth: Dp,
    style: TextStyle,
    minSp: Int = 10,
    maxSp: Int = 14,
): TextUnit {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(labels, slotWidth, style, minSp, maxSp, density) {
        val limit = with(density) { slotWidth.roundToPx() }
        val sp = (maxSp downTo minSp).firstOrNull { size ->
            labels.all { measurer.measure(it, style.copy(fontSize = size.sp)).size.width <= limit }
        } ?: minSp
        sp.sp
    }
}
