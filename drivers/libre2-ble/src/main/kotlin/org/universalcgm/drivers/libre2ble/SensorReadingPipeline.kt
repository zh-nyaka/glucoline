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

    /**
     * Recent RAW samples (time → rawAdc): the rate source for the blood-lag prediction.
     * Deliberately the RAW signal, NOT the displayed values (2026-12-08): computing the
     * rate from the compensated history fed the prediction back into itself — a falling
     * display made the rate negative, which dragged the display further down (−0.7
     * mmol/min "drops" that physiology cannot do). The raw slope × the calibration slope
     * is feedback-free.
     */
    private val rawHistory = ArrayDeque<Pair<Instant, Int>>()

    /** The last raw-based rate in mg/dL/min; also the pairing-adjustment source. */
    @Volatile
    var lastRateMgDlPerMin: Double = 0.0
        private set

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
        var estimate = if (override != null) {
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
        // Owner request 2026-12-08 («как либре — предсказание, а не измерение»): the raw
        // sensor value is the INTERSTITIAL glucose, which lags blood by ~7 minutes. The
        // finger-stick value therefore gets rate×lag added — the "blood now" prediction
        // LibreLink displays. The factory override is left alone: Abbott's algorithm
        // applies its own trend compensation inside.
        if (override == null) {
            recordRaw(measuredAt, rawAdc)
            val rate = rawRateMgDlPerMin(measuredAt, estimate.slope ?: RawCalibration.DEFAULT_SLOPE)
            lastRateMgDlPerMin = rate
            if (rate != 0.0) {
                val predicted = estimate.mgDl + rate * RawCalibration.BLOOD_LAG_MINUTES
                estimate = estimate.copy(
                    mgDl = predicted,
                    plausible = predicted in RawCalibration.MIN_PLAUSIBLE_MG_DL..RawCalibration.MAX_PLAUSIBLE_MG_DL,
                )
            }
        }
        // Owner report 2026-12-13 («при старте нового датчика показывает странные значения»):
        // a YOUNG sensor's raw scale is not settled — garbage as low as 20 mg/dL reached
        // the screen («1.2» while the real glucose was ~3) because the standard floor
        // trusts severe hypos. LibreLink refuses values during warm-up and settles after
        // it; we mirror that: the first 60 minutes produce NOTHING, the first 24 hours
        // use the stricter 40 mg/dL floor (below 2.2 mmol/L on day 1 is the sensor, not
        // the body).
        val minPlausibleMgDl = when {
            sensorMinute < Libre2BleDriver.WARMUP_MINUTES -> Double.MAX_VALUE // warm-up: no value at all
            sensorMinute < YOUNG_SENSOR_MINUTES -> YOUNG_MIN_PLAUSIBLE_MG_DL
            else -> RawCalibration.MIN_PLAUSIBLE_MG_DL
        }
        if (!estimate.plausible || estimate.mgDl < minPlausibleMgDl) {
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

    /** The recent measurements for rate estimation (thread-safe copy). */
    private fun historySnapshot(): List<Measurement> = synchronized(history) { history.toList() }

    /** The calibration provider for the NFC backfill (owner 2026-12-13). */
    internal fun calibrationProvider(): () -> RawCalibration = calibration

    private companion object {
        /** The first 24 h of a sensor: the raw scale is still settling (owner 2026-12-13). */
        const val YOUNG_SENSOR_MINUTES = 24 * 60

        /** Day-1 floor: below 2.2 mmol/L is the sensor talking, not the body. */
        const val YOUNG_MIN_PLAUSIBLE_MG_DL = 40.0
    }

    /** Records one raw sample for the raw-slope rate (15-minute window, like the gate). */
    private fun recordRaw(at: Instant, rawAdc: Int) {
        synchronized(rawHistory) {
            rawHistory.addLast(at to rawAdc)
            while (rawHistory.isNotEmpty() && Duration.between(rawHistory.first().first, at) > CalibrationGate.RATE_WINDOW) {
                rawHistory.removeFirst()
            }
        }
    }

    /**
     * The blood-lag prediction rate: a least-squares slope over the RAW samples (per
     * minute) times the calibration line's slope (mg/dL per raw unit). Feedback-free —
     * see [rawHistory]. Null conditions mirror the gate: fewer than
     * [CalibrationGate.MIN_POINTS] or less than [CalibrationGate.MIN_SPAN] of coverage.
     */
    private fun rawRateMgDlPerMin(now: Instant, mgDlPerRaw: Double): Double {
        val points = synchronized(rawHistory) { rawHistory.toList() }
            .filter { !it.first.isAfter(now) }
            .sortedBy { it.first }
        if (points.size < CalibrationGate.MIN_POINTS) return 0.0
        if (Duration.between(points.first().first, points.last().first) < CalibrationGate.MIN_SPAN) return 0.0
        val t0 = points.first().first
        val xs = points.map { Duration.between(t0, it.first).toMillis() / 60_000.0 }
        val ys = points.map { it.second.toDouble() }
        val mx = xs.average()
        val my = ys.average()
        var num = 0.0
        var den = 0.0
        for (i in xs.indices) {
            num += (xs[i] - mx) * (ys[i] - my)
            den += (xs[i] - mx) * (xs[i] - mx)
        }
        if (den < 1e-9) return 0.0
        return (num / den) * mgDlPerRaw
    }
}
