package org.universalcgm.features.health

import org.universalcgm.core.model.BasalDriftRate
import org.universalcgm.core.model.BolusStrategy
import org.universalcgm.core.model.CarbKind
import org.universalcgm.core.model.DoseStep
import org.universalcgm.core.model.FatProteinInsulin
import org.universalcgm.core.model.FoodResponseAnalyzer
import org.universalcgm.core.model.ForecastLearning
import org.universalcgm.core.model.GlucoseBands
import org.universalcgm.core.model.GlucoseCoefficients
import org.universalcgm.core.model.InsulinCatalog
import org.universalcgm.core.model.InsulinProfile
import org.universalcgm.core.model.MealMix
import org.universalcgm.core.model.MealTiming
import kotlin.math.roundToInt

/** One part of a meal: carbs of one speed, or a measured dish (owner request 2026-12-01). */
data class MealPart(
    val carbsGrams: Double,
    val kind: CarbKind,
    /** A «Моя еда» dish: its own measured strength and curve, when it has measurements. */
    val dish: FoodResponseAnalyzer.Response? = null,
)

/** The meal dose, how it is made up, and the strategy to give it. */
data class MealPlan(
    /** Units for the carbs: measured dishes by their measurements, the rest carbs ÷ УК at the current glucose. */
    val foodUnits: Double,
    /** Units for protein & fat ([FatProteinInsulin]); their late rise is in the forecast too. */
    val fatProteinUnits: Double,
    val fatProtein: FatProteinInsulin.Dosing?,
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
    /** The meal's parts as entered. */
    val parts: List<MealPart>,
    /** The measured dishes among [parts]. */
    val dishes: List<FoodResponseAnalyzer.Response>,
    /** The part with the most carbs — its colour marks the meal on the chart. */
    val mainKind: CarbKind,
    /** Null without a fresh CGM value — there is nothing to predict from. */
    val strategy: BolusStrategy.Result?,
    /** The plain [MealTiming] wait, used when there is no strategy. */
    val fallbackWaitMinutes: Int,
)

/**
 * Builds the [MealPlan] (owner request 2026-11-30, a meal of several parts since 2026-12-01):
 * the TOTAL from УК/ФЧИ at the CURRENT glucose band (or from each dish's own measurements),
 * protein & fat by [FatProteinInsulin], the correction integrated band by band, insulin on
 * board deducted from the correction only — then [BolusStrategy] decides the wait and a
 * possible second shot against the prediction from the current state, with ALL the meal's
 * parts mixed into one curve ([MealMix]) and the protein/fat tail on top.
 */
object MealPlanning {
    /** How much longer than the rule's wait the forecast may choose. */
    const val WAIT_REFINE_MIN = 10

    /** One part of one speed — the dish card and the older callers. */
    fun plan(
        carbsGrams: Double,
        kind: CarbKind,
        dish: FoodResponseAnalyzer.Response?,
        now: CalculatorNow,
        coefficients: GlucoseCoefficients,
        insulin: InsulinProfile?,
        drift: BasalDriftRate = BasalDriftRate.NONE,
        factors: ForecastLearning.Factors = ForecastLearning.Factors(),
        proteinGrams: Double = 0.0,
        fatGrams: Double = 0.0,
        doseStep: Double = DoseStep.DEFAULT,
    ): MealPlan = plan(listOf(MealPart(carbsGrams, kind, dish)), proteinGrams, fatGrams, now, coefficients, insulin, drift, factors, doseStep)

    fun plan(
        parts: List<MealPart>,
        proteinGrams: Double,
        fatGrams: Double,
        now: CalculatorNow,
        coefficients: GlucoseCoefficients,
        insulin: InsulinProfile?,
        drift: BasalDriftRate = BasalDriftRate.NONE,
        /** The forecast's learned corrections — the strategy's prediction only, not the total. */
        factors: ForecastLearning.Factors = ForecastLearning.Factors(),
        /** The pen's step, U ([DoseStep]). */
        doseStep: Double = DoseStep.DEFAULT,
    ): MealPlan {
        val glucose = now.freshGlucoseMgDl
        val at = glucose ?: now.targetMgDl
        val cr = coefficients.crAt(at)
        val isf = coefficients.isfAt(at)
        val usable = parts.filter { it.carbsGrams > 0 }
        fun measured(p: MealPart) = p.dish?.takeIf { it.risePerGramMgDl != null }
        val foodUnits = usable.sumOf { p -> measured(p)?.unitsFor(p.carbsGrams, isf) ?: (p.carbsGrams / cr) }
        val fatProtein = FatProteinInsulin.compute(proteinGrams, fatGrams, cr)
        val fatProteinUnits = fatProtein?.units ?: 0.0
        val correction = glucose?.let { coefficients.correctionUnits(it, now.targetMgDl) } ?: 0.0
        val iobDeducted = minOf(correction, now.iobUnits.coerceAtLeast(0.0))
        val total = DoseStep.round(foodUnits + fatProteinUnits + correction - iobDeducted, doseStep)
        // The owner's own insulin and carb timing (owner request 2026-12-01).
        val profile = factors.profile(insulin ?: InsulinCatalog.byId("aspart")!!)
        val personalInsulin = insulin?.let(factors::profile)
        val mainKind = usable.maxByOrNull { it.carbsGrams }?.kind ?: CarbKind.MEDIUM
        // The wait starts from the same rule as the dashboard hint — for a mixed meal the
        // rule's wait of each part, weighted by its carbs; the forecast may only lengthen it
        // a little (owner report 2026-12-01: 15 min there, 45 here).
        val carbsTotal = usable.sumOf { it.carbsGrams }
        val ruleWait = if (carbsTotal <= 0) {
            MealTiming.waitMinutes(glucose, now.trendMgDlPerMin, personalInsulin, mainKind, factors.carbPeakMinutes(mainKind))
        } else {
            (usable.sumOf { p ->
                p.carbsGrams * MealTiming.waitMinutes(glucose, now.trendMgDlPerMin, personalInsulin, p.kind, factors.carbPeakMinutes(p.kind))
            } / carbsTotal).roundToInt()
        }
        // Every part on its own curve, mixed; protein & fat as a late slow tail.
        val mix = MealMix.combine(
            usable.map { p ->
                val d = measured(p)
                if (d != null) MealMix.Part(d.effectiveGrams(p.carbsGrams, cr, isf)!!, d.curve!!)
                else MealMix.Part(p.carbsGrams * factors.carb(p.kind), factors.carbCurve(p.kind))
            } + listOfNotNull(
                fatProtein?.let {
                    MealMix.Part(it.hiddenCarbsGrams * factors.carb(CarbKind.SLOW), MealMix.fatProteinCurve(factors.carbCurve(CarbKind.SLOW)))
                },
            ),
        )
        val strategy = if (glucose == null || mix == null) null else BolusStrategy.plan(
            BolusStrategy.Input(
                startMgDl = glucose,
                trendMgDlPerMin = now.trendMgDlPerMin,
                onBoard = now.recentInsulin,
                recentCarbs = now.recentCarbs,
                mealGrams = mix.first,
                mealCurve = mix.second,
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
                doseStep = doseStep,
            ),
        )
        val band = glucose?.let(GlucoseBands::indexOf)
        return MealPlan(
            foodUnits = foodUnits,
            fatProteinUnits = fatProteinUnits,
            fatProtein = fatProtein,
            correctionUnits = correction,
            iobDeducted = iobDeducted,
            totalUnits = total,
            carbRatio = cr,
            isfMgDl = isf,
            band = band,
            bandIsfFactor = band?.let { coefficients.isfFactors.getOrNull(it) } ?: 1.0,
            parts = usable,
            dishes = usable.mapNotNull(::measured),
            mainKind = mainKind,
            strategy = strategy,
            fallbackWaitMinutes = ruleWait,
        )
    }
}
