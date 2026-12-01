package org.universalcgm.features.health

import org.universalcgm.core.model.BasalDriftRate
import org.universalcgm.core.model.BolusStrategy
import org.universalcgm.core.model.CarbCurve
import org.universalcgm.core.model.CarbKind
import org.universalcgm.core.model.FoodResponseAnalyzer
import org.universalcgm.core.model.ForecastLearning
import org.universalcgm.core.model.GlucoseBands
import org.universalcgm.core.model.GlucoseCoefficients
import org.universalcgm.core.model.InsulinCatalog
import org.universalcgm.core.model.InsulinProfile
import org.universalcgm.core.model.MealTiming
import kotlin.math.roundToInt

/** The meal dose, how it is made up, and the strategy to give it. */
data class MealPlan(
    /** Units for the food: from the dish's measurements, else carbs ÷ УК at the current glucose. */
    val foodUnits: Double,
    /** Correction to the target before the insulin-on-board deduction, units. */
    val correctionUnits: Double,
    val iobDeducted: Double,
    /** The total, rounded to 0.5 U. */
    val totalUnits: Double,
    /** УК / ФЧИ at the current glucose (base × band factor). */
    val carbRatio: Double,
    val isfMgDl: Double,
    /** The glucose band the dose was counted in and its factor on ФЧИ (1 = none); null without glucose. */
    val band: Int?,
    val bandIsfFactor: Double,
    /** The measured dish behind [foodUnits] and the curve, when it has usable measurements. */
    val dish: FoodResponseAnalyzer.Response?,
    /** Null without a fresh CGM value — there is nothing to predict from. */
    val strategy: BolusStrategy.Result?,
    /** The plain [MealTiming] wait, used when there is no strategy. */
    val fallbackWaitMinutes: Int,
)

/**
 * Builds the [MealPlan] (owner request 2026-11-30): the TOTAL from УК/ФЧИ at the CURRENT
 * glucose band (or from the dish's own measurements), the correction integrated band by
 * band, insulin on board deducted from the correction only — then [BolusStrategy] decides
 * the wait and a possible second shot against the prediction from the current state.
 */
object MealPlanning {
    /** How much longer than the rule's wait the forecast may choose. */
    const val WAIT_REFINE_MIN = 10

    fun plan(
        carbsGrams: Double,
        kind: CarbKind,
        dish: FoodResponseAnalyzer.Response?,
        now: CalculatorNow,
        coefficients: GlucoseCoefficients,
        insulin: InsulinProfile?,
        drift: BasalDriftRate = BasalDriftRate.NONE,
        /** The forecast's learned corrections — the strategy's prediction only, not the total. */
        factors: ForecastLearning.Factors = ForecastLearning.Factors(),
    ): MealPlan {
        val glucose = now.freshGlucoseMgDl
        val at = glucose ?: now.targetMgDl
        val cr = coefficients.crAt(at)
        val isf = coefficients.isfAt(at)
        val measured = dish?.takeIf { it.risePerGramMgDl != null }
        val foodUnits = measured?.unitsFor(carbsGrams, isf) ?: (carbsGrams / cr)
        val correction = glucose?.let { coefficients.correctionUnits(it, now.targetMgDl) } ?: 0.0
        val iobDeducted = minOf(correction, now.iobUnits.coerceAtLeast(0.0))
        val total = ((foodUnits + correction - iobDeducted).coerceAtLeast(0.0) * 2).roundToInt() / 2.0
        // The owner's own insulin and carb timing (owner request 2026-12-01).
        val profile = factors.profile(insulin ?: InsulinCatalog.byId("aspart")!!)
        // The wait starts from the same rule as the dashboard hint; the forecast may only
        // lengthen it a little (owner report 2026-12-01: 15 min there, 45 here).
        val ruleWait = MealTiming.waitMinutes(glucose, now.trendMgDlPerMin, insulin?.let(factors::profile), kind, factors.carbPeakMinutes(kind))
        val strategy = glucose?.let {
            BolusStrategy.plan(
                BolusStrategy.Input(
                    startMgDl = it,
                    trendMgDlPerMin = now.trendMgDlPerMin,
                    onBoard = now.recentInsulin,
                    recentCarbs = now.recentCarbs,
                    mealGrams = measured?.effectiveGrams(carbsGrams, cr, isf) ?: (carbsGrams * factors.carb(kind)),
                    mealCurve = measured?.curve ?: factors.carbCurve(kind),
                    totalUnits = total,
                    insulin = profile,
                    coefficients = factors.applyTo(coefficients),
                    lowMgDl = now.targetLowMgDl,
                    highMgDl = now.targetHighMgDl,
                    targetMgDl = now.targetMgDl,
                    drift = drift,
                    now = now.at,
                    minWaitMinutes = ruleWait,
                    maxWaitMinutes = (ruleWait + WAIT_REFINE_MIN).coerceAtMost(MealTiming.MAX_WAIT_MIN),
                ),
            )
        }
        val band = glucose?.let(GlucoseBands::indexOf)
        return MealPlan(
            foodUnits = foodUnits,
            correctionUnits = correction,
            iobDeducted = iobDeducted,
            totalUnits = total,
            carbRatio = cr,
            isfMgDl = isf,
            band = band,
            bandIsfFactor = band?.let { coefficients.isfFactors.getOrNull(it) } ?: 1.0,
            dish = measured,
            strategy = strategy,
            fallbackWaitMinutes = ruleWait,
        )
    }
}
