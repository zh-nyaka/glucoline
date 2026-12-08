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
     * A line **anchored at the newest calibration pair** (owner report 2026-11-30: the
     * plain least-squares fit over up to [MAX_PAIRS] pairs had a flat slope and a huge
     * intercept — a scan at raw 1226 showed 161 mg/dL while the meter read 97.3, and
     * adding the meter value barely moved the number). The line now passes EXACTLY through
     * the newest pair, so right after a finger-stick calibration the display reproduces the
     * meter value; older pairs only shape the slope, weighted by recency
     * ([WEIGHT_HALF_LIFE_DAYS]). This mirrors how xDrip re-anchors the intercept at the
     * last calibration when its slope is clamped (`Calibration.java`, calculate_w_l_s) and
     * how Juggluco applies each calibration from its time forward (`calculate.cpp`).
     *
     * A single pair cannot determine a slope, so it anchors the documented placeholder
     * scale ([DEFAULT_SLOPE]) through that pair — a unit slope (1 mg/dL per raw unit,
     * ~10× the physical one) produced physically impossible extrapolations (owner report
     * 2026-11-26: a scan displayed −0.5 mmol/L). No pairs at all yields the placeholder
     * scale itself with [Estimate.provisional] = true.
     *
     * When [sensorAgeMinutes] is given and newer than the anchor pair, the value is decayed
     * by the xDrip-derived Libre wear drift (~−4.8 %/day, `Calibration.java`
     * slopeOOBHandler: `1.1 − 0.048 × sensor_age_days`, GPL-3.0,
     * NightscoutFoundation/xDrip): the sensor's raw→glucose ratio falls with age, so a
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
        // A finger-stick value outside the meter range 1.1–33.3 mmol/L (owner 2026-11-27)
        // is a typo or a "LO/HI" display, not a calibration point: it never feeds the fit.
        // If every stored pair is absurd, fall back to the raw list rather than pretending
        // the sensor is uncalibrated.
        val fittable = usable.filter { it.meterMgDl in MIN_PLAUSIBLE_MG_DL..MAX_PLAUSIBLE_MG_DL }
            .ifEmpty { usable }
        val anchor = fittable.first()
        val (slope, intercept) = fit(fittable)
        // xDrip-derived Libre wear drift: applied multiplicatively to the VALUE (robust for
        // the degenerate single-pair line too, where the intercept dominates the slope).
        var driftFactor = 1.0
        val ageMinutes = sensorAgeMinutes
        if (ageMinutes != null && ageMinutes > anchor.sensorMinute) {
            val daysSinceNewestPair = (ageMinutes - anchor.sensorMinute) / 1440.0
            if (daysSinceNewestPair >= 1.0) {
                driftFactor = (1.0 - DRIFT_PER_DAY * daysSinceNewestPair).coerceIn(MIN_DRIFT_FACTOR, 1.0)
            }
        }
        val value = (slope * rawAdc + intercept) * driftFactor
        val residual = fittable.maxOf { kotlin.math.abs(slope * it.rawAdc + intercept - it.meterMgDl) }
        return Estimate(
            value, provisional = false, calibrationCount = usable.size, maxResidualMgDl = residual,
            slope = slope, intercept = intercept,
            plausible = value in MIN_PLAUSIBLE_MG_DL..MAX_PLAUSIBLE_MG_DL,
        )
    }

    fun withPair(pair: CalibrationPair): RawCalibration = RawCalibration(pairs + pair)

    fun pairs(): List<CalibrationPair> = pairs.toList()

    /**
     * Weighted least squares **through the newest pair** ([pairs] is sorted newest-first):
     * slope = Σ w·Δx·Δy / Σ w·Δx² over the older pairs' deviations from the anchor, with
     * weights decaying by half-life so a days-old early-wear pair cannot dominate. The
     * intercept is then fixed so the line passes through the anchor exactly.
     */
    private fun fit(pairs: List<CalibrationPair>): Pair<Double, Double> {
        val anchor = pairs.first()
        if (pairs.size == 1) {
            // One point cannot pin a slope: use the documented placeholder slope (~0.1
            // mg/dL per raw unit, the community-observed scale) anchored through the pair.
            // A unit slope here made every raw-unit difference a whole mg/dL and produced
            // impossible values (owner report 2026-11-26: −0.5 mmol/L on a scan).
            val slope = DEFAULT_SLOPE
            return slope to (anchor.meterMgDl - slope * anchor.rawAdc)
        }
        var num = 0.0
        var den = 0.0
        for (i in 1 until pairs.size) {
            val p = pairs[i]
            val ageDays = (anchor.sensorMinute - p.sensorMinute).coerceAtLeast(0) / 1440.0
            val weight = Math.pow(0.5, ageDays / WEIGHT_HALF_LIFE_DAYS)
            val dx = (p.rawAdc - anchor.rawAdc).toDouble()
            num += weight * dx * (p.meterMgDl - anchor.meterMgDl)
            den += weight * dx * dx
        }
        val fitted = if (den < 1e-9) DEFAULT_SLOPE else num / den
        val slope = min(max(fitted, MIN_SLOPE), MAX_SLOPE)
        return slope to (anchor.meterMgDl - slope * anchor.rawAdc)
    }

    companion object {
        /** xDrip-style cap on how many recent calibrations feed the fit. */
        const val MAX_PAIRS = 4

        /**
         * Recency decay for the fit (owner report 2026-11-30): a pair counts half as much
         * every [WEIGHT_HALF_LIFE_DAYS] days of sensor age before the anchor pair — a
         * Juggluco-style age weight (`calculate.cpp`), so stale early-wear pairs shape the
         * slope but never drag the line away from the newest calibration.
         */
        const val WEIGHT_HALF_LIFE_DAYS = 2.0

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
         * 0–16000 while mg/dL spans ~40–400, so real slopes are ≈0.01–0.12 (the owner's own
         * two same-day pairs: 0.109). The bounds are generous around that; the pre-2026-11-30
         * cap of 5.0 let a single degenerate pair turn every raw-unit difference into whole
         * mg/dL.
         */
        const val MIN_SLOPE = 0.005
        const val MAX_SLOPE = 0.35

        /**
         * Libre wear drift between calibrations (xDrip `Calibration.java`: `−0.048 × days`).
         * The sensor reads lower with age; the floor matches xDrip's Libre low-slope bound.
         */
        const val DRIFT_PER_DAY = 0.048
        const val MIN_DRIFT_FACTOR = 0.5

        /**
         * The interstitial fluid lags blood by roughly 5–8 minutes (Libre 2 literature).
         * The reading pipeline ADDS rate×lag to the displayed value — the "blood now"
         * prediction, the number LibreLink-style apps show — and
         * [Libre2BleDriver.addCalibrationPair] SUBTRACTS it from a fresh meter value,
         * pairing the raw against the blood the sensor is actually looking at.
         * Owner request 2026-12-08: «а мы не можем как либре предсказание, а не измерение?»
         */
        const val BLOOD_LAG_MINUTES = 7.0

        /**
         * The meter range: 1.1–33.3 mmol/L = 20–600 mg/dL (owner decision 2026-11-27).
         * The old 40 floor hid a real 30-minute hypo at 26–39 mg/dL (overnight log
         * 2026-11-26); 20 lets genuine severe hypos through, and 600 matches what
         * meters actually display at the top end.
         */
        const val MIN_PLAUSIBLE_MG_DL = 20.0
        const val MAX_PLAUSIBLE_MG_DL = 600.0
    }
}
