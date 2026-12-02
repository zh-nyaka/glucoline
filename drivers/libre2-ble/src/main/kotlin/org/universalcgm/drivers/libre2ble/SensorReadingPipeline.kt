package org.universalcgm.drivers.libre2ble

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.QualityStatus
import org.universalcgm.core.model.TrendDirection
import java.time.Duration
import java.time.Instant
import java.util.ArrayDeque
import java.util.UUID

/**
 * Turns ONE decoded sensor sample (raw ADC at a sensor minute) into everything the app
 * consumes: the status update, a persisted [Measurement], the alarm evaluation and the
 * in-memory history entry. Both producers — the BLE stream ([Libre2BleDriver.onFrame]) and
 * the NFC scan ([Libre2BleDriver.readNfcNow]) — feed this single pipeline, so the estimate
 * → plausibility → trend → emit → alarm → history rules exist exactly once ([DRY]).
 *
 * Values are always produced (owner decision 2026-11-25: calibration optional): the
 * estimate itself decides whether it is provisional; implausible values (outside the meter
 * range, owner 2026-11-27) never reach the emitters.
 */
internal class SensorReadingPipeline(
    private val driverId: String,
    private val calibration: () -> RawCalibration,
    private val status: MutableStateFlow<StreamStatus>,
    private val measurements: MutableSharedFlow<Measurement>,
    private val measurementSink: ((Measurement) -> Unit)?,
    private val alarmEngine: AlarmEngine,
    private val alarmEvents: MutableSharedFlow<AlarmEngine.AlarmEvent>,
    private val history: ArrayDeque<Measurement>,
    private val historyWindow: Duration,
    private val logger: DriverEventLogger,
) {
    private val trend = TrendEstimator()

    /** What a processed sample produced — the caller decides how to surface it. */
    sealed interface Outcome {
        /** The estimate was plausible: emitted, stored, alarmed on. */
        data class Accepted(val estimate: RawCalibration.Estimate) : Outcome

        /**
         * Physically impossible (owner report 2026-11-26: −0.5 mmol/L on a scan): logged,
         * never emitted; the caller updates its status/returns its own failure.
         */
        data class Implausible(val estimate: RawCalibration.Estimate) : Outcome
    }

    /**
     * Processes one sample. [statusUpdate] layers the caller's own fields (NFC marks the
     * source, frames add counters) onto the shared estimate fields.
     *
     * [override] — a factory-calibration estimate for this same reading (research:
     * `drivers/libre2-abbott`). When set it REPLACES the finger-stick estimate; the
     * measurement is then [QualityStatus.FACTORY] and the trend arrow comes from the
     * algorithm's own rate. The finger-stick estimator still records the value so it
     * stays warm for the moment the bridge stops answering.
     */
    fun process(
        rawAdc: Int,
        sensorMinute: Int,
        measuredAt: Instant,
        receivedAt: Instant,
        statusUpdate: (StreamStatus) -> StreamStatus = { it },
        override: PacketEstimate? = null,
    ): Outcome {
        val estimate = if (override != null) {
            RawCalibration.Estimate(
                mgDl = override.mgDl,
                provisional = false,
                calibrationCount = 0,
                maxResidualMgDl = null,
                slope = null,
                intercept = null,
                plausible = override.mgDl in RawCalibration.MIN_PLAUSIBLE_MG_DL..RawCalibration.MAX_PLAUSIBLE_MG_DL,
            )
        } else {
            calibration().estimate(rawAdc, sensorMinute)
        }
        if (!estimate.plausible) {
            logger.warning(
                "ble.estimate_implausible",
                mapOf("raw" to rawAdc.toString(), "value_mgdl" to estimate.mgDl.toInt().toString()),
            )
            return Outcome.Implausible(estimate)
        }
        trend.record(estimate.mgDl, measuredAt)
        val arrow = override?.rateMgDlPerMin?.let(TrendDirection::fromRateMgDlPerMin)
        status.value = statusUpdate(
            status.value.copy(
                currentRawAdc = rawAdc,
                currentEstimateMgDl = estimate.mgDl,
                estimateProvisional = estimate.provisional,
                estimateSource = override?.source,
                sensorMinute = sensorMinute,
                lastFrameAt = receivedAt,
                trend = arrow ?: trend.current(),
            ),
        )
        val measurement = buildMeasurement(estimate, measuredAt, receivedAt, override, arrow)
        measurements.tryEmit(measurement)
        measurementSink?.invoke(measurement)
        appendToHistory(measurement, receivedAt)
        // Owner decision 2026-11-25: alarms fire on every value, calibrated or not
        // (provisional values are approximate — the notification says so).
        alarmEngine.evaluate(estimate.mgDl, receivedAt)?.let { alarmEvents.tryEmit(it) }
        return Outcome.Accepted(estimate)
    }

    private fun buildMeasurement(
        estimate: RawCalibration.Estimate,
        measuredAt: Instant,
        receivedAt: Instant,
        override: PacketEstimate?,
        arrow: TrendDirection?,
    ): Measurement = Measurement(
        id = UUID.randomUUID(),
        measuredAt = measuredAt,
        measuredAtOffset = null,
        receivedAt = receivedAt,
        valueMgDl = estimate.mgDl,
        sourceType = MeasurementSource.CGM,
        sourceDriverId = driverId,
        sessionRef = null,
        qualityStatus = if (override != null) {
            QualityStatus.FACTORY
        } else if (estimate.provisional) {
            QualityStatus.UNCALIBRATED
        } else {
            QualityStatus.UNVERIFIED
        },
        trend = arrow,
        note = null,
    )

    private fun appendToHistory(measurement: Measurement, now: Instant) {
        synchronized(history) {
            history.addLast(measurement)
            while (history.isNotEmpty() && Duration.between(history.first().measuredAt, now) > historyWindow) {
                history.removeFirst()
            }
        }
    }
}
