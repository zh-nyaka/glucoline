package org.universalcgm.drivers.libre2ble

import kotlinx.coroutines.flow.MutableStateFlow
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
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
    /** Emits backfilled measurements (owner 2026-12-13: «достраивает данные как в либре»). */
    private val measurementSink: ((Measurement) -> Unit)? = null,
    /** The driver's ID for deterministic backfill UUIDs (dedup on re-scan). */
    private val driverId: String = "",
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
                backfillFromHistory(parsed)
                return NfcScanOutcome.Success(
                    outcome.estimate.mgDl,
                    outcome.estimate.provisional,
                    parsed.sensorMinute,
                )
            }
        }
    }

    /**
     * Backfills the 15-minute history ring as measurements (owner request 2026-12-13:
     * «при сканировании пусть достраивает данные на отсутствующий период как в либре»).
     * Each history record is 15 minutes older than the previous; the record's raw ADC
     * goes through the same calibration line; the measurement UUID is deterministic
     * (driver + sensor minute), so a re-scan replaces instead of duplicating — Room's
     * upsert on the primary key makes it idempotent.
     */
    private fun backfillFromHistory(parsed: NfcFram.Parsed) {
        val sink = measurementSink ?: return
        val calibration = pipeline.calibrationProvider()
        var backfilled = 0
        // The history records: index 0 = newest (the last completed 15-min block),
        // index k = k × 15 minutes older. Skip the first (too close to the current
        // reading — it would duplicate the live stream's data).
        for (k in 1 until parsed.historyRaw.size) {
            val raw = parsed.historyRaw[k] ?: continue
            val minute = parsed.sensorMinute - k * 15
            if (minute < 0) break
            val estimate = calibration().estimate(raw, minute)
            if (!estimate.plausible) continue
            val measuredAt = clock.instant().minusSeconds(60L * (parsed.sensorMinute - minute))
            val id = java.util.UUID.nameUUIDFromBytes("$driverId-h$minute".toByteArray())
            sink(
                Measurement(
                    id = id,
                    measuredAt = measuredAt,
                    measuredAtOffset = null,
                    receivedAt = clock.instant(),
                    valueMgDl = estimate.mgDl,
                    sourceType = MeasurementSource.CGM,
                    sourceDriverId = driverId,
                    sessionRef = null,
                    qualityStatus = if (estimate.provisional) {
                        org.universalcgm.core.model.QualityStatus.UNCALIBRATED
                    } else {
                        org.universalcgm.core.model.QualityStatus.UNVERIFIED
                    },
                    trend = null,
                    note = null,
                ),
            )
            backfilled++
        }
        if (backfilled > 0) {
            logger.info("ble.nfc_backfill", mapOf("records" to backfilled.toString()))
        }
    }

    private fun nfcStatus(now: Instant): (StreamStatus) -> StreamStatus = {
        it.copy(lastSourceNfc = true, lastNfcAt = now)
    }
}
