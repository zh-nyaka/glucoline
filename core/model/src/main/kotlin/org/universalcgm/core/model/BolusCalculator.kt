package org.universalcgm.core.model

import kotlin.math.roundToInt

/**
 * Insulin dose calculator (owner request 2026-11-27): carbs + current glucose → units
 * + when to eat. Uses the TD1 method's first-two-digits rule for the wait.
 *
 * Formula:
 * - foodUnits = carbs ÷ carbRatio
 * - correctionUnits = (glucose − target) ÷ ISF (only when glucose is above target)
 * - total = max(0, foodUnits + correctionUnits), rounded to 0.5 U
 * - wait = first two digits of glucose in mg/dL, adjusted by trend
 *
 * Educational calculator, not medical advice.
 */
object BolusCalculator {

    data class Result(
        /** Total recommended dose, units (rounded to 0.5). */
        val units: Double,
        /** The food component, units. */
        val foodUnits: Double,
        /** The correction component, units (0 when at/below target). */
        val correctionUnits: Double,
        /** Minutes to wait between injection and eating (TD1 rule). */
        val waitMinutes: Int,
        /** The full advice line (ru or en). */
        val adviceText: String,
    )

    /**
     * @param carbsGrams carbs in the planned meal
     * @param glucoseMgDl current CGM glucose, mg/dL
     * @param carbRatioGPerUnit carb ratio (g/U) — from the estimator or manual
     * @param isfMgDlPerUnit insulin sensitivity factor (mg/dL per unit) — from the
     *        estimator or manual
     * @param targetMgDl target glucose, mg/dL (from settings, default 120)
     * @param trendMgDlPerMin current rate of change (for the wait adjustment)
     * @param english text language
     */
    /**
     * Correction-only calculator (owner request 2026-11-27): how many units to drop
     * glucose by a target amount in mmol/L.
     *
     * @param dropMmolL how many mmol/L to drop (e.g. 3.0 to go from 10.2 to ~7.2)
     * @param isfMgDlPerUnit insulin sensitivity factor (mg/dL per unit)
     */
    fun correctionUnits(dropMmolL: Double, isfMgDlPerUnit: Double): Double {
        if (isfMgDlPerUnit <= 0) return 0.0
        val dropMgDl = GlucoseConversion.mmolToMgDl(dropMmolL)
        return (kotlin.math.max(0.0, dropMgDl / isfMgDlPerUnit) * 2).roundToInt() / 2.0
    }

    fun calculate(
        carbsGrams: Double,
        glucoseMgDl: Double?,
        carbRatioGPerUnit: Double,
        isfMgDlPerUnit: Double,
        targetMgDl: Double = 120.0,
        trendMgDlPerMin: Double? = null,
        english: Boolean = false,
    ): Result {
        // Food component: how many units cover the carbs.
        val foodUnits = if (carbRatioGPerUnit > 0) carbsGrams / carbRatioGPerUnit else 0.0

        // Correction: only when above target.
        val correction = if (glucoseMgDl != null && glucoseMgDl > targetMgDl && isfMgDlPerUnit > 0) {
            (glucoseMgDl - targetMgDl) / isfMgDlPerUnit
        } else {
            0.0
        }

        // Total, rounded to 0.5 U, never negative.
        val rawTotal = foodUnits + correction
        val total = (kotlin.math.max(0.0, rawTotal) * 2).roundToInt() / 2.0

        // Wait: TD1 first-two-digits rule, shifted by trend.
        var wait = glucoseMgDl?.roundToInt()?.div(10) ?: 15
        val falling = trendMgDlPerMin ?: 0.0
        if (falling <= -1.0) wait = (wait * 0.6).toInt().coerceAtLeast(5)
        if (falling >= 1.0) wait = (wait * 1.5).toInt()

        // Advice text
        val mmol = glucoseMgDl?.let { GlucoseAdvice.mgDlToMmol(it) }
        val totalStr = if (total == total.toInt().toDouble()) "${total.toInt()}" else "${total}"
        val advice = buildString {
            if (english) {
                append("Inject ${totalStr}U")
                if (correction > 0.5) append(" (incl. ${"%.1f".format(correction)}U correction)")
                if (mmol != null && mmol < 5.0) {
                    append(" and eat together — you're low")
                } else if (mmol != null && mmol < 5.5 && kotlin.math.abs(falling) < 0.5) {
                    append(" and eat together — glucose is flat and low")
                } else {
                    append(", eat in ~${wait} min")
                    if (falling <= -1.0) append(" (falling — shorter wait)")
                    if (falling >= 1.0) append(" (rising — longer wait)")
                }
            } else {
                append("Колю ${totalStr} ЕД")
                if (correction > 0.5) append(" (вкл. ${"%.1f".format(correction)} ЕД коррекции)")
                if (mmol != null && mmol < 5.0) {
                    append(" и ем сразу — глюкоза низкая")
                } else if (mmol != null && mmol < 5.5 && kotlin.math.abs(falling) < 0.5) {
                    append(" и ем сразу — глюкоза низкая и ровная")
                } else {
                    append(", ем через ~${wait} мин")
                    if (falling <= -1.0) append(" (падает — ждать короче)")
                    if (falling >= 1.0) append(" (растёт — ждать дольше)")
                }
            }
        }

        return Result(total, foodUnits, correction, wait, advice)
    }
}
