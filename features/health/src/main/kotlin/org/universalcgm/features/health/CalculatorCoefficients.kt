@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package org.universalcgm.features.health

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.universalcgm.core.model.DawnPhenomenon
import org.universalcgm.core.model.GlucoseConversion
import org.universalcgm.core.model.TimeOfDaySegments
import org.universalcgm.core.ui.DecimalField
import org.universalcgm.core.ui.unitLabel
import java.time.LocalTime

/**
 * УК/ФЧИ in ONE line — «УК 10 г/ЕД · ФЧИ 2,0 ммоль/л/ЕД · по данным, утро» — with
 * «Изменить» opening the editor: time-of-day chips, the fields, «Рассчитать по данным»,
 * the dawn note and the cycle (owner request 2026-11-30: the calculator first, settings
 * out of the way).
 */
@Composable
internal fun CoefficientsCard(
    state: CalculatorState,
    vm: CalculatorViewModel,
    now: CalculatorNow,
    est: CalculatorEstimates,
    english: Boolean,
) {
    val unit = unitLabel(now.unit)
    val segment = TimeOfDaySegments.SEGMENTS[state.segmentIndex].label
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        (if (english) "CR " else "УК ") + state.ratioText.ifBlank { "—" } + (if (english) " g/U · ISF " else " г/ЕД · ФЧИ ") +
                            state.isfText.ifBlank { "—" } + " $unit/${if (english) "U" else "ЕД"}",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    NoteText(
                        if (state.fromData) {
                            (if (english) "from your data · " else "по вашим данным · ") + segment
                        } else {
                            if (english) "entered by hand" else "введены вручную"
                        },
                    )
                }
                TextButton(onClick = { state.editingCoefficients = !state.editingCoefficients }) {
                    Text(
                        if (state.editingCoefficients) {
                            if (english) "Done" else "Готово"
                        } else {
                            if (english) "Change" else "Изменить"
                        },
                    )
                }
            }
            if (state.editingCoefficients) CoefficientsEditor(state, vm, now, est, english)
        }
    }
}

@Composable
private fun CoefficientsEditor(
    state: CalculatorState,
    vm: CalculatorViewModel,
    now: CalculatorNow,
    est: CalculatorEstimates,
    english: Boolean,
) {
    // The 6-hour segment chips: current time preselected, the usable-event count visible.
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TimeOfDaySegments.SEGMENTS.forEachIndexed { i, seg ->
            val count = maxOf(est.isfBySegment.getOrNull(i)?.count ?: 0, est.carbRatioBySegment.getOrNull(i)?.count ?: 0)
            FilterChip(
                selected = state.segmentIndex == i,
                onClick = { state.segmentIndex = i },
                label = { Text("${seg.label} · $count") },
            )
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DecimalField(
            value = state.ratioText,
            onValueChange = state::editRatio,
            label = if (english) "CR, g/U" else "УК, г/ЕД",
            modifier = Modifier.weight(1f),
        )
        DecimalField(
            value = state.isfText,
            onValueChange = { state.editIsf(it, now.unit) },
            label = (if (english) "ISF, " else "ФЧИ, ") + unitLabel(now.unit) + (if (english) "/U" else "/ЕД"),
            modifier = Modifier.weight(1f),
        )
    }
    NoteText(
        if (english) {
            "CR = grams of carbs covered by 1 U. ISF = how far 1 U drops glucose. Typed values are remembered."
        } else {
            "УК = сколько грамм углеводов покрывает 1 ЕД. ФЧИ = на сколько опускает 1 ЕД. Введённое вручную запоминается."
        },
    )
    BandFactorsEditor(state, est, now, english)
    val hasEstimates = est.carbRatio != null || est.isfMgDl != null
    OutlinedButton(onClick = { state.fillFromData(est, now.unit) }, enabled = hasEstimates, modifier = Modifier.fillMaxWidth()) {
        Text(if (english) "Estimate from my data" else "Рассчитать по данным")
    }
    NoteText(segmentNote(state, est, hasEstimates, english))
    // Owner request 2026-12-15: the cycle and the dawn note moved to the «Базал» tab —
    // here they buried the calculation behind a wall of configuration.
}

private fun segmentNote(state: CalculatorState, est: CalculatorEstimates, hasEstimates: Boolean, english: Boolean): String {
    if (!hasEstimates) return if (english) "no data yet — enter by hand" else "данных пока нет — введите вручную"
    val label = TimeOfDaySegments.SEGMENTS[state.segmentIndex].label
    val isf = est.isfBySegment.getOrNull(state.segmentIndex)
    if (isf?.median == null && est.carbRatioBySegment.getOrNull(state.segmentIndex)?.median == null) {
        return if (english) "$label: no events — overall estimates" else "$label: событий нет — общие оценки"
    }
    val few = (isf?.count ?: 0) < 3
    return if (english) {
        "$label: segment medians" + if (few) " (few events)" else ""
    } else {
        "$label: медианы сегмента" + if (few) " (мало событий)" else ""
    }
}

/** Dawn phenomenon (owner request 2026-11-27): the data-driven 03→08 rise, plus the
 * morning-sensitivity note while in the dawn window. */
@Composable
internal fun DawnNote(dawn: DawnPhenomenon.Result, english: Boolean) {
    val rise = dawn.medianRiseMgDl
    if (rise == null && !DawnPhenomenon.inDawnWindow(LocalTime.now().hour)) return
    val text = if (rise == null) {
        if (english) "Dawn window (4–9 h): morning sensitivity is often lower."
        else "Окно феномена рассвета (4–9 ч): утром чувствительность часто ниже."
    } else {
        val mmol = "%.1f".format(GlucoseConversion.mgDlToMmol(rise))
        if (english) {
            "Dawn phenomenon: 3→8 h rise +$mmol mmol/L" +
                (if (dawn.present) " — mornings are less sensitive" else " — mild") + " (${dawn.nights.size} nights)."
        } else {
            "Феномен рассвета: подъём 3→8 ч +$mmol ммоль/л" +
                (if (dawn.present) " — утром чувствительность ниже" else " — слабый") + " (${dawn.nights.size} ночей)."
        }
    }
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = if (dawn.present) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun NoteText(text: String) {
    Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
