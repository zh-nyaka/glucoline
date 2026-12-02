package org.universalcgm.drivers.libre2ble

import java.time.Instant

/**
 * Live stream status for the UI: the raw value, the current estimate, the calibration
 * state and the frame counters — everything «SensorLab», the dashboard scan card and the
 * foreground-service notification render from this one snapshot.
 */
data class StreamStatus(
    val phase: Libre2StreamEvent.Phase?,
    /** Failure detail for [phase] == FAILED (e.g. "bluetooth_permission"): readable diagnosis. */
    val phaseDetail: String? = null,
    val lastFrameAt: Instant?,
    val sensorMinute: Int?,
    val currentRawAdc: Int?,
    /** Current glucose estimate in mg/dL (placeholder scale while uncalibrated). */
    val currentEstimateMgDl: Double?,
    val estimateProvisional: Boolean,
    /** Who produced [currentEstimateMgDl]: null = the finger-stick fit, "abbott" = factory. */
    val estimateSource: String? = null,
    /** True when the latest estimate came from an NFC scan rather than the BLE stream. */
    val lastSourceNfc: Boolean = false,
    /** Libre-style trend arrow from the recent estimates (owner request 2026-11-25). */
    val trend: org.universalcgm.core.model.TrendDirection? = null,
    /** Consecutive failed connection cycles; ≥6 → the sensor likely stopped advertising. */
    val connectionFailures: Int = 0,
    val lastNfcAt: Instant? = null,
    val calibration: RawCalibration?,
    val framesReceived: Long,
    val framesDecoded: Long,
    val badFrames: Long,
) {
    companion object {
        val INITIAL = StreamStatus(
            phase = null, phaseDetail = null, lastFrameAt = null, sensorMinute = null,
            currentRawAdc = null, currentEstimateMgDl = null, estimateProvisional = false,
            lastSourceNfc = false, calibration = null,
            framesReceived = 0, framesDecoded = 0, badFrames = 0,
        )
    }
}
