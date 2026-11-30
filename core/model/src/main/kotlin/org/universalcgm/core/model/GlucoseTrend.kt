package org.universalcgm.core.model

import java.time.Duration
import java.time.Instant

/** The CGM rate of change shared by the dashboard, the calculator and the drivers. */
object GlucoseTrend {
    /**
     * mg/dL per minute between the newest point and the latest one 3–15 min before it.
     * When no point falls in that window, [fallbackToOldest] measures against the oldest
     * point instead of giving up. Null when the span is under 3 min. [points] are
     * (time, mg/dL) pairs sorted oldest first.
     */
    fun rateMgDlPerMin(points: List<Pair<Instant, Double>>, fallbackToOldest: Boolean = false): Double? {
        if (points.size < 2) return null
        val newest = points.last()
        val baseline = points.dropLast(1).lastOrNull { minutesBetween(it.first, newest.first) in 3.0..15.0 }
            ?: if (fallbackToOldest) points.first() else return null
        val minutes = minutesBetween(baseline.first, newest.first)
        return if (minutes >= 3.0) (newest.second - baseline.second) / minutes else null
    }

    /** [rateMgDlPerMin] over measurements sorted oldest first. */
    fun rateOf(sorted: List<Measurement>, fallbackToOldest: Boolean = false): Double? =
        rateMgDlPerMin(sorted.map { it.measuredAt to it.valueMgDl }, fallbackToOldest)

    private fun minutesBetween(from: Instant, to: Instant): Double =
        Duration.between(from, to).toMillis() / 60_000.0
}
