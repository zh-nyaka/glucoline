package org.universalcgm.core.model

import java.time.Duration
import java.time.Instant

/** Glucose at an arbitrary moment from a sorted CGM series. */
object CgmSampling {
    /**
     * Linear interpolation between the readings around [at] when they are at most
     * [maxGapMinutes] apart; otherwise the nearest reading within [toleranceMinutes];
     * null when there is none.
     */
    fun valueAt(sorted: List<Measurement>, at: Instant, toleranceMinutes: Long, maxGapMinutes: Long): Double? {
        if (sorted.isEmpty()) return null
        var lo = 0
        var hi = sorted.size - 1
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (sorted[mid].measuredAt < at) lo = mid + 1 else hi = mid
        }
        val after = sorted[lo].takeIf { it.measuredAt >= at }
        val before = (if (after == null) sorted[lo] else sorted.getOrNull(lo - 1))?.takeIf { it.measuredAt <= at }
        if (before != null && after != null && Duration.between(before.measuredAt, after.measuredAt).toMinutes() <= maxGapMinutes) {
            val span = Duration.between(before.measuredAt, after.measuredAt).toMillis().toDouble()
            if (span <= 0) return before.valueMgDl
            val f = Duration.between(before.measuredAt, at).toMillis() / span
            return before.valueMgDl + (after.valueMgDl - before.valueMgDl) * f
        }
        return listOfNotNull(before, after)
            .minByOrNull { kotlin.math.abs(Duration.between(it.measuredAt, at).toMillis()) }
            ?.takeIf { kotlin.math.abs(Duration.between(it.measuredAt, at).toMinutes()) <= toleranceMinutes }
            ?.valueMgDl
    }
}
