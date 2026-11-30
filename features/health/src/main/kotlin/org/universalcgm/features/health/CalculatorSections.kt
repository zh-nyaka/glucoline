@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package org.universalcgm.features.health
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.universalcgm.core.model.CarbKind
import org.universalcgm.core.model.GlucoseAdvice
import org.universalcgm.core.model.displayLabel
import org.universalcgm.core.model.formatAmount
import org.universalcgm.core.ui.ColorDot
import org.universalcgm.core.ui.DecimalField
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.ui.TreatmentColors
import org.universalcgm.core.ui.unitLabel

/** «На еду»: grams + speed → the dose and when to eat, with the breakdown underneath. */
@Composable
internal fun FoodSection(state: CalculatorState, now: CalculatorNow, est: CalculatorEstimates, english: Boolean) {
    if (isLow(now)) return LowCard(english)
    DecimalField(
        value = state.carbsText,
        onValueChange = { state.carbsText = it },
        label = if (english) "Carbs, g" else "Углеводы, г",
        modifier = Modifier.fillMaxWidth(),
    )
    // FlowRow: «быстрые / средние / медленные» wrap to a second line instead of clipping
    // («медленные» was cut off — owner report 2026-11-30), the pattern ResearchSettings
    // already uses for its poll-interval chips.
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CarbKind.entries.forEach { k ->
            FilterChip(
                selected = state.carbKind == k,
                onClick = { state.carbKind = k },
                label = { Text(k.displayLabel(english)) },
                leadingIcon = { ColorDot(TreatmentColors.carbs(k)) },
            )
        }
    }
    if (state.carbRatio(est) <= 0) return Note(if (english) "Enter the carb ratio below." else "Введите УК в карточке ниже.")
    val r = state.foodDose(now, est, english) ?: return
    ResultCard(r.units, english, headline = if (english) "eat in ~${r.waitMinutes} min" else "ем через ~${r.waitMinutes} мин") {
        Note(
            (if (english) "food " else "еда ") + formatAmount(roundTenth(r.foodUnits)) +
                (if (r.correctionUnits + r.iobDeducted > 0.05) (if (english) " + correction " else " + коррекция ") + formatAmount(roundTenth(r.correctionUnits + r.iobDeducted)) else "") +
                (if (r.iobDeducted > 0.05) (if (english) " − on board " else " − на борту ") + formatAmount(roundTenth(r.iobDeducted)) else "") +
                (if (english) " U" else " ЕД"),
        )
        Note(
            state.insulinName(english)?.let { if (english) "Wait for $it (Settings → insulin)" else "Ожидание для: $it (Настройки → инсулин)" }
                ?: if (english) "No bolus insulin in Settings — wait as for a rapid analog" else "Болюсный инсулин не выбран в Настройках — ожидание как для ультракороткого",
        )
    }
}

/** «Коррекция»: by default current glucose → target, minus insulin on board. */
@Composable
internal fun CorrectionSection(state: CalculatorState, now: CalculatorNow, est: CalculatorEstimates, english: Boolean) {
    if (isLow(now)) return LowCard(english)
    val unit = unitLabel(now.unit)
    DecimalField(
        value = state.dropText,
        onValueChange = { state.dropText = it },
        label = if (english) "Drop by, $unit (empty = to target)" else "Снизить на, $unit (пусто = до цели)",
        modifier = Modifier.fillMaxWidth(),
    )
    if (state.isfMgDl(est) <= 0) return Note(if (english) "Enter the ISF below." else "Введите ФЧИ в карточке ниже.")
    val c = state.correction(now, est)
        ?: return Note(if (english) "Glucose is at or below target — no correction needed." else "Глюкоза не выше цели — коррекция не нужна.")
    val headline = if (c.units <= 0.0 && c.iobUnits > 0) {
        if (english) "insulin on board is enough — wait, don't add" else "инсулина на борту хватает — подожди, не добавляй"
    } else {
        (if (english) "to drop " else "чтобы снизить на ") + "${GlucoseFormat.value(c.dropMgDl, now.unit)} $unit"
    }
    ResultCard(c.units, english, headline = headline) {
        if (c.automatic && now.freshGlucoseMgDl != null) {
            Note(
                "${GlucoseFormat.value(now.freshGlucoseMgDl!!, now.unit)} → ${GlucoseFormat.value(now.targetMgDl, now.unit)} $unit",
            )
        }
        if (c.iobUnits > 0.05) {
            Note(
                (if (english) "needed " else "нужно ") + formatAmount(c.rawUnits) +
                    (if (english) " − on board " else " − на борту ") + formatAmount(roundTenth(c.iobUnits)) + (if (english) " U" else " ЕД"),
            )
        }
    }
}

/** «Белки и жиры» (FPU): the extra insulin for protein & fat and when it acts. */
@Composable
internal fun FatProteinSection(state: CalculatorState, est: CalculatorEstimates, english: Boolean) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DecimalField(
            value = state.proteinText,
            onValueChange = { state.proteinText = it },
            label = if (english) "Protein, g" else "Белки, г",
            modifier = Modifier.weight(1f),
        )
        DecimalField(
            value = state.fatText,
            onValueChange = { state.fatText = it },
            label = if (english) "Fat, g" else "Жиры, г",
            modifier = Modifier.weight(1f),
        )
    }
    val d = state.fatProtein(est) ?: return
    ResultCard(d.units, english, prefix = "+", headline = if (english) "after ${d.afterHours} h" else "через ${d.afterHours} ч") {
        Note(
            if (english) {
                "≈${"%.0f".format(d.hiddenCarbsGrams)} g late carbs · extended over ${d.durationHours} h (FPU ${"%.1f".format(d.fpu)})"
            } else {
                "≈${"%.0f".format(d.hiddenCarbsGrams)} г поздних углеводов · продлённо за ${d.durationHours} ч (FPU ${"%.1f".format(d.fpu)})"
            },
        )
    }
}

private fun isLow(now: CalculatorNow) = (now.freshGlucoseMgDl ?: Double.MAX_VALUE) < GlucoseAdvice.LOW_MG_DL

/** Below the hypo threshold: no dose — treat the low first (owner rule 2026-11-30). */
@Composable
private fun LowCard(english: Boolean) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Text(
            if (english) {
                "Glucose is low — treat it first: 15 g of glucose, recheck in 15 min. Calculate the dose once back in range."
            } else {
                "Глюкоза низкая — сначала купируй: 15 г глюкозы, перепроверь через 15 мин. Дозу считай, когда вернёшься в диапазон."
            },
            Modifier.padding(16.dp),
            style = MaterialTheme.typography.bodyLarge,
        )
    }
}

/** The result: the dose in large type, the main instruction, details below. */
@Composable
private fun ResultCard(
    units: Double,
    english: Boolean,
    headline: String,
    prefix: String = "",
    details: @Composable () -> Unit = {},
) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("$prefix${formatAmount(units)} ${if (english) "U" else "ЕД"}", style = MaterialTheme.typography.displaySmall)
            Text(headline, style = MaterialTheme.typography.titleMedium)
            details()
        }
    }
}

@Composable
internal fun Note(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = color)
}
