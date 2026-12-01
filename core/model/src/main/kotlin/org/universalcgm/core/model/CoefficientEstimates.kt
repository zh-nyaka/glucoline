package org.universalcgm.core.model

import java.time.Instant

/**
 * The coefficients the calculator consumes, estimated from the user's own records
 * (owner request 2026-11-27): ISF = the correction-test median, else the 1800 rule;
 * the carb ratio = the meal-analysis median through that ISF.
 */
object CoefficientEstimates {
    /** The 1800 rule over the recorded TDD, mg/dL/U; null without doses. */
    fun isf1800(doses: List<InsulinDose>, now: Instant): Double? {
        val tdd = CarbRatioEstimator.tdd(doses, now)
        return if (tdd > 0) 1800.0 / tdd else null
    }

    /** Correction-test median ISF, else the 1800 rule, mg/dL/U. */
    fun isf(
        doses: List<InsulinDose>,
        meals: List<CarbMeal>,
        cgm: List<Measurement>,
        now: Instant,
        drift: BasalDriftRate = BasalDriftRate.NONE,
    ): Double? =
        InsulinSensitivityEstimator.estimate(doses, meals, cgm, now, drift = drift).let { it.medianIsfMgDl ?: it.reference1800 }

    /** Meal-analysis median carb ratio (g/U) through [isfMgDl]; null when unsupported by the data. */
    fun carbRatio(
        doses: List<InsulinDose>,
        meals: List<CarbMeal>,
        cgm: List<Measurement>,
        now: Instant,
        isfMgDl: Double? = isf(doses, meals, cgm, now),
        /** Pass the matching [isfMgDl] too — the default one is estimated without the drift. */
        drift: BasalDriftRate = BasalDriftRate.NONE,
    ): Double? {
        val isf = isfMgDl ?: return null
        return CarbRatioEstimator.estimate(meals, doses, cgm, isf, now, drift = drift)?.medianCarbRatio
    }
}
