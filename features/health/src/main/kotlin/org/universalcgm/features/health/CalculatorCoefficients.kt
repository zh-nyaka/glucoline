package org.universalcgm.features.health

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.universalcgm.core.model.DawnPhenomenon
import org.universalcgm.core.model.GlucoseConversion
import org.universalcgm.core.model.TimeOfDaySegments
import org.universalcgm.core.ui.DecimalField
import java.time.LocalTime

/** Segment chips, the УК/ФЧИ fields and «Рассчитать по данным» (owner request 2026-11-27). */
@Composable
internal fun CoefficientsSection(state: CalculatorState, vm: HealthViewModel, english: Boolean) {
    // The 6-hour segment chips: current time preselected, the usable-event count visible.
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TimeOfDaySegments.SEGMENTS.forEachIndexed { i, seg ->
            val isfCount = vm.isfBySegment.getOrNull(i)?.count ?: 0
            val crCount = vm.carbRatioBySegment.getOrNull(i)?.count ?: 0
            FilterChip(
                selected = state.segmentIndex == i,
                onClick = { state.segmentIndex = i },
                label = { Text("${seg.label} · ${maxOf(isfCount, crCount)}") },
            )
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DecimalField(
            value = state.ratioText,
            onValueChange = { state.ratioText = it },
            label = if (english) "Carb ratio (g/U)" else "УК (г/ЕД)",
            modifier = Modifier.weight(1f),
        )
        DecimalField(
            value = state.isfText,
            onValueChange = { state.isfText = it },
            label = if (english) "ISF (mmol/L/U)" else "ФЧИ (ммоль/л/ЕД)",
            modifier = Modifier.weight(1f),
        )
    }
    // Owner request 2026-11-27: what УК and ФЧИ mean — a small note under the fields.
    NoteText(
        if (english) {
            "CR = grams of carbs covered by 1 U. ISF = how far 1 U drops glucose."
        } else {
            "УК = сколько грамм углеводов покрывает 1 ЕД. ФЧИ = на сколько ммоль/л опускает 1 ЕД."
        },
    )
    OutlinedButton(onClick = state::fillFromData, enabled = state.hasEstimates, modifier = Modifier.fillMaxWidth()) {
        Text(if (english) "Estimate from my data" else "Рассчитать по данным")
    }
    NoteText(segmentNote(state, english))
}

private fun segmentNote(state: CalculatorState, english: Boolean): String {
    if (!state.hasEstimates) return if (english) "no data yet — enter by hand" else "данных пока нет — введите вручную"
    val label = TimeOfDaySegments.SEGMENTS[state.segmentIndex].label
    val isf = state.segmentIsf
    if (isf?.median == null && state.segmentCarbRatio?.median == null) {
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
