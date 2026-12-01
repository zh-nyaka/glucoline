package org.universalcgm.core.model

import java.time.Duration
import java.time.Instant

/**
 * How a habitual dish really moves glucose, learned from meals eaten WITH the usual dose
 * (owner's choice 2026-11-30: «с обычной дозой»). For each meal of the dish, over
 * [WINDOW_MIN] minutes after eating:
 *
 * - observed ΔG(t) = CGM(t) − CGM(meal);
 * - insulin effect(t) = −ISF × units absorbed since the meal (every bolus from 6 h
 *   before to the end of the window, dm61 curves);
 * - basal drift(t) = what glucose did on its own at that hour ([BasalDrift], owner 2026-12-01);
 * - food effect(t) = ΔG(t) − insulin effect(t) − basal drift(t): what the dish alone would have done.
 *
 * The plateau of the food effect (mean of the last 30 min) is the dish's total rise;
 * the food effect divided by it is the dish's own absorption curve. Averaged over the
 * usable measurements, they replace the generic fast/medium/slow class in the
 * calculator. A measurement is skipped — with the reason shown — while it is still
 * running, with no glucose at the start or big CGM gaps, when another meal falls into
 * the window (2 h before … end), or when the dish shows no rise at all.
 */
object FoodResponseAnalyzer {
    const val WINDOW_MIN = 300
    const val STEP_MIN = 5
    private const val OTHER_MEAL_BEFORE_MIN = 120L
    private const val INSULIN_BEFORE_MIN = 360L
    private const val GLUCOSE_TOLERANCE_MIN = 10L
    private const val MAX_GAP_MIN = 20L
    private const val MIN_COVERAGE = 0.8
    private const val MIN_EFFECT_MG_DL = 10.0
    private const val PLATEAU_MIN = 30

    enum class Issue { RUNNING, NO_START_GLUCOSE, GAPS, OTHER_MEAL, NO_RISE }

    data class Test(
        val meal: CarbMeal,
        val startMgDl: Double?,
        /** Observed ΔG per [STEP_MIN] step from the meal, mg/dL (null = no CGM there). */
        val observed: List<Double?>,
        /** The food-only effect per step, mg/dL. */
        val foodEffect: List<Double?>,
        /** The plateau of [foodEffect], mg/dL; null when unusable. */
        val totalRiseMgDl: Double?,
        /** Bolus units given for this meal window. */
        val insulinUnits: Double,
        val issue: Issue?,
    ) {
        val usable: Boolean get() = issue == null
    }

    data class Response(
        val food: MyFood,
        val tests: List<Test>,
        /** Mean food-only rise per gram of carbs, mg/dL per g; null without usable tests. */
        val risePerGramMgDl: Double?,
        /** The dish's own absorption curve; null without usable tests. */
        val curve: SampledCarbCurve?,
        /** Mean observed ΔG / food effect per step over the usable tests. */
        val meanObserved: List<Double?>,
        val meanFoodEffect: List<Double?>,
    ) {
        val usableCount: Int get() = tests.count { it.usable }

        /** Units this dish needs for [grams] of carbs at [isfMgDl]. */
        fun unitsFor(grams: Double, isfMgDl: Double): Double? = risePerGramMgDl?.let { it * grams / isfMgDl }

        /** The carbs that raise glucose as much as [grams] of this dish do, at the given coefficients. */
        fun effectiveGrams(grams: Double, carbRatio: Double, isfMgDl: Double): Double? =
            risePerGramMgDl?.let { it * grams * carbRatio / isfMgDl }

        /** Minutes until [fraction] of the dish is absorbed (e.g. 0.5 = half). */
        fun minutesTo(fraction: Double): Int? =
            curve?.fractions?.indexOfFirst { it >= fraction }?.takeIf { it >= 0 }?.let { it * STEP_MIN }
    }

    fun analyze(
        food: MyFood,
        meals: List<CarbMeal>,
        doses: List<InsulinDose>,
        glucose: List<Measurement>,
        isfAt: (Double) -> Double,
        now: Instant,
        /** The basal's own drift, taken out of the food effect (owner 2026-12-01). */
        drift: BasalDriftRate = BasalDriftRate.NONE,
        /** Each insulin on the personal time scale ([ForecastLearning.Factors.profile]). */
        insulinTiming: (InsulinProfile) -> InsulinProfile = { it },
    ): Response {
        val cgm = MeterRecalibration.apply(glucose)
            .filter { it.sourceType == MeasurementSource.CGM && it.usableForAnalysis }
            .sortedBy { it.measuredAt }
        val boluses = doses.filter { InsulinCatalog.byId(it.profileId)?.kind?.bolus == true }
        val tests = meals.filter(food::matches).sortedByDescending { it.eatenAt }
            .map { measure(it, meals, boluses, cgm, isfAt, now, drift, insulinTiming) }
        val usable = tests.filter { it.usable }
        val steps = WINDOW_MIN / STEP_MIN + 1
        val curves = usable.map { t -> fractions(t.foodEffect, t.totalRiseMgDl!!) }
        return Response(
            food = food,
            tests = tests,
            risePerGramMgDl = usable.map { it.totalRiseMgDl!! / it.meal.carbsGrams }.average().takeIf { usable.isNotEmpty() },
            curve = if (curves.isEmpty()) null else SampledCarbCurve(STEP_MIN, monotone((0 until steps).map { i -> curves.map { it[i] }.average() })),
            meanObserved = meanBySteps(usable.map { it.observed }, steps),
            meanFoodEffect = meanBySteps(usable.map { it.foodEffect }, steps),
        )
    }

    private fun measure(
        meal: CarbMeal,
        meals: List<CarbMeal>,
        boluses: List<InsulinDose>,
        cgm: List<Measurement>,
        isfAt: (Double) -> Double,
        now: Instant,
        drift: BasalDriftRate,
        insulinTiming: (InsulinProfile) -> InsulinProfile,
    ): Test {
        val steps = WINDOW_MIN / STEP_MIN + 1
        val start = CgmSampling.valueAt(cgm, meal.eatenAt, GLUCOSE_TOLERANCE_MIN, MAX_GAP_MIN)
        val windowEnd = meal.eatenAt.plus(Duration.ofMinutes(WINDOW_MIN.toLong()))
        val doses = boluses.filter { it.injectedAt >= meal.eatenAt.minus(Duration.ofMinutes(INSULIN_BEFORE_MIN)) && it.injectedAt <= windowEnd }
        val insulinUnits = doses.filter { it.injectedAt >= meal.eatenAt.minus(Duration.ofMinutes(60)) }.sumOf { it.units }
        val observed = (0 until steps).map { i ->
            val at = meal.eatenAt.plus(Duration.ofMinutes((i * STEP_MIN).toLong()))
            if (at > now || start == null) null else CgmSampling.valueAt(cgm, at, GLUCOSE_TOLERANCE_MIN, MAX_GAP_MIN)?.minus(start)
        }
        val isf = start?.let(isfAt) ?: 0.0
        val foodEffect = observed.mapIndexed { i, d ->
            d?.let {
                it + absorbedSinceMeal(doses, meal.eatenAt, i * STEP_MIN, insulinTiming) * isf -
                    drift.accumulated(meal.eatenAt, meal.eatenAt.plus(Duration.ofMinutes((i * STEP_MIN).toLong())))
            }
        }
        val otherMeal = meals.any {
            it.id != meal.id && it.eatenAt >= meal.eatenAt.minus(Duration.ofMinutes(OTHER_MEAL_BEFORE_MIN)) && it.eatenAt <= windowEnd
        }
        val plateau = foodEffect.takeLast(PLATEAU_MIN / STEP_MIN + 1).filterNotNull()
        val total = plateau.takeIf { it.isNotEmpty() }?.average()
        val issue = when {
            windowEnd > now -> Issue.RUNNING
            start == null -> Issue.NO_START_GLUCOSE
            observed.count { it != null } < steps * MIN_COVERAGE || plateau.isEmpty() -> Issue.GAPS
            otherMeal -> Issue.OTHER_MEAL
            total == null || total < MIN_EFFECT_MG_DL -> Issue.NO_RISE
            else -> null
        }
        return Test(meal, start, observed, foodEffect, total.takeIf { issue == null }, insulinUnits, issue)
    }

    /** Bolus units absorbed between the meal and [minutes] after it. */
    private fun absorbedSinceMeal(
        doses: List<InsulinDose>,
        meal: Instant,
        minutes: Int,
        insulinTiming: (InsulinProfile) -> InsulinProfile,
    ): Double = doses.sumOf { d ->
        val profile = InsulinCatalog.byId(d.profileId)?.let(insulinTiming) ?: return@sumOf 0.0
        val off = Duration.between(d.injectedAt, meal).toMinutes().toDouble() // > 0: injected before the meal
        val r0 = if (off > 0) InsulinAction.iobRemaining(profile, off) else 1.0
        val rt = if (off + minutes > 0) InsulinAction.iobRemaining(profile, off + minutes) else 1.0
        d.units * (r0 - rt)
    }

    private fun fractions(effect: List<Double?>, total: Double): List<Double> {
        var last = 0.0
        return monotone(effect.map { e -> (e?.let { it / total } ?: last).coerceIn(0.0, 1.0).also { last = it } })
    }

    /** Running maximum with the last point pinned to 1 — a cumulative curve never goes back. */
    private fun monotone(values: List<Double>): List<Double> {
        var max = 0.0
        val out = values.map { v -> maxOf(max, v).also { max = it } }.toMutableList()
        if (out.isNotEmpty()) out[out.lastIndex] = 1.0
        return out
    }

    private fun meanBySteps(series: List<List<Double?>>, steps: Int): List<Double?> =
        (0 until steps).map { i -> series.mapNotNull { it.getOrNull(i) }.takeIf { it.isNotEmpty() }?.average() }
}
