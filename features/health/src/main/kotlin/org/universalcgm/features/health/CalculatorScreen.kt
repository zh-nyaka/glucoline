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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.universalcgm.core.database.currentLanguage
import org.universalcgm.core.model.FoodResponseAnalyzer
import org.universalcgm.core.model.formatAmount
import org.universalcgm.core.ui.FirstTimeHint
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.ui.PageTabs
import org.universalcgm.core.ui.ScreenScaffold
import org.universalcgm.core.ui.unitLabel

/**
 * «Калькулятор» — its own page (owner request 2026-11-30). Top to bottom in the order
 * you need it: what is true NOW (glucose, trend, insulin on board, target), WHAT to
 * calculate (food / correction / protein & fat), the RESULT right under the input, and
 * the УК/ФЧИ in one line that opens for editing.
 */
@Composable
fun CalculatorScreen(
    viewModel: CalculatorViewModel,
    foodViewModel: MyFoodViewModel? = null,
    /** The «Базал» tab (owner request 2026-12-01); null = no tab. */
    basalViewModel: HealthViewModel? = null,
) {
    val english = currentLanguage(LocalContext.current) == "en"
    val state = rememberCalculatorState(viewModel)
    val now by viewModel.now.collectAsStateWithLifecycle()
    val est by viewModel.estimates.collectAsStateWithLifecycle()
    LaunchedEffect(now.unit) { state.syncIsfText(now.unit) }
    val cycleOn by viewModel.cycle.enabled.collectAsStateWithLifecycle()
    val cycleDay by viewModel.cycle.day.collectAsStateWithLifecycle()
    LaunchedEffect(est, state.segmentIndex, cycleOn, cycleDay) { if (state.fromData) state.fillFromData(est, now.unit) }
    // A plan that ran out (all steps done, hours past) disappears on the next tick.
    LaunchedEffect(now.at) { viewModel.planRunner.refresh() }
    val activePlan by viewModel.activePlan.collectAsStateWithLifecycle()
    val dishes = foodViewModel?.state?.collectAsStateWithLifecycle()?.value?.foods.orEmpty()
    // «Расчёт | Моя еда» (owner request 2026-11-30: habitual dishes live next to the calculator).
    var tab by rememberSaveable { mutableStateOf(0) }

    ScreenScaffold(title = if (english) "Calculator" else "Калькулятор") { padding ->
        Column(Modifier.padding(padding).fillMaxWidth()) {
            // «Расчёт | Моя еда | Базал» — the basal joined 2026-12-01 (owner request).
            val tabs = listOfNotNull(
                CalcTab.CALCULATE,
                CalcTab.MY_FOOD.takeIf { foodViewModel != null },
                CalcTab.BASAL.takeIf { basalViewModel != null },
            )
            val current = tabs.getOrElse(tab) { CalcTab.CALCULATE }
            if (tabs.size > 1) {
                PageTabs(tabs.map { it.label(english) }, selected = tabs.indexOf(current), onSelect = { tab = it })
            }
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (current == CalcTab.BASAL && basalViewModel != null) {
                    BasalTestTab(basalViewModel)
                } else if (current == CalcTab.MY_FOOD && foodViewModel != null) {
                    val insulin = viewModel.bolusInsulin
                    // Every dish's strategy, computed in the background (they are heavy).
                    val dishPlans = rememberInBackground(now, est, dishes, insulin) {
                        dishes.associate { it.food.id to state.dishPlan(it, now, est, dishes) }
                    }?.value.orEmpty()
                    MyFoodTab(
                        foodViewModel, now.unit, english,
                        onUseInCalculator = { food ->
                            state.mode = CalcMode.FOOD
                            state.selectFood(food)
                            tab = 0
                        },
                        planFor = { dish -> dishPlans[dish.food.id] },
                        planBlocked = when {
                            insulin == null -> if (english) "Choose your bolus insulin in Settings to start a plan." else "Чтобы начать план, выберите болюсный инсулин в Настройках."
                            activePlan != null -> if (english) "A plan is already running — see the «Calculate» tab." else "Уже идёт план — он на вкладке «Расчёт»."
                            else -> null
                        },
                        onStartPlan = { food, plan ->
                            val strategy = plan.strategy
                            if (insulin != null && strategy != null) {
                                viewModel.planRunner.start(food, strategy.plan, insulin, english)
                                tab = 0
                            }
                        },
                    )
                } else {
                    activePlan?.let { p ->
                        val forecast = rememberInBackground(p, now, est, dishes) { state.forecastToTarget(now, est, dishes) }
                        ActivePlanCard(p, viewModel.planRunner, forecast?.value, now, english)
                    }
                    CalculateTab(state, viewModel, dishes, now, est, english)
                }
            }
        }
    }
}

@Composable
private fun CalculateTab(
    state: CalculatorState,
    viewModel: CalculatorViewModel,
    dishes: List<FoodResponseAnalyzer.Response>,
    now: CalculatorNow,
    est: CalculatorEstimates,
    english: Boolean,
) {
    FirstTimeHint(
        "calculator",
        if (english) {
            "Pick what to calculate, enter the numbers — the dose and how to give it appear right below, with a forecast. Current glucose and insulin on board are taken into account automatically. Carb ratio and ISF are in the bottom card: estimated from your data or typed by hand (remembered)."
        } else {
            "Выберите, что считать, введите числа — доза, как её вводить и прогноз появятся сразу под ними. Текущая глюкоза и инсулин на борту учитываются сами. УК и ФЧИ — в карточке внизу: по вашим данным или вручную (запоминаются)."
        },
    )
    val forecast = rememberInBackground(now, est, dishes, state.coefficients(est)) { state.forecastCurve(now, est, dishes) }?.value
    NowCard(now, english, forecast)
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
        CalcMode.FOOD -> FoodSection(state, now, est, english, dishes)
        CalcMode.CORRECTION -> CorrectionSection(state, now, est, english, dishes)
        CalcMode.FAT_PROTEIN -> FatProteinSection(state, est, english)
    }
    CoefficientsCard(state, viewModel, now, est, english)
    ForecastAccuracyCard(est.forecast, now.unit, english)
}

/** The calculator page's tabs; CALCULATE is always first (index 0). */
private enum class CalcTab {
    CALCULATE, MY_FOOD, BASAL;

    fun label(english: Boolean) = when (this) {
        CALCULATE -> if (english) "Calculate" else "Расчёт"
        MY_FOOD -> if (english) "My food" else "Моя еда"
        BASAL -> if (english) "Basal" else "Базал"
    }
}

private fun modeLabel(m: CalcMode, english: Boolean) = when (m) {
    CalcMode.FOOD -> if (english) "Food" else "На еду"
    CalcMode.CORRECTION -> if (english) "Correction" else "Коррекция"
    CalcMode.FAT_PROTEIN -> if (english) "Protein & fat" else "Белки и жиры"
}

/** Сейчас 8,3 ммоль/л ↗ · на борту 1,5 ЕД · цель 6,9 — the inputs nobody has to type. */
@Composable
private fun NowCard(now: CalculatorNow, english: Boolean, forecast: List<org.universalcgm.core.model.GlucosePoint>? = null) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
            // Owner request 2026-12-01: the forecast counts the recorded insulin and food.
            forecast?.filter { it.minute == 60 || it.minute == 120 }?.takeIf { it.isNotEmpty() }?.let { points ->
                Text(
                    (if (english) "Forecast without a new dose: " else "Прогноз без нового укола: ") +
                        points.joinToString(", ") { p ->
                            (if (english) "in ${p.minute / 60} h ~" else "через ${p.minute / 60} ч ~") + GlucoseFormat.value(p.mgDl, now.unit)
                        } + " $unit",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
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
