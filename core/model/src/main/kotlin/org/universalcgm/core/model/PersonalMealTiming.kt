package org.universalcgm.core.model

/**
 * Personal meal timing: finds the eating wait that best compensates THIS user's insulin
 * and carb curves (owner request 2026-12-15: «чтоб смотрел на то как инсулин действует
 * по графику и как углеводы действуют по графику на реальном человеке и подбирал так
 * чтоб они компенсировали друг друга без резких пиков»).
 *
 * Instead of the TD1 first-two-digits formula ([MealTiming]), this SIMULATES the
 * glucose curve — inject now, eat after W minutes — for W from 10 to 60, scores each
 * by the peak excursion above the target, and returns the smoothest W. Uses the
 * personal coefficients (ISF/CR), the personal carb peaks (ForecastLearning) and the
 * chosen insulin profile — the same machinery the calculator's strategy uses.
 *
 * Falls back to [MealTiming.waitMinutes] when the personal data is missing (no ISF or
 * carb ratio yet — the simulation needs them to be meaningful).
 */
object PersonalMealTiming {

    /**
     * The optimal wait per carb speed, found by simulation. Null when the personal model
     * is not ready (no coefficients); the caller falls back to [MealTiming.waitsByKind].
     *
     * @param coefficients the user's ISF/CR — the simulation's scale.
     * @param insulin the bolus insulin profile (Fiasp, aspart…).
     * @param carbPeaks personal absorption peaks per speed, minutes (ForecastLearning).
     * @param glucoseMgDl the current glucose — the curve starts here.
     * @param targetMgDl where the curve should stay.
     * @param trendMgDlPerMin the current rate of change.
     */
    fun optimalWaits(
        coefficients: GlucoseCoefficients?,
        insulin: InsulinProfile?,
        carbPeaks: Map<CarbKind, Int>,
        glucoseMgDl: Double?,
        targetMgDl: Double,
        trendMgDlPerMin: Double? = null,
    ): Map<CarbKind, Int>? {
        if (coefficients == null || glucoseMgDl == null || insulin == null) return null
        if (coefficients.isfMgDl <= 0 || coefficients.carbRatio <= 0) return null
        return CarbKind.entries.associateWith { kind ->
            val peak = carbPeaks[kind] ?: kind.peakMinutes
            val curve = CarbCurve.forPeak(peak)
            optimalWait(
                coefficients = coefficients,
                insulin = insulin,
                curve = curve,
                glucoseMgDl = glucoseMgDl,
                targetMgDl = targetMgDl,
                trendMgDlPerMin = trendMgDlPerMin,
            )
        }
    }

    /** The smoothest wait for ONE carb curve: try 10..60, pick the lowest peak excursion. */
    internal fun optimalWait(
        coefficients: GlucoseCoefficients,
        insulin: InsulinProfile,
        curve: CarbCurve,
        glucoseMgDl: Double,
        targetMgDl: Double,
        trendMgDlPerMin: Double? = null,
    ): Int {
        // A representative simulation: 1 U of insulin, 10 g of carbs — the RATIO is what
        // matters, and this keeps the numbers readable. The wait time is independent of
        // the absolute amounts (they scale the curve, not the timing).
        val insulinEvents = listOf(InsulinEvent(0.0, 1.0, insulin))
        val carbGrams = 10.0 / (coefficients.isfMgDl / coefficients.carbRatio)
        var best = MealTiming.MIN_WAIT_MIN
        var bestScore = Double.MAX_VALUE
        for (wait in 5..90 step 5) {
            val carbEvents = listOf(CarbEvent(wait.toDouble(), carbGrams, curve))
            val prediction = GlucosePredictor.predict(
                glucoseMgDl, trendMgDlPerMin, insulinEvents, carbEvents, coefficients, 180,
            )
            // The score: how far the curve strays from the target — both up AND down.
            // The smoothest timing keeps glucose closest to the target throughout.
            val score = prediction.maxOfOrNull { p -> kotlin.math.abs(p.mgDl - targetMgDl) } ?: continue
            if (score < bestScore) {
                bestScore = score
                best = wait
            }
        }
        return best.coerceIn(MealTiming.MIN_WAIT_MIN, MealTiming.MAX_WAIT_MIN)
    }
}

/** A generic carb absorption curve for a given peak time (the dm61 shape). */
private fun CarbCurve.Companion.forPeak(peakMinutes: Int): CarbCurve {
    // The dm61 shape parameterised by the peak: a "carb profile" with delay=0.
    val profile = InsulinProfile(
        id = "carb-peak-$peakMinutes",
        name = "carb",
        kind = InsulinKind.RAPID,
        peakMinutes = peakMinutes,
        durationMinutes = peakMinutes * 4,
        delayMinutes = 0,
    )
    return CarbCurve { m -> if (m <= 0) 0.0 else 1.0 - InsulinAction.iobRemaining(profile, m) }
}
