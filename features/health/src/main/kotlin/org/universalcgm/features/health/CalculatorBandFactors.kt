package org.universalcgm.features.health

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.universalcgm.core.model.GlucoseBands
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.ui.DecimalField
import org.universalcgm.core.ui.unitLabel

/**
 * «Поправка на уровень глюкозы» (owner request 2026-11-30: «ФЧИ и УК могут меняться в
 * зависимости от текущего уровня глюкозы»): one factor per glucose band on the strength
 * of insulin — УК and ФЧИ are multiplied by it at that glucose. Blank = from the data
 * (shown below, per band, with the event count), else no change.
 */
@Composable
internal fun BandFactorsEditor(state: CalculatorState, est: CalculatorEstimates, now: CalculatorNow, english: Boolean) {
    Text(
        (if (english) "Correction for the glucose level, " else "Поправка на уровень глюкозы, ") + unitLabel(now.unit),
        style = MaterialTheme.typography.titleSmall,
    )
    GlucoseBands.BANDS.indices.chunked(2).forEach { pair ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            pair.forEach { i ->
                DecimalField(
                    value = state.bandTexts[i],
                    onValueChange = { state.editBand(i, it) },
                    label = "${bandLabel(i, now.unit)}: ×",
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
    NoteText(
        if (english) {
            "× on insulin strength at this glucose: 0.8 = 1 U works 20% weaker (CR and ISF × 0.8). Blank = from your data."
        } else {
            "× к силе инсулина при такой глюкозе: 0,8 = 1 ЕД действует на 20% слабее (УК и ФЧИ × 0,8). Пусто — по вашим данным."
        },
    )
    NoteText(dataLine(est, now.unit, english))
}

/** «< 7», «7–10», «10–14», «≥ 14» in the display unit (whole numbers — the band edges are). */
internal fun bandLabel(i: Int, unit: GlucoseUnit): String {
    val b = GlucoseBands.BANDS[i]
    fun v(mgDl: Double) = "%.0f".format(unit.fromMgDl(mgDl))
    return when {
        b.fromMgDl <= 0.0 -> "< ${v(b.toMgDl)}"
        b.toMgDl.isInfinite() -> "≥ ${v(b.fromMgDl)}"
        else -> "${v(b.fromMgDl)}–${v(b.toMgDl)}"
    }
}

/** «по данным: < 7 — мало (1) · 7–10 ×1,00 (5) · …» — the ФЧИ band factors from correction tests. */
private fun dataLine(est: CalculatorEstimates, unit: GlucoseUnit, english: Boolean): String {
    if (est.isfBands.isEmpty()) return if (english) "From data: no events yet." else "По данным: событий пока нет."
    val parts = GlucoseBands.BANDS.indices.map { i ->
        val b = est.isfBands.getOrNull(i)
        val f = b?.factor
        bandLabel(i, unit) + " " + if (f != null) "×${"%.2f".format(f)} (${b.count})" else (if (english) "few (${b?.count ?: 0})" else "мало (${b?.count ?: 0})")
    }
    return (if (english) "From data (ISF): " else "По данным (ФЧИ): ") + parts.joinToString(" · ")
}
