package org.universalcgm.core.model

import kotlin.math.roundToInt

/**
 * Insulin dose calculator (owner request 2026-11-27): carbs + current glucose → units
 * + when to eat. Uses the TD1 method's first-two-digits rule for the wait.
 *
 * Formula:
 * - foodUnits = carbs ÷ carbRatio
 * - correctionUnits = (glucose − target) ÷ ISF − insulin on board (only above target;
 *   IOB is subtracted so a new dose never stacks on the previous one — owner 2026-11-30)
 * - total = max(0, foodUnits + correctionUnits), rounded to 0.5 U
 * - wait = [MealTiming]: first two digits of glucose in mg/dL, adjusted by trend, by the
 *   carb speed and by the insulin's speed; always 15–60 min (owner request 2026-11-30)
 * - below [GlucoseAdvice.LOW_MG_DL]: no dose advice — treat the low with glucose first
 *
 * Educational calculator, not medical advice.
 */
object BolusCalculator {

    data class Result(
        /** Total recommended dose, units (rounded to 0.5). */
        val units: Double,
        /** The food component, units. */
        val foodUnits: Double,
        /** The correction component after the IOB deduction, units (0 at/below target). */
        val correctionUnits: Double,
        /** Minutes between the injection and eating — at least [MealTiming.MIN_WAIT_MIN]. */
        val waitMinutes: Int,
        /** The full advice line (ru or en). */
        val adviceText: String,
        /** Insulin on board that was subtracted from the correction, units. */
        val iobDeducted: Double = 0.0,
        /** Glucose is below the hypo threshold: treat it first, don't inject for food now. */
        val treatLowFirst: Boolean = false,
    )

    /**
     * Correction-only calculator (owner request 2026-11-27): how many units to drop
     * glucose by a target amount in mmol/L, minus the insulin still on board.
     *
     * @param dropMmolL how many mmol/L to drop (e.g. 3.0 to go from 10.2 to ~7.2)
     * @param isfMgDlPerUnit insulin sensitivity factor (mg/dL per unit)
     * @param iobUnits bolus insulin still acting, units
     */
    fun correctionUnits(dropMmolL: Double, isfMgDlPerUnit: Double, iobUnits: Double = 0.0): Double {
        if (isfMgDlPerUnit <= 0) return 0.0
        val dropMgDl = GlucoseConversion.mmolToMgDl(dropMmolL)
        return roundHalf(dropMgDl / isfMgDlPerUnit - iobUnits)
    }

    /**
     * @param carbsGrams carbs in the planned meal
     * @param glucoseMgDl current CGM glucose, mg/dL
     * @param carbRatioGPerUnit carb ratio (g/U) — from the estimator or manual
     * @param isfMgDlPerUnit insulin sensitivity factor (mg/dL per unit)
     * @param targetMgDl target glucose, mg/dL (the target range midpoint)
     * @param trendMgDlPerMin current rate of change (for the wait adjustment)
     * @param iobUnits bolus insulin still acting — subtracted from the correction
     */
    fun calculate(
        carbsGrams: Double,
        glucoseMgDl: Double?,
        carbRatioGPerUnit: Double,
        isfMgDlPerUnit: Double,
        targetMgDl: Double = 120.0,
        trendMgDlPerMin: Double? = null,
        english: Boolean = false,
        /** Speed of the planned meal; MEDIUM keeps the plain TD1 rule. */
        carbKind: CarbKind = CarbKind.MEDIUM,
        /** The bolus insulin to inject; null = a rapid analog (the TD1 reference). */
        insulin: InsulinProfile? = null,
        iobUnits: Double = 0.0,
    ): Result {
        val foodUnits = if (carbRatioGPerUnit > 0) carbsGrams / carbRatioGPerUnit else 0.0
        val rawCorrection = if (glucoseMgDl != null && glucoseMgDl > targetMgDl && isfMgDlPerUnit > 0) {
            (glucoseMgDl - targetMgDl) / isfMgDlPerUnit
        } else {
            0.0
        }
        val iobDeducted = minOf(rawCorrection, iobUnits.coerceAtLeast(0.0))
        val correction = rawCorrection - iobDeducted
        val total = roundHalf(foodUnits + correction)
        val wait = MealTiming.waitMinutes(glucoseMgDl, trendMgDlPerMin, insulin, carbKind)
        val falling = trendMgDlPerMin ?: 0.0
        val totalStr = formatAmount(total)

        if (glucoseMgDl != null && glucoseMgDl < GlucoseAdvice.LOW_MG_DL) {
            val text = if (english) {
                "Glucose is low — treat it first: 15 g of glucose, recheck in 15 min. Count the meal dose once back in range"
            } else {
                "Глюкоза низкая — сначала купируй: 15 г глюкозы, перепроверь через 15 мин. Дозу на еду считай, когда вернёшься в диапазон"
            }
            return Result(total, foodUnits, correction, wait, text, iobDeducted, treatLowFirst = true)
        }

        val advice = buildString {
            if (english) {
                append("Inject ${totalStr} U")
                if (correction > 0.5) append(" (incl. ${"%.1f".format(correction)} U correction)")
                append(", eat in ~$wait min")
                if (falling <= -1.0) append(" (falling — shorter wait)")
                if (falling >= 1.0) append(" (rising — longer wait)")
            } else {
                append("Колю ${totalStr} ЕД")
                if (correction > 0.5) append(" (вкл. ${"%.1f".format(correction)} ЕД коррекции)")
                append(", ем через ~$wait мин")
                if (falling <= -1.0) append(" (падает — ждать короче)")
                if (falling >= 1.0) append(" (растёт — ждать дольше)")
            }
        }
        return Result(total, foodUnits, correction, wait, advice, iobDeducted)
    }

    private fun roundHalf(units: Double): Double = (kotlin.math.max(0.0, units) * 2).roundToInt() / 2.0
}
