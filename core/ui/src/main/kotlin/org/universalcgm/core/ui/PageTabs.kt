package org.universalcgm.core.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

/**
 * The one tab strip every page uses (owner request 2026-11-30: «разделение на страницы
 * и табы понятно»): short single-line names; up to three tabs share the width, more
 * tabs scroll instead of truncating. Labels are [FitText] in the Material tab style
 * (labelLarge): a long name shrinks a step instead of spilling onto its neighbour
 * (owner report 2026-11-30: «табы здоровье и настройках чуть-чуть не влезают»).
 */
@Composable
fun PageTabs(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val tabs: @Composable () -> Unit = {
        labels.forEachIndexed { i, label ->
            Tab(
                selected = selected == i,
                onClick = { onSelect(i) },
                text = { FitText(label, style = MaterialTheme.typography.labelLarge) },
            )
        }
    }
    val index = selected.coerceIn(0, (labels.size - 1).coerceAtLeast(0))
    if (labels.size <= 3) {
        TabRow(selectedTabIndex = index, tabs = tabs)
    } else {
        ScrollableTabRow(selectedTabIndex = index, edgePadding = 0.dp, tabs = tabs)
    }
}
