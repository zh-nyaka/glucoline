package org.universalcgm.drivers.libre2ble

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Translates raw sensor ADC values into glucose estimates using the user's own finger-stick
 * readings — the xDrip+-style calibration deliberately chosen for this project
 * (docs/PROTOCOL_RESEARCH.md, "Decision after Stage A": raw value + the user's own
 * finger-stick calibration; no Abbott-derived conversion algorithm is used).
 *
 * Since 2026-11-25 (owner decision) calibration is optional: without pairs, values are
 * produced with a **placeholder scale** ([DEFAULT_SLOPE]/[DEFAULT_INTERCEPT]) and marked
 * provisional. They show that the sensor is being read and the rough level, but the absolute
 * numbers can be far off; the driver marks them [QualityStatus.UNCALIBRATED] and never feeds
 * them to the alarm engine. Abbott's algorithm is still not used in any mode.
 */
class RawCalibration(
    private val pairs: List<CalibrationPair> = emptyList(),
) {
    data class CalibrationPair(
        /** Raw ADC value of the CGM sample. */
        val rawAdc: Int,
        /** Simultaneous finger-stick value in mg/dL. */
        val meterMgDl: Double,
        /** Minutes of sensor age at the time of pairing. */
        val sensorMinute: Int,
    ) {
        init {
            require(rawAdc > 0) { "rawAdc must be positive" }
            require(meterMgDl > 0 && meterMgDl.isFinite()) { "meter value must be positive" }
            require(sensorMinute >= 0) { "sensor minute must not be negative" }
        }
    }

    data class Estimate(
        /** Value in mg/dL. Always present: provisional when uncalibrated. */
        val mgDl: Double,
        /** True while there are no calibration pairs and the placeholder scale is in use. */
        val provisional: Boolean,
        /** Number of calibration pairs the estimate is based on. */
        val calibrationCount: Int,
        /** Largest absolute residual of the fit, in mg/dL. Null when uncalibrated. */
        val maxResidualMgDl: Double?,
        val slope: Double?,
        val intercept: Double?,
        /**
         * False when the computed value is physically impossible as a glucose reading
         * (outside Libre's own reportable range). Such a value must never be displayed,
         * stored or alarmed on (owner report 2026-11-26: a scan displayed −0.5 mmol/L).
         */
        val plausible: Boolean = true,
    ) {
        @Deprecated("Use provisional", ReplaceWith("provisional"))
        val calibrated: Boolean get() = !provisional
    }

    /**
     * Least-squares line over the newest pairs (capped so a stale early-wear pair cannot
     * dominate). A single pair cannot determine a slope, so it anchors the documented
     * placeholder scale ([DEFAULT_SLOPE]) through that pair — a unit slope (1 mg/dL per raw
     * unit, ~10× the physical one) produced physically impossible extrapolations (owner
     * report 2026-11-26: a scan displayed −0.5 mmol/L). No pairs at all yields the
     * placeholder scale itself with [Estimate.provisional] = true.
     *
     * When [sensorAgeMinutes] is given and newer than the newest pair, the slope is decayed
     * by the xDrip-derived Libre wear drift (~−4.8 %/day, `Calibration.java` line ~860,
     * GPL-3.0, NightscoutFoundation/xDrip): the sensor reads lower as it ages, so a
     * calibration made days ago overestimates today.
     */
    fun estimate(rawAdc: Int, sensorAgeMinutes: Int? = null): Estimate {
        val usable = pairs.sortedByDescending { it.sensorMinute }.take(MAX_PAIRS)
        if (usable.isEmpty()) {
            val value = DEFAULT_SLOPE * rawAdc + DEFAULT_INTERCEPT
            return Estimate(
                value, provisional = true, calibrationCount = 0, maxResidualMgDl = null,
                slope = DEFAULT_SLOPE, intercept = DEFAULT_INTERCEPT,
                plausible = value in MIN_PLAUSIBLE_MG_DL..MAX_PLAUSIBLE_MG_DL,
            )
        }
        var (slope, intercept) = fit(usable)
        // xDrip-derived Libre wear drift: applied multiplicatively to the VALUE (robust for
        // the degenerate single-pair line too, where the intercept dominates the slope).
        var driftFactor = 1.0
        val ageMinutes = sensorAgeMinutes
        if (ageMinutes != null && ageMinutes > usable.first().sensorMinute) {
            val daysSinceNewestPair = (ageMinutes - usable.first().sensorMinute) / 1440.0
            if (daysSinceNewestPair >= 1.0) {
                driftFactor = (1.0 - DRIFT_PER_DAY * daysSinceNewestPair).coerceIn(MIN_DRIFT_FACTOR, 1.0)
            }
        }
        val value = (slope * rawAdc + intercept) * driftFactor
        val residual = usable.maxOf { kotlin.math.abs(slope * it.rawAdc + intercept - it.meterMgDl) }
        return Estimate(
            value, provisional = false, calibrationCount = usable.size, maxResidualMgDl = residual,
            slope = slope, intercept = intercept,
            plausible = value in MIN_PLAUSIBLE_MG_DL..MAX_PLAUSIBLE_MG_DL,
        )
    }

    fun withPair(pair: CalibrationPair): RawCalibration = RawCalibration(pairs + pair)

    fun pairs(): List<CalibrationPair> = pairs.toList()

    private fun fit(pairs: List<CalibrationPair>): Pair<Double, Double> {
        if (pairs.size == 1) {
            val p = pairs[0]
            // One point cannot pin a slope: use the documented placeholder slope (~0.1
            // mg/dL per raw unit, the community-observed scale) anchored through the pair.
            // A unit slope here made every raw-unit difference a whole mg/dL and produced
            // impossible values (owner report 2026-11-26: −0.5 mmol/L on a scan).
            val slope = DEFAULT_SLOPE
            return slope to (p.meterMgDl - slope * p.rawAdc)
        }
        val n = pairs.size.toDouble()
        val sumX = pairs.sumOf { it.rawAdc.toDouble() }
        val sumY = pairs.sumOf { it.meterMgDl }
        val sumXY = pairs.sumOf { it.rawAdc.toDouble() * it.meterMgDl }
        val sumXX = pairs.sumOf { it.rawAdc.toDouble() * it.rawAdc }
        val denominator = n * sumXX - sumX * sumX
        if (kotlin.math.abs(denominator) < 1e-9) return 1.0 to (sumY / n - sumX / n)
        val slope = (n * sumXY - sumX * sumY) / denominator
        val clamped = min(max(slope, MIN_SLOPE), MAX_SLOPE)
        val intercept = (sumY - clamped * sumX) / n
        return clamped to intercept
    }

    companion object {
        /** xDrip-style cap on how many recent calibrations feed the fit. */
        const val MAX_PAIRS = 4

        /**
         * Placeholder scale used until the first finger-stick pair: a rough physical mapping
         * of the Libre 2 14-bit optical ADC (~0–16000) to mg/dL. Calibrated against
         * community observations (owner's RU gen2 sensor, day 11 of wear: raw 1860 ≈
         * 214 mg/dL → ~0.115 mg/dL per unit; earlier sensors read higher raw, so the
         * midpoint 0.1 is used). Approximate by design — values it produces are marked
         * [QualityStatus.UNCALIBRATED] and never alarm-worthy; one calibration pair
         * replaces it.
         */
        const val DEFAULT_SLOPE = 0.1
        const val DEFAULT_INTERCEPT = 0.0

        /**
         * A physically implausible slope is rejected. Libre raw ADC values span roughly
         * 0–16000 while mg/dL spans ~40–400, so real slopes are ≈0.01–0.1; the bounds are
         * generous around that.
         */
        const val MIN_SLOPE = 0.005
        const val MAX_SLOPE = 5.0

        /**
         * Libre wear drift between calibrations (xDrip `Calibration.java`: `−0.048 × days`).
         * The sensor reads lower with age; the floor matches xDrip's Libre low-slope bound.
         */
        const val DRIFT_PER_DAY = 0.048
        const val MIN_DRIFT_FACTOR = 0.5

        /**
         * Libre's own reportable glucose range (40–500 mg/dL, what a Libre reader/reader app
         * can itself display). Estimates outside it are physically impossible as glucose and
         * must never be shown, stored or alarmed on — they signal a broken calibration or a
         * corrupt raw value, not a real level (owner report 2026-11-26: −0.5 mmol/L shown).
         */
        const val MIN_PLAUSIBLE_MG_DL = 40.0
        const val MAX_PLAUSIBLE_MG_DL = 500.0
    }
}
