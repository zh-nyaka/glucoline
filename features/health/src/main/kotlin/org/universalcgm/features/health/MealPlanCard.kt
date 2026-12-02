package org.universalcgm.features.health

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.universalcgm.core.model.BolusStrategy
import org.universalcgm.core.model.CarbKind
import org.universalcgm.core.model.InsulinCatalog
import org.universalcgm.core.model.displayLabel
import org.universalcgm.core.model.formatAmount
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.ui.TimeFormat
import org.universalcgm.core.ui.TreatmentColors
import org.universalcgm.core.ui.unitLabel
import java.time.Instant

/**
 * The meal result (owner request 2026-11-30): the total, then the STRATEGY as clock-time
 * steps (inject → eat → maybe a second shot), the predicted curve against the target
 * range, how smooth it is, and what the dose was made of.
 */
@Composable
internal fun MealPlanCard(
    plan: MealPlan,
    now: CalculatorNow,
    english: Boolean,
    insulinName: String?,
    /** «Начать»: record the first shot and the meal, remind about the rest; null = not offered. */
    onStart: (() -> Unit)? = null,
    /** «Записать еду в журнал» — the meal now, no plan (owner request 2026-12-02); null = not offered. */
    onRecordMeal: (() -> Unit)? = null,
    /** This very meal was already written — the button turns into «записано». */
    mealRecorded: Boolean = false,
) {
    val u = if (english) "U" else "ЕД"
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val strategy = plan.strategy
            val total = strategy?.plan?.totalUnits ?: plan.totalUnits
            Text("${formatAmount(total)} $u", style = MaterialTheme.typography.displaySmall)
            if (strategy == null) {
                Text(
                    if (english) "eat in ~${plan.fallbackWaitMinutes} min" else "ем через ~${plan.fallbackWaitMinutes} мин",
                    style = MaterialTheme.typography.titleMedium,
                )
                Note(if (english) "The strategy and forecast need a fresh CGM value." else "Для стратегии и прогноза нужна свежая глюкоза CGM.")
            } else {
                Steps(strategy.plan, english, u)
                strategy.reducedFromUnits?.let {
                    Note(
                        if (english) "Lowered from ${formatAmount(it)} $u: with the full dose the forecast drops below the range."
                        else "Уменьшено с ${formatAmount(it)} $u: с полной дозой прогноз уходит ниже диапазона.",
                        MaterialTheme.colorScheme.error,
                    )
                }
                ForecastChart(strategy, now, plan.mainKind, english)
                Note(forecastLine(strategy.plan.score, now, english))
                if (strategy.plan !== strategy.singleShot) {
                    Note((if (english) "One shot instead: " else "Одним уколом: ") + forecastLine(strategy.singleShot.score, now, english))
                }
            }
            Note(breakdown(plan, english, u))
            Note(coefficientLine(plan, now, english))
            if (onStart != null && strategy != null) {
                androidx.compose.material3.Button(onClick = onStart, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        (if (english) "Start: inject " else "Начать: укол ") +
                            "${formatAmount(strategy.plan.shots.minByOrNull { it.offsetMinutes }?.units ?: 0.0)} $u " + (if (english) "now" else "сейчас"),
                        maxLines = 1,
                    )
                }
            }
            if (onRecordMeal != null) {
                androidx.compose.material3.OutlinedButton(onClick = onRecordMeal, enabled = !mealRecorded, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        if (mealRecorded) (if (english) "Meal recorded ✓" else "Еда записана в журнал ✓")
                        else (if (english) "Record the meal in the journal (now)" else "Записать еду в журнал (сейчас)"),
                        maxLines = 1,
                    )
                }
            }
            partsLine(plan, english)?.let { Note(it) }
            plan.fatProtein?.let { fp ->
                Note(
                    if (english) "Protein & fat: ≈${"%.0f".format(fp.hiddenCarbsGrams)} g of late carbs from ~1.5 h on — in the forecast and the strategy (FPU ${"%.1f".format(fp.fpu)})."
                    else "Белки и жиры: ≈${"%.0f".format(fp.hiddenCarbsGrams)} г поздних углеводов примерно через 1,5 ч — учтены в прогнозе и тактике (FPU ${"%.1f".format(fp.fpu)}).",
                )
            }
            plan.dishes.forEach { Note(dishLine(it, english)) }
            insulinName?.let { Note((if (english) "Insulin: " else "Инсулин: ") + it) }
        }
    }
}

/** «сейчас — уколоть 3 ЕД», «13:20 — есть», «14:50 — уколоть ещё 2 ЕД». */
@Composable
internal fun Steps(plan: BolusStrategy.Plan, english: Boolean, u: String) {
    val start = Instant.now()
    val steps = plan.shots.mapIndexed { i, s ->
        s.offsetMinutes to if (i == 0) {
            (if (english) "inject " else "уколоть ") + "${formatAmount(s.units)} $u"
        } else {
            (if (english) "inject " else "уколоть ещё ") + "${formatAmount(s.units)} $u " +
                (if (english) "(${duration(s.offsetMinutes - plan.mealOffsetMinutes, true)} after the meal)" else "(через ${duration(s.offsetMinutes - plan.mealOffsetMinutes, false)} после еды)")
        }
    } + (plan.mealOffsetMinutes to (if (english) "eat (in ${duration(plan.mealOffsetMinutes, true)})" else "есть (через ${duration(plan.mealOffsetMinutes, false)})"))
    steps.sortedBy { it.first }.forEach { (offset, text) ->
        Row {
            Text(
                if (offset == 0) (if (english) "now" else "сейчас") else TimeFormat.time(start.plusSeconds(offset * 60L)),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.width(72.dp),
            )
            Text(text, style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun ForecastChart(strategy: BolusStrategy.Result, now: CalculatorNow, kind: CarbKind, english: Boolean) {
    val plan = strategy.plan
    val insulinColor = TreatmentColors.insulin(InsulinCatalog.byId("aspart")!!)
    val lines = buildList {
        if (plan !== strategy.singleShot) {
            add(ChartLine(strategy.singleShot.curve.map { it.minute to it.mgDl }, MaterialTheme.colorScheme.outline, 1.5.dp, dashed = true))
        }
        add(ChartLine(plan.curve.map { it.minute to it.mgDl }, MaterialTheme.colorScheme.primary, 2.5.dp))
    }
    val markers = plan.shots.map { ChartMarker(it.offsetMinutes, "${formatAmount(it.units)} " + (if (english) "U" else "ЕД"), insulinColor) } +
        ChartMarker(plan.mealOffsetMinutes, if (english) "meal" else "еда", TreatmentColors.carbs(kind))
    MiniChart(
        lines, now.unit, BolusStrategy.HORIZON_MIN,
        band = now.targetLowMgDl..now.targetHighMgDl, markers = markers, hourSuffix = if (english) "h" else "ч",
    )
}

@Composable
private fun forecastLine(s: BolusStrategy.Score, now: CalculatorNow, english: Boolean): String {
    val unit = unitLabel(now.unit)
    val range = "${GlucoseFormat.value(s.minMgDl, now.unit)}–${GlucoseFormat.value(s.maxMgDl, now.unit)} $unit"
    val rise = GlucoseFormat.value(s.maxRise15MgDl, now.unit)
    return if (english) {
        "forecast $range · in range ${s.inRangePercent}% · steepest rise +$rise per 15 min"
    } else {
        "прогноз $range · в диапазоне ${s.inRangePercent}% · самый резкий подъём +$rise за 15 мин"
    }
}

/** «быстрые 20 г + медленные 40 г» — only for a meal of several parts. */
private fun partsLine(plan: MealPlan, english: Boolean): String? = plan.parts.takeIf { it.size > 1 }?.joinToString(" + ") { p ->
    (p.dish?.food?.name ?: p.kind.displayLabel(english)) + " " + formatAmount(p.carbsGrams) + if (english) " g" else " г"
}

private fun breakdown(plan: MealPlan, english: Boolean, u: String): String =
    (if (english) "food " else "еда ") + formatAmount(roundTenth(plan.foodUnits)) +
        (if (plan.fatProteinUnits > 0.05) (if (english) " + protein & fat " else " + белки и жиры ") + formatAmount(roundTenth(plan.fatProteinUnits)) else "") +
        (if (plan.correctionUnits > 0.05) (if (english) " + correction " else " + коррекция ") + formatAmount(roundTenth(plan.correctionUnits)) else "") +
        (if (plan.iobDeducted > 0.05) (if (english) " − on board " else " − на борту ") + formatAmount(roundTenth(plan.iobDeducted)) else "") +
        " $u"

@Composable
private fun coefficientLine(plan: MealPlan, now: CalculatorNow, english: Boolean): String {
    val isf = CalculatorState.formatIsf(plan.isfMgDl, now.unit)
    val base = (if (english) "CR " else "УК ") + CalculatorState.formatRatio(plan.carbRatio) + (if (english) " · ISF " else " · ФЧИ ") + isf
    val glucose = now.freshGlucoseMgDl ?: return base
    val at = (if (english) " at " else " при ") + "${GlucoseFormat.value(glucose, now.unit)} ${unitLabel(now.unit)}"
    val factor = plan.bandIsfFactor
    return base + at + if (kotlin.math.abs(factor - 1.0) > 0.005) " (×${"%.2f".format(factor)}" + (if (english) " for this glucose level)" else " — поправка на уровень глюкозы)") else ""
}

private fun dishLine(dish: org.universalcgm.core.model.FoodResponseAnalyzer.Response, english: Boolean): String {
    val half = dish.minutesTo(0.5)
    val n = dish.usableCount
    return if (english) {
        "By $n measurement(s) of «${dish.food.name}»" + (half?.let { ": half absorbed in ~$it min" } ?: "")
    } else {
        "По замерам «${dish.food.name}» ($n)" + (half?.let { ": половина усваивается за ~$it мин" } ?: "")
    }
}

/** «1 ч 30 мин» / «45 мин». */
internal fun duration(minutes: Int, english: Boolean): String {
    val h = minutes / 60
    val m = minutes % 60
    return when {
        h == 0 -> if (english) "$m min" else "$m мин"
        m == 0 -> if (english) "$h h" else "$h ч"
        else -> if (english) "$h h $m min" else "$h ч $m мин"
    }
}
