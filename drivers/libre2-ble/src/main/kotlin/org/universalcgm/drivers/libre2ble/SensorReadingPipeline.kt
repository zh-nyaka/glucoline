package org.universalcgm.drivers.libre2ble

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.QualityStatus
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
     */
    fun process(
        rawAdc: Int,
        sensorMinute: Int,
        measuredAt: Instant,
        receivedAt: Instant,
        statusUpdate: (StreamStatus) -> StreamStatus = { it },
    ): Outcome {
        val estimate = calibration().estimate(rawAdc, sensorMinute)
        if (!estimate.plausible) {
            logger.warning(
                "ble.estimate_implausible",
                mapOf("raw" to rawAdc.toString(), "value_mgdl" to estimate.mgDl.toInt().toString()),
            )
            return Outcome.Implausible(estimate)
        }
        trend.record(estimate.mgDl, measuredAt)
        status.value = statusUpdate(
            status.value.copy(
                currentRawAdc = rawAdc,
                currentEstimateMgDl = estimate.mgDl,
                estimateProvisional = estimate.provisional,
                sensorMinute = sensorMinute,
                lastFrameAt = receivedAt,
                trend = trend.current(),
            ),
        )
        val measurement = buildMeasurement(estimate, measuredAt, receivedAt)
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
    ): Measurement = Measurement(
        id = UUID.randomUUID(),
        measuredAt = measuredAt,
        measuredAtOffset = null,
        receivedAt = receivedAt,
        valueMgDl = estimate.mgDl,
        sourceType = MeasurementSource.CGM,
        sourceDriverId = driverId,
        sessionRef = null,
        qualityStatus = if (estimate.provisional) QualityStatus.UNCALIBRATED else QualityStatus.UNVERIFIED,
        trend = null,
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
