package org.universalcgm.core.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** Horizontal padding of one tab label — labels never touch the slot or screen edge. */
private val TabLabelPadding = 8.dp

/** Inset of the whole strip from the screen edges. */
private val StripInset = 8.dp

/**
 * The one tab strip every page and dialog uses (owner request 2026-11-30: «разделение на
 * страницы и табы понятно»): short single-line names in the Material tab style
 * (labelLarge). Up to three tabs share the width; more tabs scroll instead of truncating,
 * with the first tab inset from the screen edge. The strip is transparent so it sits on
 * whatever surface holds it — page or dialog — without a block of its own color.
 *
 * Every label in the strip is the SAME size (owner: «размер шрифта в одном и том же блоке
 * должен быть одинаковый»): in equal slots the size is the largest that fits the longest
 * label ([uniformLabelSize]), so the Здоровье and Настройки strips read alike.
 */
@Composable
fun PageTabs(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val index = selected.coerceIn(0, (labels.size - 1).coerceAtLeast(0))
    val style = MaterialTheme.typography.labelLarge
    if (labels.size <= 3) {
        // The strip itself is inset too, so the outer labels and the indicator keep clear
        // of the screen edge («ничего не должно упираться в край экрана»).
        BoxWithConstraints(Modifier.padding(horizontal = StripInset)) {
            val slot = maxWidth / labels.size.coerceAtLeast(1) - TabLabelPadding * 2
            val size = uniformLabelSize(labels, slot, style, minSp = 11, maxSp = style.fontSize.value.toInt())
            TabRow(selectedTabIndex = index, containerColor = Color.Transparent) {
                labels.forEachIndexed { i, label ->
                    Tab(selected = index == i, onClick = { onSelect(i) }) {
                        Text(
                            label,
                            style = style.copy(fontSize = size),
                            maxLines = 1,
                            softWrap = false,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = TabLabelPadding, vertical = 14.dp),
                        )
                    }
                }
            }
        }
    } else {
        ScrollableTabRow(
            selectedTabIndex = index,
            modifier = Modifier.padding(horizontal = StripInset),
            edgePadding = 0.dp,
            containerColor = Color.Transparent,
        ) {
            labels.forEachIndexed { i, label ->
                Tab(
                    selected = index == i,
                    onClick = { onSelect(i) },
                    text = { Text(label, style = style, maxLines = 1, softWrap = false) },
                )
            }
        }
    }
}
