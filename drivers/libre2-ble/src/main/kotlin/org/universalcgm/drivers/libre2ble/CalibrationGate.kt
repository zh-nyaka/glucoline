package org.universalcgm.drivers.libre2ble

import org.universalcgm.core.model.Measurement
import java.time.Duration
import java.time.Instant

/**
 * Decides whether a finger-stick value may become a calibration pair (owner request
 * 2026-12-04, export 2026-11-25…12-04: half of the auto-calibrations were taken on a
 * 2–4 mg/dL/min rise or during a BLE drop-out, and each one re-anchored the line through a
 * pair skewed by the 5–15 min blood→interstitial lag). xDrip refuses calibrations on a
 * moving level for the same reason.
 *
 * A pair is accepted only when:
 *  - the sensor value it would pair with is fresh (≤ [MAX_FRAME_AGE]);
 *  - the CGM has at least [MIN_POINTS] values spanning ≥ [MIN_SPAN] of the last
 *    [RATE_WINDOW] (otherwise stability is unknown — right after a drop-out);
 *  - the least-squares rate over that window is within ±[MAX_RATE_MG_DL_PER_MIN];
 *  - it is not the same meter value entered again within [DUPLICATE_WINDOW_MINUTES].
 *
 * A rejected value is still saved as a meter reading; it only does not calibrate.
 */
object CalibrationGate {
    sealed interface Verdict {
        data object Accept : Verdict

        /** [reason] is a stable log code; [rateMgDlPerMin] is set for [UNSTABLE]. */
        data class Reject(val reason: String, val rateMgDlPerMin: Double? = null) : Verdict
    }

    const val STALE_FRAME = "stale_frame"
    const val NOT_ENOUGH_DATA = "not_enough_data"
    const val UNSTABLE = "unstable"
    const val DUPLICATE = "duplicate"

    val MAX_FRAME_AGE: Duration = Duration.ofMinutes(3)
    val RATE_WINDOW: Duration = Duration.ofMinutes(15)
    val MIN_SPAN: Duration = Duration.ofMinutes(8)
    const val MIN_POINTS = 5
    const val MAX_RATE_MG_DL_PER_MIN = 1.0
    const val DUPLICATE_WINDOW_MINUTES = 10
    const val DUPLICATE_TOLERANCE_MG_DL = 1.0

    /**
     * @param history the driver's recent CGM values (any order).
     * @param lastFrameAt when the raw value to be paired was received.
     * @param sensorMinute the sensor minute of that raw value.
     * @param pairs the calibration pairs already stored for this sensor.
     */
    fun check(
        meterMgDl: Double,
        now: Instant,
        lastFrameAt: Instant?,
        sensorMinute: Int?,
        history: List<Measurement>,
        pairs: List<RawCalibration.CalibrationPair>,
    ): Verdict {
        if (lastFrameAt == null || Duration.between(lastFrameAt, now) > MAX_FRAME_AGE) {
            return Verdict.Reject(STALE_FRAME)
        }
        if (sensorMinute != null && pairs.any {
                sensorMinute - it.sensorMinute in 0..DUPLICATE_WINDOW_MINUTES &&
                    kotlin.math.abs(it.meterMgDl - meterMgDl) < DUPLICATE_TOLERANCE_MG_DL
            }
        ) {
            return Verdict.Reject(DUPLICATE)
        }
        val rate = rateMgDlPerMin(history, now) ?: return Verdict.Reject(NOT_ENOUGH_DATA)
        if (kotlin.math.abs(rate) > MAX_RATE_MG_DL_PER_MIN) return Verdict.Reject(UNSTABLE, rate)
        return Verdict.Accept
    }

    /**
     * Least-squares slope over the last [RATE_WINDOW] — robust to the ~2 mg/dL minute-to-
     * minute noise that a two-point rate amplifies. Null without enough coverage.
     */
    internal fun rateMgDlPerMin(history: List<Measurement>, now: Instant): Double? {
        val from = now.minus(RATE_WINDOW)
        val points = history.filter { !it.measuredAt.isBefore(from) && !it.measuredAt.isAfter(now) }
            .sortedBy { it.measuredAt }
        if (points.size < MIN_POINTS) return null
        if (Duration.between(points.first().measuredAt, points.last().measuredAt) < MIN_SPAN) return null
        val xs = points.map { Duration.between(from, it.measuredAt).toMillis() / 60_000.0 }
        val ys = points.map { it.valueMgDl }
        val mx = xs.average()
        val my = ys.average()
        var num = 0.0
        var den = 0.0
        for (i in xs.indices) {
            num += (xs[i] - mx) * (ys[i] - my)
            den += (xs[i] - mx) * (xs[i] - mx)
        }
        return if (den < 1e-9) null else num / den
    }
}
