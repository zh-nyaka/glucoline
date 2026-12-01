package org.universalcgm.core.model

import java.time.Duration
import java.time.Instant

/**
 * Meals still absorbing, as prediction events (negative offsets; a planned meal just ahead
 * is positive). A meal recorded under a
 * measured dish of «Моя еда» runs on that dish's OWN curve and strength (owner request
 * 2026-12-01: «если только что съели блюдо из Моей еды, для него точнее его кривая»);
 * any other meal on its speed class's generic curve.
 */
object RecentCarbs {
    const val HOURS = 6L
    /**
     * A meal recorded ahead of time — a started dish plan records it at its planned time
     * (owner 2026-12-01) — counts from this far ahead: between the first shot and the meal
     * the forecast must see the food coming, not «insulin without food».
     */
    const val AHEAD_MIN = 120L

    /**
     * @param dishes analysed dishes; only those with a measured curve and rise are used
     * @param coefficients УК/ФЧИ to turn the dish's measured rise into effective grams;
     *        null = the labelled grams on the dish's curve
     * @param glucoseMgDl the glucose the prediction starts at — the predictor applies the
     *        carb sensitivity there, so the effective grams are counted there too
     */
    fun events(
        meals: List<CarbMeal>,
        at: Instant,
        dishes: List<FoodResponseAnalyzer.Response> = emptyList(),
        coefficients: GlucoseCoefficients? = null,
        glucoseMgDl: Double? = null,
        /** The learned strength of a speed class ([ForecastLearning.Factors.carb]); a measured dish keeps its own. */
        carbFactor: (CarbKind) -> Double = { 1.0 },
        /** The class's curve — on the personal time scale ([ForecastLearning.Factors.carbCurve]). */
        curveFor: (CarbKind) -> CarbCurve = CarbCurve::of,
    ): List<CarbEvent> = meals.mapNotNull { m ->
        val minutes = Duration.between(m.eatenAt, at).toMinutes()
        if (minutes < -AHEAD_MIN || minutes > HOURS * 60) return@mapNotNull null
        val dish = dishes.firstOrNull { it.food.matches(m) && it.curve != null && it.risePerGramMgDl != null }
        if (dish == null) return@mapNotNull CarbEvent(-minutes.toDouble(), m.carbsGrams * carbFactor(m.kind), curveFor(m.kind))
        val grams = if (coefficients != null && glucoseMgDl != null) {
            dish.effectiveGrams(m.carbsGrams, coefficients.crAt(glucoseMgDl), coefficients.isfAt(glucoseMgDl))
        } else null
        CarbEvent(-minutes.toDouble(), grams ?: m.carbsGrams, dish.curve!!)
    }
}
