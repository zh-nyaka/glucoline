package org.universalcgm.core.model

import kotlin.math.roundToInt

/**
 * When to eat after the bolus (owner request 2026-11-30: «при рекомендации когда есть
 * учитывай скорость действия углеводов и инсулина»). The aim is that the insulin's
 * activity peak meets the carbs' absorption peak:
 *
 * - base = TD1 first-two-digits rule (glucose mg/dL ÷ 10), shortened when falling,
 *   lengthened when rising — calibrated for a rapid analog (NovoRapid) + a medium meal;
 * - insulin shift = half the difference of the profile's peak (delay + peak) from
 *   NovoRapid's: Fiasp ≈ −10 min, human short (Actrapid) ≈ +37 min;
 * - carb shift = (medium peak − meal peak) ÷ 3: fast +10, medium 0, slow −20;
 * - clamped to 15…60 min: the injection and the meal are ALWAYS at least 15 min apart
 *   (owner rule 2026-11-30 — never «together»).
 *
 * Below the hypo threshold there is no meal timing at all: the advice is to treat the low
 * with glucose first (callers check [GlucoseAdvice.LOW_MG_DL]). The goal of every hint is
 * no spikes and staying in range. An approximation for orientation, not dosing advice.
 */
object MealTiming {
    private const val REFERENCE_INSULIN_PEAK_MIN = 85 // NovoRapid: 10 delay + 75 peak
    const val MIN_WAIT_MIN = 15
    const val MAX_WAIT_MIN = 60

    fun waitMinutes(
        glucoseMgDl: Double?,
        trendMgDlPerMin: Double?,
        insulin: InsulinProfile?,
        kind: CarbKind,
        /** The class's absorption peak — personal when learned ([ForecastLearning.Factors.carbPeakMinutes]). */
        carbPeakMinutes: Int = kind.peakMinutes,
    ): Int {
        val trend = trendMgDlPerMin ?: 0.0
        var base = glucoseMgDl?.roundToInt()?.div(10) ?: 15
        if (trend <= -1.0) base = (base * 0.6).toInt().coerceAtLeast(5)
        if (trend >= 1.0) base = (base * 1.5).toInt()
        val insulinShift = insulin?.let { (it.delayMinutes + it.peakMinutes - REFERENCE_INSULIN_PEAK_MIN) / 2.0 } ?: 0.0
        val carbShift = (CarbKind.MEDIUM.peakMinutes - carbPeakMinutes) / 3.0
        return (base + insulinShift + carbShift).roundToInt().coerceIn(MIN_WAIT_MIN, MAX_WAIT_MIN)
    }

    /** The wait for every carb speed, fast → slow. */
    fun waitsByKind(
        glucoseMgDl: Double?,
        trendMgDlPerMin: Double?,
        insulin: InsulinProfile?,
        carbPeakMinutes: (CarbKind) -> Int = { it.peakMinutes },
    ): Map<CarbKind, Int> =
        CarbKind.entries.associateWith { waitMinutes(glucoseMgDl, trendMgDlPerMin, insulin, it, carbPeakMinutes(it)) }

    /** «~15 мин» — one wait as text. */
    fun format(minutes: Int, english: Boolean): String =
        if (english) "~$minutes min" else "~$minutes мин"
}
