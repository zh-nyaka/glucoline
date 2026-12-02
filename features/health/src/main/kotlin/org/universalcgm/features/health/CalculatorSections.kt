@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package org.universalcgm.features.health
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.universalcgm.core.model.CarbKind
import org.universalcgm.core.model.CorrectionAdvisor
import org.universalcgm.core.model.FoodResponseAnalyzer
import org.universalcgm.core.model.GlucoseAdvice
import org.universalcgm.core.model.displayLabel
import org.universalcgm.core.model.formatAmount
import org.universalcgm.core.ui.ColorDot
import org.universalcgm.core.ui.DecimalField
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.ui.TreatmentColors
import org.universalcgm.core.ui.unitLabel
import kotlin.math.roundToInt

/**
 * «На еду» (owner request 2026-12-01: «более удобный калькулятор — сразу БЖУ указать и
 * посчитать тактику; в одном приёме разные по скорости углеводы»): the meal as PARTS — each
 * its carbs and speed, or a «Моя еда» dish — plus the protein & fat of the whole meal. The
 * dose and the strategy count everything together, from the current glucose and trend.
 */
@Composable
internal fun FoodSection(
    state: CalculatorState,
    now: CalculatorNow,
    est: CalculatorEstimates,
    english: Boolean,
    dishes: List<FoodResponseAnalyzer.Response> = emptyList(),
) {
    if (isLow(now)) return LowCard(english)
    if (dishes.isNotEmpty()) {
        Note(if (english) "Add from «My food»:" else "Добавить из «Моей еды»:")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            dishes.forEach { d ->
                FilterChip(
                    selected = state.parts.any { it.foodId == d.food.id },
                    onClick = { state.toggleFood(d.food) },
                    label = { Text(d.food.name, maxLines = 1) },
                    leadingIcon = { ColorDot(TreatmentColors.carbs(d.food.kind)) },
                )
            }
        }
    }
    state.parts.forEachIndexed { i, part ->
        MealPartRow(state, part, i, dishes, english)
    }
    OutlinedButton(onClick = state::addPart, modifier = Modifier.fillMaxWidth()) {
        Text(if (english) "+ more carbs (another speed)" else "+ ещё углеводы (другой скорости)")
    }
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
    if (state.carbRatio(est) <= 0) return Note(if (english) "Enter the carb ratio below." else "Введите УК в карточке ниже.")
    if (state.isfMgDl(est) <= 0) return Note(if (english) "Enter the ISF below." else "Введите ФЧИ в карточке ниже.")
    val plan = rememberInBackground(state.mealKey(), dishes, now, est, state.coefficients(est)) {
        state.mealPlan(now, est, dishes)
    }?.value ?: return
    // Owner request 2026-12-01: the counted tactic can be started right here, like a dish's.
    val canStart = state.insulinName(english) != null && state.activePlanRunning.not()
    MealPlanCard(plan, now, english, state.insulinName(english), onStart = if (canStart) ({ state.startPlan(plan, english) }) else null)
}

/** One part: its carbs and speed chips — or, for a dish, its name and the measured note. */
@Composable
private fun MealPartRow(
    state: CalculatorState,
    part: MealPartState,
    index: Int,
    dishes: List<FoodResponseAnalyzer.Response>,
    english: Boolean,
) {
    val dish = part.foodId?.let { id -> dishes.firstOrNull { it.food.id == id } }
    Row(verticalAlignment = Alignment.CenterVertically) {
        DecimalField(
            value = part.carbsText,
            onValueChange = { part.carbsText = it },
            label = (dish?.food?.name?.let { "$it, " } ?: "") + (if (english) "carbs, g" else "углеводы, г"),
            modifier = Modifier.weight(1f),
        )
        if (state.parts.size > 1 || part.carbsText.isNotBlank()) {
            IconButton(onClick = { state.removePart(part) }) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = if (english) "Remove part ${index + 1}" else "Убрать часть ${index + 1}",
                )
            }
        }
    }
    if (dish?.risePerGramMgDl != null) {
        Note(if (english) "Speed and strength from this dish's own measurements." else "Скорость и сила — по замерам этого блюда.")
    } else {
        // FlowRow: «быстрые / средние / медленные» wrap instead of clipping (owner report 2026-11-30).
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CarbKind.entries.forEach { k ->
                FilterChip(
                    selected = part.kind == k,
                    onClick = { part.kind = k },
                    label = { Text(k.displayLabel(english)) },
                    leadingIcon = { ColorDot(TreatmentColors.carbs(k)) },
                )
            }
        }
    }
}

/** «Коррекция»: by default current glucose → target, minus insulin on board. */
@Composable
internal fun CorrectionSection(
    state: CalculatorState,
    now: CalculatorNow,
    est: CalculatorEstimates,
    english: Boolean,
    dishes: List<FoodResponseAnalyzer.Response> = emptyList(),
) {
    if (isLow(now)) return LowCard(english)
    val unit = unitLabel(now.unit)
    DecimalField(
        value = state.dropText,
        onValueChange = { state.dropText = it },
        label = if (english) "Drop by, $unit (empty = to target)" else "Снизить на, $unit (пусто = до цели)",
        modifier = Modifier.fillMaxWidth(),
    )
    if (state.isfMgDl(est) <= 0) return Note(if (english) "Enter the ISF below." else "Введите ФЧИ в карточке ниже.")
    val computed = rememberInBackground(state.dropText, now, est, dishes, state.coefficients(est)) {
        state.correction(now, est, dishes)
    } ?: return
    val c = computed.value
        ?: return Note(if (english) "Glucose is at or below target — no correction needed." else "Глюкоза не выше цели — коррекция не нужна.")
    fun v(mgDl: Double) = "${GlucoseFormat.value(mgDl, now.unit)} $unit"
    val f = c.forecast
    val headline = when {
        f is CorrectionAdvisor.Decision.LowAhead ->
            if (english) "forecast: ${v(f.minMgDl)} in ~${f.inMinutes} min — don't add; ~${f.carbsGrams} g of fast carbs if it keeps falling"
            else "по прогнозу через ~${f.inMinutes} мин ${v(f.minMgDl)} — не добавляй; ~${f.carbsGrams} г быстрых углеводов, если продолжит падать"
        f is CorrectionAdvisor.Decision.Enough ->
            if (english) "forecast settles at ~${v(f.settledMgDl)} — wait, don't add" else "по прогнозу опустится до ~${v(f.settledMgDl)} — подожди, не добавляй"
        f is CorrectionAdvisor.Decision.WaitHigh ->
            if (english) "forecast stays at ~${v(f.settledMgDl)}, but more insulin now risks a low on the way — wait"
            else "по прогнозу останется ~${v(f.settledMgDl)}, но добавка сейчас — риск гипо по пути, подожди"
        f is CorrectionAdvisor.Decision.Add ->
            if (english) "forecast ~${v(f.settledMgDl)} → ~${v(f.settledWithMgDl)}" else "по прогнозу ~${v(f.settledMgDl)} → ~${v(f.settledWithMgDl)}"
        c.units <= 0.0 && c.iobUnits > 0 ->
            if (english) "insulin on board is enough — wait, don't add" else "инсулина на борту хватает — подожди, не добавляй"
        else -> (if (english) "to drop " else "чтобы снизить на ") + v(c.dropMgDl)
    }
    // Owner 2026-12-01: the dose is counted from the sensor; a sensor reading high overdoses.
    now.sensorCheck?.takeIf { it.sensorReadsHigh && c.units > 0 }?.let { check ->
        val pct = (check.relative * 100).roundToInt()
        Note(
            if (english) "The sensor read $pct% above your last meter check — confirm with a finger-stick before injecting."
            else "Сенсор показывал на $pct % выше последнего замера глюкометром — проверь пальцем, прежде чем колоть.",
            color = MaterialTheme.colorScheme.error,
        )
    }
    ResultCard(c.units, english, headline = headline) {
        if (c.automatic && now.freshGlucoseMgDl != null) {
            Note("${GlucoseFormat.value(now.freshGlucoseMgDl!!, now.unit)} → ${v(now.targetMgDl)}")
        }
        if (f != null) {
            Note(
                if (english) "Counts the insulin on board, food still absorbing and your basal's drift. Plain formula: ${formatAmount(c.rawUnits)} − ${formatAmount(roundTenth(c.iobUnits))} on board."
                else "С учётом инсулина на борту, еды, которая ещё всасывается, и дрейфа базала. По простой формуле: ${formatAmount(c.rawUnits)} − ${formatAmount(roundTenth(c.iobUnits))} на борту.",
            )
        } else if (c.iobUnits > 0.05) {
            Note(
                (if (english) "needed " else "нужно ") + formatAmount(c.rawUnits) +
                    (if (english) " − on board " else " − на борту ") + formatAmount(roundTenth(c.iobUnits)) + (if (english) " U" else " ЕД"),
            )
        }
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
