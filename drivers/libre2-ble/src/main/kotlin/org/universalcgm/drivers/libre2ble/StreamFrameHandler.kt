package org.universalcgm.drivers.libre2ble

import kotlinx.coroutines.flow.MutableStateFlow
import org.universalcgm.core.model.ConnectionState
import org.universalcgm.core.model.DriverError
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * Consumes ONE decrypted BLE frame: anchors the sensor-minute epoch, counts frames, refuses
 * values from an expired sensor and feeds the valid current record into
 * [SensorReadingPipeline]. Milestone logging (first frame after a reconnect, stats every
 * 30 frames) lives here too — the diagnostic report's frame counters come from these lines.
 */
internal class StreamFrameHandler(
    private val clock: Clock,
    private val status: MutableStateFlow<StreamStatus>,
    private val connectionState: MutableStateFlow<ConnectionState>,
    private val pipeline: SensorReadingPipeline,
    private val calibration: () -> RawCalibration,
    private val logger: DriverEventLogger,
    private val onSensorExpired: () -> Unit,
    /**
     * Fires when the frame's sensor minute goes BACKWARDS: the counter only grows on one
     * physical sensor, so a large drop means the stream now comes from a replaced sensor.
     * The driver drops the previous sensor's calibration pairs (owner rule 2026-11-30).
     */
    private val onSensorReplaced: () -> Unit,
    /**
     * The research flavor's packet estimator ([Libre2BleDriver.packetEstimator]):
     * (decrypted packet, sensor minute, receive time) → factory estimate, or null to keep
     * the finger-stick path. Consulted on the GATT thread — implementations must be fast
     * and never throw.
     */
    private val estimator: (ByteArray, Int, Instant) -> PacketEstimate?,
) {
    /** Sensor-age anchor: the arrival instant of a frame whose sensor minute is known. */
    private var epoch: Instant? = null

    /** Sensor minute of the last accepted frame; frames only, never NFC reads. */
    private var lastFrameMinute: Int? = null

    /** Drops the anchors on «Забыть датчик»: a new sensor re-anchors on its first frame. */
    fun resetEpoch() {
        epoch = null
        lastFrameMinute = null
    }

    fun accept(frame: BleFrame, packet: ByteArray) {
        val now = clock.instant()
        if (epoch == null) epoch = now.minus(Duration.ofMinutes(frame.sensorMinute.toLong()))
        val previousMinute = lastFrameMinute
        lastFrameMinute = frame.sensorMinute
        if (previousMinute != null && frame.sensorMinute < previousMinute - REGRESSION_TOLERANCE_MINUTES) {
            // Owner rule 2026-11-30 («если датчик менялся, то прошлые калибровки к нему не
            // относятся»): a new sensor restarts its minute counter near zero, while the
            // replaced one was deep into wear — the drop is unmistakable. Re-anchor the
            // timeline to the new sensor and drop the old sensor's calibration.
            logger.warning(
                "ble.sensor_minute_regressed",
                mapOf("from" to previousMinute.toString(), "to" to frame.sensorMinute.toString()),
            )
            onSensorReplaced()
            epoch = now.minus(Duration.ofMinutes(frame.sensorMinute.toLong()))
        }
        status.value = status.value.copy(
            lastFrameAt = now,
            sensorMinute = frame.sensorMinute,
            currentRawAdc = frame.current?.rawAdc,
            lastSourceNfc = false,
            framesReceived = status.value.framesReceived + 1,
        )
        if (isFirstDecodedFrame(frame)) {
            logger.info(
                "ble.first_frame",
                mapOf(
                    "sensor_minute" to frame.sensorMinute.toString(),
                    "raw" to (frame.current?.rawAdc ?: 0).toString(),
                ),
            )
        } else if (status.value.framesReceived % FRAME_STATS_EVERY == 0L) {
            logger.info(
                "ble.frame_stats",
                mapOf(
                    "received" to status.value.framesReceived.toString(),
                    "decoded" to status.value.framesDecoded.toString(),
                    "bad" to status.value.badFrames.toString(),
                ),
            )
        }
        val current = frame.current
            ?: return status.update { it.copy(badFrames = it.badFrames + 1) }
        if (!current.valid) return // warm-up or a dropped sample: no measurement
        if (frame.sensorMinute > Libre2BleDriver.WEAR_LIMIT_MINUTES) {
            connectionState.value = ConnectionState.Failed(DriverError.Unexpected("sensor_expired"))
            onSensorExpired()
            return
        }
        val measuredAt = epoch!!.plus(
            Duration.ofMinutes((frame.sensorMinute - (current.lagMinutes ?: 0)).toLong()),
        )
        status.update { it.copy(framesDecoded = it.framesDecoded + 1) }
        // The factory estimator sees every DECODED packet: it may return a value (which
        // replaces the finger-stick estimate for this reading) or null (bridge not
        // installed/failed → the documented fallback). Exceptions must not kill the
        // GATT callback thread: any throw means "no estimate".
        val override = try {
            estimator(packet, frame.sensorMinute, now)
        } catch (e: Exception) {
            logger.warning("ble.estimate_override_failed", mapOf("error" to (e.message ?: e.javaClass.simpleName)))
            null
        }
        when (pipeline.process(current.rawAdc, frame.sensorMinute, measuredAt, now, frameStatus, override)) {
            is SensorReadingPipeline.Outcome.Implausible ->
                status.update { it.copy(calibration = calibration(), currentEstimateMgDl = null) }
            is SensorReadingPipeline.Outcome.Accepted -> Unit
        }
    }

    private fun isFirstDecodedFrame(frame: BleFrame) =
        status.value.framesDecoded == 0L && frame.current?.valid == true

    private val frameStatus: (StreamStatus) -> StreamStatus = { it.copy(calibration = calibration()) }

    private companion object {
        const val FRAME_STATS_EVERY = 30L

        /**
         * Minutes the frame minute may "lose" without counting as a sensor replacement:
         * retransmitted or replayed frames repeat the same minute; a real replacement
         * (fresh sensor, minute ≤ warm-up) regresses by hundreds.
         */
        const val REGRESSION_TOLERANCE_MINUTES = 2
    }
}

private inline fun MutableStateFlow<StreamStatus>.update(mutate: (StreamStatus) -> StreamStatus) {
    value = mutate(value)
}
