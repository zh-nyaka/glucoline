package org.universalcgm.core.charts

/**
 * Time in Range over the selected window: the share of CGM samples inside the target band.
 * Standard CGM reporting band (70–180 mg/dL = 3.9–10.0 mmol/L); percentages are rounded
 * and add up to 100. Only meaningful for CGM data (owner request 2026-11-25).
 */
data class TimeInRangeStats(
    val belowPercent: Int,
    val inRangePercent: Int,
    val abovePercent: Int,
    val sampleCount: Int,
)

object TimeInRange {
    const val DEFAULT_LOW_MG_DL: Double = 70.0
    const val DEFAULT_HIGH_MG_DL: Double = 180.0
    const val LOW_MG_DL: Double = DEFAULT_LOW_MG_DL
    const val HIGH_MG_DL: Double = DEFAULT_HIGH_MG_DL

    /** Null when there are no samples (nothing to report, never a fake 0%). */
    fun compute(valuesMgDl: List<Double>): TimeInRangeStats? =
        compute(valuesMgDl, LOW_MG_DL, HIGH_MG_DL)

    /**
     * With a custom target band (owner request 2026-11-26: the range lives in Настройки
     * and defaults to the standard 70–180).
     */
    fun compute(valuesMgDl: List<Double>, lowMgDl: Double, highMgDl: Double): TimeInRangeStats? {
        if (valuesMgDl.isEmpty()) return null
        var below = 0
        var within = 0
        var above = 0
        for (v in valuesMgDl) {
            when {
                v < lowMgDl -> below++
                v > highMgDl -> above++
                else -> within++
            }
        }
        val n = valuesMgDl.size
        return TimeInRangeStats(
            belowPercent = below * 100 / n,
            inRangePercent = within * 100 / n,
            abovePercent = above * 100 / n,
            sampleCount = n,
        )
    }
}

/**
 * Estimated HbA1c (owner request 2026-11-26): the mean-glucose formula from the ADAG
 * study (Nathan et al., Diabetes Care 2008): %HbA1c = 46.7 + mean(mg/dL) / 28.7 —
 * rounded to 0.1. Works from the mean of the CGM samples in the selected window; the
 * shorter the window, the rougher the number (classic HbA1c reflects ~3 months).
 */
object HbA1cEstimate {
    fun compute(valuesMgDl: List<Double>): Double? {
        if (valuesMgDl.isEmpty()) return null
        val mean = valuesMgDl.sum() / valuesMgDl.size
        return kotlin.math.round((46.7 + mean / 28.7) * 10.0) / 10.0
    }
}