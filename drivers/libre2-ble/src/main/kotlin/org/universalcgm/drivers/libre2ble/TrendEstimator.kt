package org.universalcgm.drivers.libre2ble

import org.universalcgm.core.model.TrendDirection
import java.time.Instant
import org.universalcgm.core.model.GlucoseTrend

/**
 * Libre-style trend arrow from the recent estimates (owner request 2026-11-25): the rate of
 * change in mg/dL per minute over the last minutes. Thresholds follow the Libre convention:
 * ≥ +2 fast rising, ≥ +0.5 rising, ±0.5 stable, mirrored for falling.
 *
 * The newest six estimates are kept; the arrow compares the newest point against the oldest
 * point 3–15 minutes back (or the very first point as a fallback), so a single noisy pair
 * cannot flip the arrow.
 */
internal class TrendEstimator {
    private val points = ArrayDeque<Pair<Instant, Double>>()

    /** Adds one estimate to the window; called on every accepted value (NFC or BLE). */
    fun record(valueMgDl: Double, at: Instant) {
        synchronized(points) {
            points.addLast(at to valueMgDl)
            while (points.size > WINDOW) points.removeFirst()
        }
    }

    /** The arrow for the estimates recorded so far; null until two points are ≥3 min apart. */
    fun current(): TrendDirection? {
        val window = synchronized(points) { points.toList() }
        return GlucoseTrend.rateMgDlPerMin(window, fallbackToOldest = true)?.let(TrendDirection::fromRateMgDlPerMin)
    }

    private companion object {
        const val WINDOW = 6
    }
}
