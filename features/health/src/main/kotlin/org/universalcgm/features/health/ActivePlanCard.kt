package org.universalcgm.features.health

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.universalcgm.core.model.ActivePlan
import org.universalcgm.core.model.CorrectionAdvisor
import org.universalcgm.core.model.formatAmount
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.ui.TimeFormat
import org.universalcgm.core.ui.unitLabel
import java.time.Duration
import kotlin.math.roundToInt

/**
 * «Идёт план» (owner request 2026-12-01): the steps of the dish strategy being carried out,
 * and for the next shot — once its time is near — the dose re-counted on the fresh
 * forecast next to the planned one. The user confirms what was actually injected.
 */
@Composable
internal fun ActivePlanCard(
    plan: ActivePlan,
    runner: MealPlanRunner,
    forecast: CorrectionAdvisor.Decision?,
    now: CalculatorNow,
    english: Boolean,
) {
    val u = if (english) "U" else "ЕД"
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text((if (english) "Plan: «" else "План: «") + plan.foodName + "»", style = MaterialTheme.typography.titleMedium)
            val rows = plan.steps.mapIndexed { i, s ->
                s.at to (if (i == 0) (if (english) "inject " else "уколоть ") else (if (english) "inject " else "ещё укол ")) +
                    "${formatAmount(s.plannedUnits)} $u" + when {
                        s.skipped -> if (english) " — skipped" else " — пропущен"
                        s.givenUnits != null -> " ✓" + s.givenUnits.takeIf { it != s.plannedUnits }?.let { " ${formatAmount(it)} $u" }.orEmpty()
                        else -> ""
                    }
            } + (plan.mealAt to (if (english) "eat" else "есть") + if (now.at >= plan.mealAt) " ✓" else "")
            rows.sortedBy { it.first }.forEach { (at, text) ->
                Row {
                    Text(TimeFormat.time(at), Modifier.width(64.dp), style = MaterialTheme.typography.bodyLarge)
                    Text(text, style = MaterialTheme.typography.bodyLarge)
                }
            }
            plan.nextIndex?.let { i -> NextShot(plan, i, runner, forecast, now, english, u) }
            TextButton(onClick = runner::cancel) { Text(if (english) "Cancel the plan" else "Отменить план") }
        }
    }
}

@Composable
private fun NextShot(
    plan: ActivePlan,
    index: Int,
    runner: MealPlanRunner,
    forecast: CorrectionAdvisor.Decision?,
    now: CalculatorNow,
    english: Boolean,
    u: String,
) {
    val step = plan.steps[index]
    val minutesLeft = Duration.between(now.at, step.at).toMinutes()
    if (minutesLeft > RECOUNT_BEFORE_MIN) {
        Note(
            if (english) "Next shot in ~${duration(minutesLeft.toInt(), true)} — a reminder will come; the dose is re-counted then."
            else "Следующий укол через ~${duration(minutesLeft.toInt(), false)} — придёт напоминание, тогда доза пересчитается.",
        )
        return
    }
    val unit = unitLabel(now.unit)
    fun v(mgDl: Double) = "${GlucoseFormat.value(mgDl, now.unit)} $unit"
    // The re-count: what the forecast says is still needed to reach the target now.
    val recount: Double? = when (forecast) {
        is CorrectionAdvisor.Decision.Add -> forecast.units
        null -> null
        else -> 0.0
    }
    Text(
        when (forecast) {
            is CorrectionAdvisor.Decision.Add ->
                if (english) "Now the forecast needs ≈${formatAmount(forecast.units)} $u (planned ${formatAmount(step.plannedUnits)}): ~${v(forecast.settledMgDl)} → ~${v(forecast.settledWithMgDl)}"
                else "Сейчас по прогнозу нужно ≈${formatAmount(forecast.units)} $u (по плану ${formatAmount(step.plannedUnits)}): ~${v(forecast.settledMgDl)} → ~${v(forecast.settledWithMgDl)}"
            is CorrectionAdvisor.Decision.Enough ->
                if (english) "The forecast settles at ~${v(forecast.settledMgDl)} without it — the planned shot isn't needed now."
                else "По прогнозу и без него будет ~${v(forecast.settledMgDl)} — плановый укол сейчас не нужен."
            is CorrectionAdvisor.Decision.LowAhead ->
                if (english) "The forecast drops to ${v(forecast.minMgDl)} — don't inject; keep ~${forecast.carbsGrams} g of fast carbs at hand."
                else "По прогнозу опустится до ${v(forecast.minMgDl)} — не колоть; держи под рукой ~${forecast.carbsGrams} г быстрых углеводов."
            is CorrectionAdvisor.Decision.WaitHigh ->
                if (english) "The forecast stays at ~${v(forecast.settledMgDl)}, but more insulin now risks a low on the way — wait."
                else "По прогнозу останется ~${v(forecast.settledMgDl)}, но укол сейчас — риск гипо по пути, подожди."
            null ->
                if (english) "No fresh CGM value to re-count — planned ${formatAmount(step.plannedUnits)} $u."
                else "Нет свежей глюкозы для пересчёта — по плану ${formatAmount(step.plannedUnits)} $u."
        },
        style = MaterialTheme.typography.bodyMedium,
    )
    now.sensorCheck?.takeIf { it.sensorReadsHigh && (recount ?: step.plannedUnits) > 0 }?.let {
        Note(
            if (english) "The sensor read ${(it.relative * 100).roundToInt()}% above your last meter check — confirm with a finger-stick first."
            else "Сенсор показывал на ${(it.relative * 100).roundToInt()} % выше последнего замера глюкометром — сначала проверь пальцем.",
            MaterialTheme.colorScheme.error,
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (recount != null && recount > 0) {
            Button(onClick = { runner.give(index, recount) }, modifier = Modifier.weight(1f)) {
                Text((if (english) "Injected " else "Уколол(а) ") + "${formatAmount(recount)} $u", maxLines = 1)
            }
        }
        if (recount == null || recount != step.plannedUnits) {
            OutlinedButton(onClick = { runner.give(index, step.plannedUnits) }, modifier = Modifier.weight(1f)) {
                Text((if (english) "Injected " else "Уколол(а) ") + "${formatAmount(step.plannedUnits)} $u", maxLines = 1)
            }
        }
    }
    OutlinedButton(onClick = { runner.skip(index) }, modifier = Modifier.fillMaxWidth()) {
        Text(if (english) "Skip this shot" else "Пропустить укол")
    }
}

/** The re-count shows this many minutes before the planned time. */
private const val RECOUNT_BEFORE_MIN = 10L
