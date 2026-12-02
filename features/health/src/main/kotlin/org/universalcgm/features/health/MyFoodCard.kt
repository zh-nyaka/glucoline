package org.universalcgm.features.health

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.universalcgm.core.model.FoodResponseAnalyzer
import org.universalcgm.core.model.FoodResponseAnalyzer.Issue
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.displayLabel
import org.universalcgm.core.model.formatAmount
import org.universalcgm.core.ui.ColorDot
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.ui.TimeFormat
import org.universalcgm.core.ui.TreatmentColors
import org.universalcgm.core.ui.unitLabel
import java.time.Duration
import java.time.Instant

/** One dish: portion, what the measurements say, its chart, the measurement list and actions. */
@Composable
internal fun MyFoodCard(
    response: FoodResponseAnalyzer.Response,
    isfMgDl: Double?,
    unit: GlucoseUnit,
    english: Boolean,
    onEatNow: () -> Unit,
    onEdit: () -> Unit,
    onUseInCalculator: () -> Unit,
    /** The usual portion as a strategy, from the calculator's current state (owner 2026-12-01). */
    plan: MealPlan? = null,
    /** Why the plan can't be started (no bolus insulin chosen, a plan already running); null = it can. */
    planBlocked: String? = null,
    onStartPlan: (() -> Unit)? = null,
    /** Collapsed = one line (owner request 2026-12-01: «моя еда — раскрывающимися списками»). */
    expanded: Boolean = true,
    onToggle: () -> Unit = {},
) {
    val food = response.food
    val running = response.tests.firstOrNull { it.issue == Issue.RUNNING }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                Modifier.fillMaxWidth().clickable(onClick = onToggle),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ColorDot(TreatmentColors.carbs(food.kind))
                Column(Modifier.weight(1f)) {
                    Text(food.name, style = MaterialTheme.typography.titleMedium)
                    if (!expanded) Text(collapsedLine(response, plan, running != null, english), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (expanded) TextButton(onClick = onEdit) { Text(if (english) "Edit" else "Изменить") }
                Icon(
                    if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    contentDescription = if (english) (if (expanded) "Collapse" else "Expand") else (if (expanded) "Свернуть" else "Развернуть"),
                )
            }
            if (!expanded) return@Column
            Text(
                (if (english) "Usual portion: " else "Обычная порция: ") + "${formatAmount(food.carbsGrams)} " +
                    (if (english) "g carbs" else "г углеводов"),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(summary(response, isfMgDl, english), style = MaterialTheme.typography.bodyMedium)
            running?.let { running ->
                val left = Duration.between(Instant.now(), running.meal.eatenAt.plusSeconds(FoodResponseAnalyzer.WINDOW_MIN * 60L)).toMinutes()
                Note(
                    (if (english) "Measuring: ~" else "Идёт замер: осталось ~") + duration(left.toInt().coerceAtLeast(0), english),
                    MaterialTheme.colorScheme.primary,
                )
            }
            if (response.tests.any { t -> t.observed.any { it != null } }) FoodChart(response, unit, english)
            response.tests.take(MAX_TESTS_SHOWN).forEach { Note(testLine(it, unit, english)) }
            plan?.strategy?.let { strategy ->
                val u = if (english) "U" else "ЕД"
                Text(
                    (if (english) "Plan for the usual portion: " else "План на обычную порцию: ") + "${formatAmount(strategy.plan.totalUnits)} $u",
                    style = MaterialTheme.typography.titleSmall,
                )
                Steps(strategy.plan, english, u)
                Note(
                    (if (english) "forecast in range " else "прогноз в диапазоне ") + "${strategy.plan.score.inRangePercent}%" +
                        when {
                            strategy.plan.shots.size > 2 -> if (english) " · reminders come for the next shots" else " · о следующих уколах придут напоминания"
                            strategy.plan.shots.size > 1 -> if (english) " · a reminder comes for the second shot" else " · о втором уколе придёт напоминание"
                            else -> ""
                        },
                )
                if (planBlocked != null) {
                    Note(planBlocked, MaterialTheme.colorScheme.error)
                } else if (onStartPlan != null) {
                    Button(onClick = onStartPlan, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            (if (english) "Start: inject " else "Начать: укол ") + "${formatAmount(strategy.plan.shots.minByOrNull { it.offsetMinutes }?.units ?: 0.0)} $u " +
                                (if (english) "now" else "сейчас"),
                            maxLines = 1,
                        )
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // Disabled while a measurement runs — a second tap would record the meal twice.
                Button(onClick = onEatNow, enabled = running == null, modifier = Modifier.weight(1f)) {
                    Text(if (english) "Eating now" else "Ем сейчас", maxLines = 1)
                }
                OutlinedButton(onClick = onUseInCalculator, modifier = Modifier.weight(1f)) {
                    Text(if (english) "To calculator" else "В калькулятор", maxLines = 1)
                }
            }
        }
    }
}

/**
 * The dish's chart, as a change from the glucose at the meal: every measurement thin
 * grey, their mean (what glucose really did with the usual dose) in the glucose color,
 * and the dish's own effect without insulin in its carb color.
 */
@Composable
private fun FoodChart(response: FoodResponseAnalyzer.Response, unit: GlucoseUnit, english: Boolean) {
    val step = FoodResponseAnalyzer.STEP_MIN
    fun series(values: List<Double?>) = values.mapIndexed { i, v -> i * step to v }
    val lines = response.tests.map { ChartLine(series(it.observed), MaterialTheme.colorScheme.outlineVariant, 1.dp) } +
        listOfNotNull(
            response.meanObserved.takeIf { m -> m.any { it != null } }?.let { ChartLine(series(it), MaterialTheme.colorScheme.primary, 2.5.dp) },
            response.meanFoodEffect.takeIf { m -> m.any { it != null } }?.let { ChartLine(series(it), TreatmentColors.carbs(response.food.kind), 2.5.dp, dashed = true) },
        )
    MiniChart(lines, unit, FoodResponseAnalyzer.WINDOW_MIN, relative = true, height = 160.dp, hourSuffix = if (english) "h" else "ч")
    Note(
        if (english) "Change from the glucose at the meal. Solid — glucose with your usual dose (mean); dashed — the dish alone, without insulin; grey — each measurement."
        else "Изменение от глюкозы в момент еды. Сплошная — глюкоза с обычной дозой (среднее); пунктир — само блюдо без инсулина; серые — отдельные замеры.",
    )
}

/** «50 г · замеров 2 · план 3 + 2 ЕД» — the collapsed row's one line. */
private fun collapsedLine(r: FoodResponseAnalyzer.Response, plan: MealPlan?, running: Boolean, english: Boolean): String = buildList {
    add("${formatAmount(r.food.carbsGrams)} " + if (english) "g" else "г")
    add(if (r.usableCount == 0) (if (english) "no measurements" else "без замеров") else (if (english) "measurements: ${r.usableCount}" else "замеров: ${r.usableCount}"))
    plan?.strategy?.plan?.let { p ->
        add((if (english) "plan " else "план ") + p.shots.sortedBy { it.offsetMinutes }.joinToString(" + ") { formatAmount(it.units) } + if (english) " U" else " ЕД")
    }
    if (running) add(if (english) "measuring" else "идёт замер")
}.joinToString(" · ")

private fun summary(r: FoodResponseAnalyzer.Response, isfMgDl: Double?, english: Boolean): String {
    if (r.usableCount == 0) {
        return if (english) "No measurements yet — counted as «${r.food.kind.displayLabel(true)}» carbs." else "Замеров пока нет — считается как «${r.food.kind.displayLabel(false)}» углеводы."
    }
    val units = isfMgDl?.let { r.unitsFor(r.food.carbsGrams, it) }
    val half = r.minutesTo(0.5)
    val most = r.minutesTo(0.9)
    return buildString {
        append(if (english) "Measurements: ${r.usableCount}" else "Замеров: ${r.usableCount}")
        units?.let { append(if (english) " · a portion needs ≈ ${formatAmount(roundTenth(it))} U" else " · на порцию ≈ ${formatAmount(roundTenth(it))} ЕД") }
        half?.let { append(if (english) " · half absorbed in ~$it min" else " · половина усваивается за ~$it мин") }
        most?.let { append(if (english) ", nearly all in ~${duration(it, true)}" else ", почти всё за ~${duration(it, false)}") }
    }
}

@Composable
private fun testLine(t: FoodResponseAnalyzer.Test, unit: GlucoseUnit, english: Boolean): String {
    val head = TimeFormat.dateTime(t.meal.eatenAt) + " · ${formatAmount(t.meal.carbsGrams)} " + (if (english) "g" else "г") +
        (t.startMgDl?.let { (if (english) " · start " else " · старт ") + GlucoseFormat.value(it, unit) } ?: "") +
        (if (t.insulinUnits > 0) " · ${formatAmount(t.insulinUnits)} " + (if (english) "U" else "ЕД") else "")
    val tail = when (t.issue) {
        null -> (if (english) " · the dish: +" else " · само блюдо: +") + GlucoseFormat.value(t.totalRiseMgDl!!, unit) + " ${unitLabel(unit)}"
        Issue.RUNNING -> if (english) " · in progress" else " · идёт"
        Issue.NO_START_GLUCOSE -> if (english) " · no CGM at the meal" else " · нет CGM в момент еды"
        Issue.GAPS -> if (english) " · CGM gaps" else " · пропуски CGM"
        Issue.OTHER_MEAL -> if (english) " · other food nearby — not used" else " · рядом другая еда — не учтён"
        Issue.NO_RISE -> if (english) " · no rise seen" else " · подъёма не видно"
    }
    return head + tail
}

private const val MAX_TESTS_SHOWN = 5
