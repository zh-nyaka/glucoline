package org.universalcgm.core.model

import java.time.Duration
import java.time.Instant
import kotlin.math.abs

/**
 * Does the sensor still agree with the meter? (owner's export 2026-12-01: the research CGM
 * read 11–36 % above the finger-stick for days.) A correction dose is counted FROM the
 * sensor value, so a sensor reading high means too much insulin.
 *
 * The newest meter value of the last [WINDOW_H] h is compared with the CGM [AFTER_MIN]
 * minutes AFTER it, not before: the Libre research driver's anchored calibration makes the
 * next readings match the meter, so a meter value that was used to calibrate reads as
 * agreement, and one that wasn't still shows the gap.
 */
object SensorAgreement {
    const val WINDOW_H = 6L
    const val AFTER_MIN = 5L
    /** Disagreement when BOTH are exceeded: 20 % and 1 mmol/L. */
    const val MAX_RELATIVE = 0.20
    const val MAX_ABSOLUTE_MG_DL = 18.0

    data class Check(
        val meterAt: Instant,
        val meterMgDl: Double,
        val cgmMgDl: Double,
    ) {
        /** (CGM − meter) / meter; positive = the sensor reads high. */
        val relative: Double get() = (cgmMgDl - meterMgDl) / meterMgDl

        val disagrees: Boolean
            get() = abs(relative) > MAX_RELATIVE && abs(cgmMgDl - meterMgDl) > MAX_ABSOLUTE_MG_DL

        /** The dangerous direction for a correction: the sensor reads high. */
        val sensorReadsHigh: Boolean get() = disagrees && relative > 0
    }

    /** The newest usable meter-vs-sensor comparison, or null without a recent meter value. */
    fun latest(measurements: List<Measurement>, now: Instant): Check? {
        val meter = measurements
            .filter {
                it.sourceType == MeasurementSource.MANUAL_METER && it.usableForAnalysis &&
                    it.measuredAt <= now && it.measuredAt >= now.minus(Duration.ofHours(WINDOW_H))
            }
            .maxByOrNull { it.measuredAt } ?: return null
        val cgm = measurements.filter { it.sourceType == MeasurementSource.CGM && it.usableForAnalysis }.sortedBy { it.measuredAt }
        val after = CgmSampling.valueAt(cgm, meter.measuredAt.plus(Duration.ofMinutes(AFTER_MIN)), toleranceMinutes = 10, maxGapMinutes = 20)
            ?: return null
        return Check(meter.measuredAt, meter.valueMgDl, after)
    }
}
