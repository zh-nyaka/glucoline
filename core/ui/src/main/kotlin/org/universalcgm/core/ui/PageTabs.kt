package org.universalcgm.core.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Horizontal padding of one tab label — labels never touch the slot or screen edge. */
private val TabLabelPadding = 8.dp

/** Inset of the whole strip from the screen edges. */
private val StripInset = 8.dp

/**
 * The one tab strip every page and dialog uses (owner request 2026-11-30: «разделение на
 * страницы и табы понятно»): short single-line names in the Material tab style
 * (labelLarge). The tabs share the width whenever every label fits its equal slot at the
 * smallest allowed size — however many there are (owner report 2026-12-01: the four
 * Настройки tabs scrolled although they fit: the old rule scrolled from four tabs on, and
 * a scrollable tab is at least 90 dp wide). Only labels that truly don't fit scroll,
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
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    // The strip itself is inset too, so the outer labels and the indicator keep clear
    // of the screen edge («ничего не должно упираться в край экрана»).
    BoxWithConstraints(Modifier.padding(horizontal = StripInset)) {
        val slot = maxWidth / labels.size.coerceAtLeast(1) - TabLabelPadding * 2
        val fits = remember(labels, slot, style, density) {
            val limit = with(density) { slot.roundToPx() }
            labels.all { measurer.measure(it, style.copy(fontSize = MIN_LABEL_SP.sp)).size.width <= limit }
        }
        if (fits) {
            val size = uniformLabelSize(labels, slot, style, minSp = MIN_LABEL_SP, maxSp = style.fontSize.value.toInt())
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
        } else {
            ScrollableTabRow(selectedTabIndex = index, edgePadding = 0.dp, containerColor = Color.Transparent) {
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
}

/** The smallest label size before the strip gives up sharing the width and scrolls. */
private const val MIN_LABEL_SP = 11
