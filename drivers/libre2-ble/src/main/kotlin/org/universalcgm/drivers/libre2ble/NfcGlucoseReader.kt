package org.universalcgm.drivers.libre2ble

import kotlinx.coroutines.flow.MutableStateFlow
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant

/**
 * The instant NFC glucose scan — the Juggluco-style "поднёс телефон — увидел значение"
 * path. Runs the authenticated FRAM read, validates the newest record and feeds it through
 * [SensorReadingPipeline] exactly like a BLE frame (history, status, alarms), then reports
 * the outcome.
 */
internal class NfcGlucoseReader(
    private val random: SecureRandom,
    private val clock: Clock,
    private val pipeline: SensorReadingPipeline,
    private val status: MutableStateFlow<StreamStatus>,
    private val logger: DriverEventLogger,
    /** The research flavor's scan estimator: (uid, decrypted FRAM, sensor minute) → estimate. */
    private val scanEstimator: (ByteArray, ByteArray, Int) -> PacketEstimate?,
) {
    /** Reads the sensor right now; [transceive] must be policy-guarded by the caller. */
    fun read(uid: ByteArray, transceive: (ByteArray) -> ByteArray?): NfcScanOutcome {
        val result = Gen2NfcSession(transceive, random).readFram(uid)
        val fram = when (result) {
            is Gen2NfcSession.FramResult.Success -> result.fram
            is Gen2NfcSession.FramResult.Failed -> {
                logger.warning("ble.nfc_read_failed", mapOf("stage" to result.stage))
                return NfcScanOutcome.Failed(result.stage)
            }
        }
        val parsed = NfcFram.parse(fram)
        if (parsed == null || !parsed.checksumsValid) {
            logger.warning("ble.nfc_read_failed", mapOf("stage" to "fram_checksum"))
            return NfcScanOutcome.Failed("fram_checksum")
        }
        if (!parsed.readable) {
            return NfcScanOutcome.Failed("not_readable_phase_${parsed.phase}")
        }
        val raw = parsed.rawAdc ?: return NfcScanOutcome.Failed("no_valid_record")
        val now = clock.instant()
        val measuredAt = now.minusSeconds(60L * (parsed.sensorMinute - parsed.readingAgeMinutes).coerceAtLeast(0))
        val override = try {
            scanEstimator(uid, fram, parsed.sensorMinute)
        } catch (e: Exception) {
            logger.warning(
                "ble.estimate_override_failed",
                mapOf("error" to (e.message ?: e.javaClass.simpleName), "path" to "nfc"),
            )
            null
        }
        when (val outcome = pipeline.process(raw, parsed.sensorMinute, measuredAt, now, nfcStatus(now), override)) {
            is SensorReadingPipeline.Outcome.Implausible -> {
                // Never show an impossible number as a scan result (owner report 2026-11-26:
                // −0.5 mmol/L after a single-pair calibration). The read itself worked, the
                // glucose interpretation did not — reported as a failed scan, raw kept.
                status.value = status.value.copy(
                    currentRawAdc = raw,
                    currentEstimateMgDl = null,
                    sensorMinute = parsed.sensorMinute,
                    lastNfcAt = now,
                    lastSourceNfc = true,
                )
                return NfcScanOutcome.Failed("estimate_implausible")
            }
            is SensorReadingPipeline.Outcome.Accepted -> {
                logger.info(
                    "ble.nfc_read",
                    mapOf(
                        "raw" to raw.toString(),
                        "sensor_minute" to parsed.sensorMinute.toString(),
                        // The computed value: without it a "no digits by the clock" report cannot
                        // say whether the read produced a number at all (owner report 2026-11-26).
                        "value_mgdl" to outcome.estimate.mgDl.toInt().toString(),
                        "provisional" to outcome.estimate.provisional.toString(),
                        "pairs" to outcome.estimate.calibrationCount.toString(),
                    ),
                )
                return NfcScanOutcome.Success(
                    outcome.estimate.mgDl,
                    outcome.estimate.provisional,
                    parsed.sensorMinute,
                )
            }
        }
    }

    private fun nfcStatus(now: Instant): (StreamStatus) -> StreamStatus = {
        it.copy(lastSourceNfc = true, lastNfcAt = now)
    }
}
