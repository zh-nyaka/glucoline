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
) {
    /** Sensor-age anchor: the arrival instant of a frame whose sensor minute is known. */
    private var epoch: Instant? = null

    /** Drops the anchor on «Забыть датчик»: a new sensor re-anchors on its first frame. */
    fun resetEpoch() {
        epoch = null
    }

    fun accept(frame: BleFrame) {
        val now = clock.instant()
        if (epoch == null) epoch = now.minus(Duration.ofMinutes(frame.sensorMinute.toLong()))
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
        when (pipeline.process(current.rawAdc, frame.sensorMinute, measuredAt, now, frameStatus)) {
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
    }
}

private inline fun MutableStateFlow<StreamStatus>.update(mutate: (StreamStatus) -> StreamStatus) {
    value = mutate(value)
}
