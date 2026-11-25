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
    const val LOW_MG_DL: Double = 70.0
    const val HIGH_MG_DL: Double = 180.0

    /** Null when there are no samples (nothing to report, never a fake 0%). */
    fun compute(valuesMgDl: List<Double>): TimeInRangeStats? {
        if (valuesMgDl.isEmpty()) return null
        var below = 0
        var within = 0
        var above = 0
        for (v in valuesMgDl) {
            when {
                v < LOW_MG_DL -> below++
                v > HIGH_MG_DL -> above++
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
