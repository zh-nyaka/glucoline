@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package org.universalcgm.features.health
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.universalcgm.core.database.currentLanguage
import org.universalcgm.core.model.formatAmount
import org.universalcgm.core.ui.FirstTimeHint
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.ui.ScreenScaffold
import org.universalcgm.core.ui.unitLabel

/**
 * «Калькулятор» — its own page (owner request 2026-11-30). Top to bottom in the order
 * you need it: what is true NOW (glucose, trend, insulin on board, target), WHAT to
 * calculate (food / correction / protein & fat), the RESULT right under the input, and
 * the УК/ФЧИ in one line that opens for editing.
 */
@Composable
fun CalculatorScreen(viewModel: CalculatorViewModel) {
    val english = currentLanguage(LocalContext.current) == "en"
    val state = rememberCalculatorState(viewModel)
    val now by viewModel.now.collectAsStateWithLifecycle()
    val est by viewModel.estimates.collectAsStateWithLifecycle()
    LaunchedEffect(now.unit) { state.syncIsfText(now.unit) }
    val cycleOn by viewModel.cycle.enabled.collectAsStateWithLifecycle()
    val cycleDay by viewModel.cycle.day.collectAsStateWithLifecycle()
    LaunchedEffect(est, state.segmentIndex, cycleOn, cycleDay) { if (state.fromData) state.fillFromData(est, now.unit) }

    ScreenScaffold(title = if (english) "Calculator" else "Калькулятор") { padding ->
        Column(
            Modifier.padding(padding).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FirstTimeHint(
                "calculator",
                if (english) {
                    "Pick what to calculate, enter the numbers — the dose appears right below. Current glucose and insulin on board are taken into account automatically. Carb ratio and ISF are in the bottom card: estimated from your data or typed by hand (remembered)."
                } else {
                    "Выберите, что считать, введите числа — доза появится сразу под ними. Текущая глюкоза и инсулин на борту учитываются сами. УК и ФЧИ — в карточке внизу: по вашим данным или вручную (запоминаются)."
                },
            )
            NowCard(now, english)
            // FlowRow: the three mode chips wrap instead of clipping («Белки и жиры» does
            // not fit one row on a narrow screen — owner report 2026-11-30).
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CalcMode.entries.forEach { m ->
                    FilterChip(
                        selected = state.mode == m,
                        onClick = { state.mode = m },
                        label = { Text(modeLabel(m, english), maxLines = 1) },
                    )
                }
            }
            when (state.mode) {
                CalcMode.FOOD -> FoodSection(state, now, est, english)
                CalcMode.CORRECTION -> CorrectionSection(state, now, est, english)
                CalcMode.FAT_PROTEIN -> FatProteinSection(state, est, english)
            }
            CoefficientsCard(state, viewModel, now, est, english)
        }
    }
}

private fun modeLabel(m: CalcMode, english: Boolean) = when (m) {
    CalcMode.FOOD -> if (english) "Food" else "На еду"
    CalcMode.CORRECTION -> if (english) "Correction" else "Коррекция"
    CalcMode.FAT_PROTEIN -> if (english) "Protein & fat" else "Белки и жиры"
}

/** Сейчас 8,3 ммоль/л ↗ · на борту 1,5 ЕД · цель 6,9 — the inputs nobody has to type. */
@Composable
private fun NowCard(now: CalculatorNow, english: Boolean) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val unit = unitLabel(now.unit)
            val glucose = now.freshGlucoseMgDl
            Text(
                if (glucose != null) {
                    "${if (english) "Now" else "Сейчас"} ${GlucoseFormat.value(glucose, now.unit)} $unit ${trendArrow(now.trendMgDlPerMin)}"
                } else if (english) {
                    "No fresh CGM value — the dose is counted without a correction"
                } else {
                    "Нет свежей глюкозы CGM — доза считается без коррекции"
                },
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                (if (english) "Insulin on board " else "На борту ") + "${formatAmount(roundTenth(now.iobUnits))} ${if (english) "U" else "ЕД"} · " +
                    (if (english) "target " else "цель ") + "${GlucoseFormat.value(now.targetMgDl, now.unit)} $unit",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

internal fun trendArrow(trend: Double?): String = when {
    trend == null -> ""
    trend >= 2.0 -> "↑"
    trend >= 1.0 -> "↗"
    trend <= -2.0 -> "↓"
    trend <= -1.0 -> "↘"
    else -> "→"
}

internal fun roundTenth(v: Double): Double = kotlin.math.round(v * 10) / 10
