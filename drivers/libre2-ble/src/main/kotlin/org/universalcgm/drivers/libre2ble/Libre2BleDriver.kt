package org.universalcgm.drivers.libre2ble

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.universalcgm.core.model.Capability
import org.universalcgm.core.model.ConnectionState
import org.universalcgm.core.model.DeviceVariant
import org.universalcgm.core.model.DiagnosticCategory
import org.universalcgm.core.model.DiagnosticEvent
import org.universalcgm.core.model.DiagnosticSeverity
import org.universalcgm.core.model.DriverError
import org.universalcgm.core.model.DriverMaturity
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.QualityStatus
import org.universalcgm.core.model.SensorDescriptor
import org.universalcgm.core.model.VerificationStatus
import org.universalcgm.drivers.api.BaseSensorDriver
import org.universalcgm.drivers.api.CheckStatus
import org.universalcgm.drivers.api.DiagnosticCheck
import org.universalcgm.drivers.api.DiagnosticReport
import org.universalcgm.drivers.api.DriverResult
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * FreeStyle Libre 2 "security generation 2" BLE streaming driver — the Juggluco-style direct
 * reading path, research builds only.
 *
 * Pipeline: NFC enable-streaming (done before [start], result kept in [store]) → GATT connect
 * to the address the sensor reported → Gen2 login handshake → per-minute frames → decrypt →
 * raw ADC values → glucose **only** through the user's own finger-stick calibration
 * ([RawCalibration]); no Abbott-derived conversion algorithm is used.
 *
 * Safety boundaries (docs/PROTOCOL_RESEARCH.md, Stage B):
 * - Enabling streaming on a sensor breaks LibreLink alarms for that sensor. The NFC command
 *   only leaves this app through the [org.universalcgm.drivers.libre2.NfcCommandPolicy]
 *   allowlist, in the research flavor, after an explicit user action.
 * - Values are produced with [QualityStatus.UNVERIFIED] (calibrated) or
 *   [QualityStatus.UNCALIBRATED] (placeholder scale, owner decision 2026-11-25: calibration
 *   is optional and values always flow); no trend arrows, no alarms.
 * - Provisional (uncalibrated) values are never fed to the alarm engine.
 */
class Libre2BleDriver(
    private val streamSource: Libre2StreamSource,
    private val store: SensorProvisioningStore,
    private val scope: CoroutineScope,
    private val clock: Clock,
    private val random: SecureRandom = SecureRandom(),
    private val historyWindow: Duration = Duration.ofHours(24),
    /** Called with the current pairs whenever a calibration pair is added; persist them. */
    private val calibrationSink: ((List<RawCalibration.CalibrationPair>) -> Unit)? = null,
    private val alarmEngine: AlarmEngine = AlarmEngine(),
    /** Research builds pass the diagnostic log so stream state lands in the exportable report. */
    private val logSink: org.universalcgm.core.model.DiagnosticSink? = null,
    /**
     * Called synchronously with EVERY measurement (NFC scans included). The readings() flow
     * alone cannot guarantee delivery: a SharedFlow without replay drops values emitted
     * before a subscriber attaches — and an NFC read can complete on the NFC thread before
     * any Main-thread collector starts. The sink removes that race (owner report 2026-11-25:
     * "ни одного значения не записалось").
     */
    private val measurementSink: ((Measurement) -> Unit)? = null,
) : BaseSensorDriver() {

    override val descriptor = SensorDescriptor(
        driverId = DRIVER_ID,
        family = "FreeStyle Libre 2",
        vendor = "Abbott",
        maturity = DriverMaturity.EXPERIMENTAL,
        capabilities = setOf(Capability.BLE_STREAM, Capability.HISTORY, Capability.ALERTS),
        variants = listOf(
            DeviceVariant(region = "RU", firmware = "gen2", verification = VerificationStatus.UNTESTED),
            DeviceVariant(region = "*", firmware = "gen2", verification = VerificationStatus.UNTESTED),
        ),
        producesSource = MeasurementSource.CGM,
    )

    /** Live stream status for the UI (raw value, estimate, calibration state, frame counters). */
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

    private val state = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    override fun observeState(): Flow<ConnectionState> = state.asStateFlow()

    private val status = MutableStateFlow(StreamStatus.INITIAL)
    val streamStatus: StateFlow<StreamStatus> = status.asStateFlow()

    private val measurements = MutableSharedFlow<Measurement>(extraBufferCapacity = 64)
    override fun readings(): SharedFlow<Measurement> = measurements.asSharedFlow()

    /** Threshold alarms (best effort, research only; see [AlarmEngine]). */
    private val alarmEvents = MutableSharedFlow<AlarmEngine.AlarmEvent>(extraBufferCapacity = 8)
    val alarms: SharedFlow<AlarmEngine.AlarmEvent> = alarmEvents.asSharedFlow()

    /**
     * Battery-saving poll mode (owner request 2026-11-25): connect, receive ONE frame,
     * disconnect, sleep [minutes]. 0 = continuous (the sensor's native every-minute stream,
     * the Juggluco default). Alarms and the chart update only while connected — with the
     * tradeoff spelled out in the user guide.
     */
    @Volatile
    var pollIntervalMinutes: Int = 0
        private set

    fun setPollIntervalMinutes(minutes: Int) {
        pollIntervalMinutes = minutes.coerceIn(0, 60)
    }

    /** Enables/updates thresholds; null disables that side. Uncalibrated values are never alarmed. */
    fun setAlarmThresholds(lowMgDl: Double?, highMgDl: Double?) {
        alarmEngine.lowThresholdMgDl = lowMgDl
        alarmEngine.highThresholdMgDl = highMgDl
    }

    /** Current alarm thresholds (mg/dL), for UI display. */
    fun alarmThresholds(): Pair<Double?, Double?> = alarmEngine.lowThresholdMgDl to alarmEngine.highThresholdMgDl

    private val history = ArrayDeque<Measurement>()
    private var streamJob: Job? = null
    private var calibration = RawCalibration()

    /** Last estimates with timestamps, for the trend arrow. */
    private val recentEstimates = ArrayDeque<Pair<Instant, Double>>()

    /**
     * Libre-style arrow: rate of change in mg/dL/min over the last minutes.
     * Thresholds follow the Libre convention: ≥ +2 fast rising, ≥ +0.5 rising,
     * ±0.5 stable, mirrored for falling.
     */
    private fun recordEstimate(valueMgDl: Double, at: Instant) {
        synchronized(recentEstimates) {
            recentEstimates.addLast(at to valueMgDl)
            while (recentEstimates.size > 6) recentEstimates.removeFirst()
        }
    }

    private fun computeTrend(): org.universalcgm.core.model.TrendDirection? {
        val points = synchronized(recentEstimates) { recentEstimates.toList() }
        if (points.size < 2) return null
        val newest = points.last()
        // Compare against the oldest point within the last 15 minutes, at least 3 min back,
        // so a single noisy pair does not flip the arrow.
        val baseline = points.dropLast(1).lastOrNull { p ->
            val minutes = java.time.Duration.between(p.first, newest.first).toMillis() / 60_000.0
            minutes in 3.0..15.0
        } ?: points.first()
        val minutes = java.time.Duration.between(baseline.first, newest.first).toMillis() / 60_000.0
        if (minutes < 3.0) return null
        val ratePerMinute = (newest.second - baseline.second) / minutes
        return org.universalcgm.core.model.TrendDirection.fromRateMgDlPerMin(ratePerMinute)
    }

    /** Sensor-age anchor: the arrival instant of a frame whose sensor minute is known. */
    private var epoch: Instant? = null

    // ---------------------------------------------------------------- NFC enable (Stage B, step 1)

    /**
     * Runs the NFC enable-streaming exchange over [transceive] (which must be policy-guarded)
     * and keeps the provisioning record. After this the sensor's BLE link belongs to this
     * phone: LibreLink alarms stop working for it.
     */
    fun enableStreamingOverNfc(
        uid: ByteArray,
        transceive: (ByteArray) -> ByteArray?,
    ): Gen2NfcSession.EnableResult {
        val session = Gen2NfcSession(transceive, random)
        val result = session.enableStreaming(uid)
        if (result is Gen2NfcSession.EnableResult.Success) {
            store.save(
                SensorProvisioning(
                    uid = uid.copyOf(),
                    provisioning = result.provisioning,
                    bleAddress = result.bleAddress,
                    enabledAt = clock.instant(),
                ),
            )
        }
        return result
    }

    /** True when [start] can connect without a new NFC tap. */
    val provisioned: Boolean get() = store.load() != null

    /** Result of an on-demand NFC glucose scan (the Juggluco-style instant reading). */
    sealed interface NfcOutcome {
        data class Success(val valueMgDl: Double, val provisional: Boolean, val sensorMinute: Int) : NfcOutcome
        data class Failed(val stage: String) : NfcOutcome
    }

    /**
     * Reads the sensor's FRAM over NFC right now and turns the newest record into a value:
     * the instant "поднёс телефон — увидел значение" path. Also feeds the reading into the
     * history, the status (so the UI and the notification update) and the alarm engine —
     * exactly like a BLE frame would.
     */
    fun readNfcNow(uid: ByteArray, transceive: (ByteArray) -> ByteArray?): NfcOutcome {
        val session = Gen2NfcSession(transceive, random)
        val result = session.readFram(uid)
        val fram = when (result) {
            is Gen2NfcSession.FramResult.Success -> result.fram
            is Gen2NfcSession.FramResult.Failed -> {
                logEvent(DiagnosticSeverity.WARNING, "ble.nfc_read_failed", mapOf("stage" to result.stage))
                return NfcOutcome.Failed(result.stage)
            }
        }
        val parsed = NfcFram.parse(fram)
        if (parsed == null || !parsed.checksumsValid) {
            logEvent(DiagnosticSeverity.WARNING, "ble.nfc_read_failed", mapOf("stage" to "fram_checksum"))
            return NfcOutcome.Failed("fram_checksum")
        }
        if (!parsed.readable) {
            return NfcOutcome.Failed("not_readable_phase_${parsed.phase}")
        }
        val raw = parsed.rawAdc ?: return NfcOutcome.Failed("no_valid_record")
        val now = clock.instant()
        val estimate = calibration.estimate(raw, parsed.sensorMinute)
        if (!estimate.plausible) {
            // Never show an impossible number as a scan result (owner report 2026-11-26:
            // −0.5 mmol/L after a single-pair calibration). The read itself worked, the
            // glucose interpretation did not — reported as a failed scan with the raw kept.
            logEvent(
                DiagnosticSeverity.WARNING, "ble.estimate_implausible",
                mapOf("raw" to raw.toString(), "value_mgdl" to estimate.mgDl.toInt().toString()),
            )
            updateStatus {
                it.copy(
                    currentRawAdc = raw,
                    currentEstimateMgDl = null,
                    sensorMinute = parsed.sensorMinute,
                    lastNfcAt = now,
                    lastSourceNfc = true,
                )
            }
            return NfcOutcome.Failed("estimate_implausible")
        }
        val measuredAt = now.minusSeconds(60L * (parsed.sensorMinute - parsed.readingAgeMinutes).coerceAtLeast(0))
        recordEstimate(estimate.mgDl, measuredAt)
        updateStatus {
            it.copy(
                currentRawAdc = raw,
                currentEstimateMgDl = estimate.mgDl,
                estimateProvisional = estimate.provisional,
                sensorMinute = parsed.sensorMinute,
                lastFrameAt = now,
                lastSourceNfc = true,
                lastNfcAt = now,
                trend = computeTrend(),
            )
        }
        val measurement = Measurement(
            id = UUID.randomUUID(),
            measuredAt = measuredAt,
            measuredAtOffset = null,
            receivedAt = now,
            valueMgDl = estimate.mgDl,
            sourceType = MeasurementSource.CGM,
            sourceDriverId = DRIVER_ID,
            sessionRef = null,
            qualityStatus = if (estimate.provisional) QualityStatus.UNCALIBRATED else QualityStatus.UNVERIFIED,
            trend = null,
            note = null,
        )
        measurements.tryEmit(measurement)
        measurementSink?.invoke(measurement)
        synchronized(history) {
            history.addLast(measurement)
        }
        alarmEngine.evaluate(estimate.mgDl, now)?.let { alarmEvents.tryEmit(it) }
        logEvent(
            DiagnosticSeverity.INFO, "ble.nfc_read",
            mapOf(
                "raw" to raw.toString(),
                "sensor_minute" to parsed.sensorMinute.toString(),
                // The computed value: without it a "no digits by the clock" report cannot
                // say whether the read produced a number at all (owner report 2026-11-26).
                "value_mgdl" to estimate.mgDl.toInt().toString(),
                "provisional" to estimate.provisional.toString(),
                "pairs" to estimate.calibrationCount.toString(),
            ),
        )
        return NfcOutcome.Success(estimate.mgDl, estimate.provisional, parsed.sensorMinute)
    }

    /** The stored provisioning record, if any (for UI display of the enable time). */
    fun provisioningSnapshot(): SensorProvisioning? = store.load()

    /** Drops the stored provisioning: the next stream needs a new NFC enable tap. */
    fun forget() {
        streamJob?.cancel()
        streamJob = null
        state.value = ConnectionState.Idle
        epoch = null
        store.clear()
    }

    // ---------------------------------------------------------------- driver lifecycle

    override suspend fun start(): DriverResult<Unit> = guarded(Capability.BLE_STREAM) {
        if (streamJob?.isActive == true) return@guarded DriverResult.Success(Unit)
        val provisioning = store.load()
            ?: return@guarded DriverResult.Failure(DriverError.Unexpected("not_provisioned"))
        val sensorKey = Gen2Crypto.deriveSensorKey(provisioning.rootSlot, provisioning.uid)
            ?: return@guarded DriverResult.Failure(DriverError.Unexpected("key_derivation_failed"))
        state.value = ConnectionState.Streaming()
        streamJob = scope.launch {
            runStream(provisioning, sensorKey)
        }
        DriverResult.Success(Unit)
    }

    override suspend fun stop(): DriverResult<Unit> = guarded(Capability.BLE_STREAM) {
        streamJob?.cancel()
        streamJob = null
        state.value = ConnectionState.Idle
        DriverResult.Success(Unit)
    }

    private suspend fun runStream(provisioning: SensorProvisioning, sensorKey: ByteArray) {
        var attempt = 0
        var lastLoggedPhase: Libre2StreamEvent.Phase? = null
        var lastLoggedDetail: String? = null
        logEvent(DiagnosticSeverity.INFO, "ble.stream_started", mapOf("root_slot" to provisioning.rootSlot.toString()))
        while (true) {
            var failure: Libre2StreamEvent.State? = null
            var pollFrameReceived = false
            try {
                streamSource.openStream(provisioning, sensorKey).collect { event ->
                when (event) {
                    is Libre2StreamEvent.Frame -> {
                        onFrame(event.frame)
                        if (pollIntervalMinutes > 0) pollFrameReceived = true
                    }
                    is Libre2StreamEvent.State -> {
                        when (event.phase) {
                            Libre2StreamEvent.Phase.STREAMING -> attempt = 0
                            Libre2StreamEvent.Phase.FAILED -> failure = event
                            else -> Unit
                        }
                        if (event.phase == Libre2StreamEvent.Phase.STREAMING && event.detail == "bad_frame") {
                            updateStatus { it.copy(badFrames = it.badFrames + 1) }
                            logEvent(DiagnosticSeverity.WARNING, "ble.bad_frame", emptyMap())
                        }
                        // Track persistent connection failures: the sensor may have stopped
                        // advertising (hours without a receiver) — the UI then offers an NFC
                        // re-enable, the documented remedy (Juggluco does the same).
                        val connectionFailed = (event.phase == Libre2StreamEvent.Phase.CLOSED &&
                            event.detail?.startsWith("status_") == true) ||
                            (event.phase == Libre2StreamEvent.Phase.CONNECTING && event.detail == "scan_no_device")
                        val reset = event.phase == Libre2StreamEvent.Phase.STREAMING ||
                            event.phase == Libre2StreamEvent.Phase.CONNECTED
                        if (connectionFailed || reset) {
                            updateStatus {
                                it.copy(
                                    connectionFailures = when {
                                        reset -> 0
                                        else -> it.connectionFailures + 1
                                    },
                                )
                            }
                        }
                        updateStatus { it.copy(phase = event.phase, phaseDetail = event.detail) }
                        if (event.phase != Libre2StreamEvent.Phase.FAILED) {
                            state.value = ConnectionState.Streaming(event.detail)
                        }
                        if (event.phase != lastLoggedPhase || event.detail != lastLoggedDetail) {
                            lastLoggedPhase = event.phase
                            lastLoggedDetail = event.detail
                            val severity = if (event.phase == Libre2StreamEvent.Phase.FAILED) {
                                DiagnosticSeverity.WARNING
                            } else {
                                DiagnosticSeverity.INFO
                            }
                            logEvent(
                                severity,
                                "ble.stream_phase",
                                buildMap {
                                    put("phase", event.phase.name.lowercase())
                                    event.detail?.let { put("detail", it) }
                                },
                            )
                        }
                    }
                }
                }
                if (pollFrameReceived) {
                    // Poll mode: one frame is enough — stop collecting; awaitClose
                    // disconnects, then we sleep for the interval below.
                    throw kotlinx.coroutines.CancellationException("poll frame received")
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                if (!kotlinx.coroutines.currentCoroutineContext().isActive) throw e // real cancellation
                // Our own poll stop: fall through to the sleep below.
            }
            // The flow ended: either a handshake/connection failure or a routine disconnect.
            val fail = failure
            // Transient GATT errors (first-write 133, CCCD races, discovery hiccups) are
            // routine on these sensors — Juggluco reconnects on them; the real log showed
            // connected → authenticating → write_133 → status_19, so the link itself works.
            val retryable = fail == null || isRetryableDetail(fail.detail)
            if (fail != null && !retryable) {
                // A genuine failure (crypto rejection, missing service…) must not spin.
                state.value = ConnectionState.Failed(DriverError.Unexpected(fail.detail ?: "stream_failed"))
                return
            }
            val calmRetry = fail?.detail == BLUETOOTH_OFF || fail?.detail == BLUETOOTH_PERMISSION
            // Fresh NFC enable (< 2 min): retry fast — the sensor advertises in windows and
            // the pairing window may be open only now; do not waste it on growing backoff.
            val freshEnable = java.time.Duration.between(provisioning.enabledAt, clock.instant()).seconds < 120
            if (!calmRetry && !freshEnable) attempt++
            if (freshEnable) attempt = 0
            val backoff = if (calmRetry) {
                // Bluetooth off (theatre, flight) or permission not granted yet: wait
                // calmly; the limit must not apply (a retry succeeds once BT/permission is back).
                Duration.ofSeconds(5)
            } else {
                // Fast exponential attempts for the first ~25 minutes, then — never give
                // up (owner report 2026-11-26: "bluetooth оборвался", and the app went
                // silent until a manual tap; a 24/7 CGM receiver must keep trying for
                // as long as the service runs, like Juggluco does). The cadence floors
                // at SLOW_RETRY; the SensorLab "sensor stopped advertising" hint still
                // offers the NFC re-enable remedy for a dormant sensor.
                reconnectDelay(attempt) ?: SLOW_RETRY
            }
            updateStatus { it.copy(phase = Libre2StreamEvent.Phase.CONNECTING, phaseDetail = null) }
            if (pollFrameReceived && pollIntervalMinutes > 0) {
                delay(pollIntervalMinutes * 60_000L)
                continue
            }
            delay(backoff.toMillis())
        }
    }

    /** Transient link-layer/handshake errors worth another connection attempt. */
    private fun isRetryableDetail(detail: String?): Boolean {
        if (detail == null) {
            // Every genuine failure carries a detail (crypto rejection, missing service…);
            // a null detail is a spurious/unknown event — bounded retries, never a
            // permanent stream exit on it (owner's overnight log 2026-11-26).
            return true
        }
        if (detail == BLUETOOTH_OFF || detail == BLUETOOTH_PERMISSION) return true
        return detail.startsWith("write_") || detail.startsWith("cccd") || detail.endsWith("_cccd") ||
            detail.startsWith("discover_")
    }

    private fun reconnectDelay(attempt: Int): Duration? {
        if (attempt > MAX_RECONNECT_ATTEMPTS) return null
        val seconds = minOf(60L, 1L shl minOf(attempt, 6))
        return Duration.ofSeconds(seconds)
    }

    // ---------------------------------------------------------------- frames → measurements

    private fun onFrame(frame: BleFrame) {
        val now = clock.instant()
        // The sensor minute counts from activation; anchor it to wall-clock once.
        if (epoch == null) epoch = now.minus(Duration.ofMinutes(frame.sensorMinute.toLong()))
        updateStatus {
            it.copy(
                lastFrameAt = now,
                sensorMinute = frame.sensorMinute,
                currentRawAdc = frame.current?.rawAdc,
                lastSourceNfc = false,
                framesReceived = it.framesReceived + 1,
            )
        }
        // Milestone logging: the first frame after (re)connect, then stats every 30 frames.
        if (status.value.framesDecoded == 0L && frame.current?.valid == true) {
            logEvent(
                DiagnosticSeverity.INFO, "ble.first_frame",
                mapOf("sensor_minute" to frame.sensorMinute.toString(), "raw" to (frame.current?.rawAdc ?: 0).toString()),
            )
        } else if (status.value.framesReceived % 30L == 0L) {
            logEvent(
                DiagnosticSeverity.INFO, "ble.frame_stats",
                mapOf(
                    "received" to status.value.framesReceived.toString(),
                    "decoded" to status.value.framesDecoded.toString(),
                    "bad" to status.value.badFrames.toString(),
                ),
            )
        }
        val current = frame.current ?: return updateStatus { it.copy(badFrames = it.badFrames + 1) }
        if (!current.valid) return // warm-up or a dropped sample: no measurement
        if (frame.sensorMinute > WEAR_LIMIT_MINUTES) {
            state.value = ConnectionState.Failed(DriverError.Unexpected("sensor_expired"))
            streamJob?.cancel()
            return
        }

        val measuredAt = epoch!!.plus(Duration.ofMinutes((frame.sensorMinute - (current.lagMinutes ?: 0)).toLong()))
        updateStatus { it.copy(framesDecoded = it.framesDecoded + 1) }

        // Values are always produced (owner decision 2026-11-25: calibration optional).
        // Without pairs a placeholder scale is used and the value is UNCALIBRATED —
        // provisional numbers are never fed to the alarm engine.
        val estimate = calibration.estimate(current.rawAdc, frame.sensorMinute)
        if (!estimate.plausible) {
            // Outside the meter range 1.1–33.3 mmol/L (owner 2026-11-27): never shown or
            // alarmed on. The old 40 floor hid a genuine 30-minute hypo (26–39 mg/dL,
            // overnight log 2026-11-26) — now 20–600 mg/dL lets real severe hypos through.
            logEvent(
                DiagnosticSeverity.WARNING, "ble.estimate_implausible",
                mapOf("raw" to current.rawAdc.toString(), "value_mgdl" to estimate.mgDl.toInt().toString()),
            )
            updateStatus { it.copy(calibration = calibration, currentEstimateMgDl = null) }
            return
        }
        recordEstimate(estimate.mgDl, measuredAt)
        updateStatus {
            it.copy(
                calibration = calibration,
                currentEstimateMgDl = estimate.mgDl,
                estimateProvisional = estimate.provisional,
                trend = computeTrend(),
            )
        }

        val measurement = Measurement(
            id = UUID.randomUUID(),
            measuredAt = measuredAt,
            measuredAtOffset = null,
            receivedAt = now,
            valueMgDl = estimate.mgDl,
            sourceType = MeasurementSource.CGM,
            sourceDriverId = DRIVER_ID,
            sessionRef = null,
            qualityStatus = if (estimate.provisional) QualityStatus.UNCALIBRATED else QualityStatus.UNVERIFIED,
            trend = null,
            note = null,
        )
        measurements.tryEmit(measurement)
        measurementSink?.invoke(measurement)
        // Owner decision 2026-11-25: alarms fire on every value, calibrated or not
        // (provisional values are approximate — the notification says so).
        alarmEngine.evaluate(estimate.mgDl, now)?.let { alarmEvents.tryEmit(it) }
        synchronized(history) {
            history.addLast(measurement)
            while (history.isNotEmpty() &&
                Duration.between(history.first().measuredAt, now) > historyWindow
            ) {
                history.removeFirst()
            }
        }
    }

    override suspend fun readHistory(): DriverResult<List<Measurement>> = guarded(Capability.HISTORY) {
        synchronized(history) { DriverResult.Success(history.toList()) }
    }

    // ---------------------------------------------------------------- calibration

    /**
     * Adds a finger-stick reference pair (a manual meter reading taken alongside the current
     * raw value). Since 2026-11-26 every NEW meter entry auto-calibrates, so the list is
     * capped to the newest [RawCalibration.MAX_PAIRS] + 2 pairs.
     */
    fun addCalibrationPair(rawAdc: Int, meterMgDl: Double, sensorMinute: Int?) {
        val minute = sensorMinute ?: status.value.sensorMinute ?: 0
        val pair = RawCalibration.CalibrationPair(rawAdc = rawAdc, meterMgDl = meterMgDl, sensorMinute = minute)
        calibration = RawCalibration(
            (calibration.pairs() + pair).sortedBy { it.sensorMinute }.takeLast(RawCalibration.MAX_PAIRS + 2),
        )
        updateStatus { it.copy(calibration = calibration) }
        calibrationSink?.invoke(calibration.pairs())
        // Logged so "калибровка не ставится" is answerable from the report alone: the pair
        // actually stored, its sensor minute and the resulting pair count (owner report
        // 2026-11-26).
        logEvent(
            DiagnosticSeverity.INFO, "ble.calibration_pair_added",
            mapOf(
                "raw" to rawAdc.toString(),
                "meter_mgdl" to meterMgDl.toString(),
                "sensor_minute" to minute.toString(),
                "pairs" to calibration.pairs().size.toString(),
            ),
        )
    }

    /**
     * Restores persisted calibration pairs (e.g. after a process restart). Keeps the
     * NEWEST [RawCalibration.MAX_PAIRS] pairs: the old `take()` kept the oldest ones and
     * silently dropped the freshest calibrations after every process death — exactly the
     * pairs the anchored fit depends on (owner report 2026-11-30: values kept drifting
     * from the meter despite recent calibrations).
     */
    fun restoreCalibration(pairs: List<RawCalibration.CalibrationPair>) {
        if (pairs.isEmpty()) return
        calibration = RawCalibration(
            pairs.sortedBy { it.sensorMinute }.takeLast(RawCalibration.MAX_PAIRS),
        )
        updateStatus { it.copy(calibration = calibration) }
    }

    /** Drops every calibration pair (owner request 2026-11-26: reset from Настройки). */
    fun clearCalibration() {
        calibration = RawCalibration()
        updateStatus { it.copy(calibration = calibration) }
        calibrationSink?.invoke(emptyList())
    }

    fun calibrationPairs(): List<RawCalibration.CalibrationPair> = calibration.pairs()

    // ---------------------------------------------------------------- diagnostics

    override suspend fun diagnose(): DiagnosticReport = DiagnosticReport(
        driverId = DRIVER_ID,
        at = clock.instant(),
        checks = buildList {
            val s = status.value
            add(DiagnosticCheck("ble.provisioned", if (provisioned) CheckStatus.OK else CheckStatus.FAILED))
            add(
                DiagnosticCheck(
                    "ble.stream_phase",
                    when (s.phase) {
                        Libre2StreamEvent.Phase.STREAMING -> CheckStatus.OK
                        Libre2StreamEvent.Phase.FAILED -> CheckStatus.FAILED
                        Libre2StreamEvent.Phase.CONNECTING, Libre2StreamEvent.Phase.CONNECTED,
                        Libre2StreamEvent.Phase.AUTHENTICATING, null,
                        -> CheckStatus.WARNING
                        Libre2StreamEvent.Phase.CLOSED -> CheckStatus.WARNING
                    },
                ),
            )
            add(
                DiagnosticCheck(
                    "ble.frames",
                    when {
                        s.framesDecoded == 0L -> CheckStatus.FAILED
                        s.badFrames > s.framesDecoded -> CheckStatus.FAILED
                        else -> CheckStatus.OK
                    },
                ),
            )
            add(
                DiagnosticCheck(
                    "ble.calibration",
                    when {
                        calibrationPairs().isEmpty() -> CheckStatus.WARNING // values are provisional
                        calibrationPairs().size == 1 -> CheckStatus.WARNING
                        else -> CheckStatus.OK
                    },
                ),
            )
            add(
                DiagnosticCheck(
                    "ble.alarms",
                    when {
                        // Alarms run on every value (owner decision 2026-11-25), so the only
                        // failure mode is thresholds never having been configured.
                        !alarmEngine.enabled -> CheckStatus.WARNING
                        else -> CheckStatus.OK
                    },
                ),
            )
            add(DiagnosticCheck("libre2.values_unverified_by_design", CheckStatus.NOT_APPLICABLE))
        },
    )

    private fun updateStatus(mutate: (StreamStatus) -> StreamStatus) {
        status.value = mutate(status.value)
    }

    private fun logEvent(severity: org.universalcgm.core.model.DiagnosticSeverity, code: String, details: Map<String, String>) {
        logSink?.record(
            org.universalcgm.core.model.DiagnosticEvent(
                clock.instant(),
                org.universalcgm.core.model.DiagnosticCategory.BLE,
                severity,
                code,
                details,
            ),
        )
    }

    companion object {
        const val DRIVER_ID = "libre2-ble-research"

        /** Juggluco NumericParameters defaults: 60 min warm-up, 14 days wear. */
        const val WARMUP_MINUTES = 60
        const val WEAR_LIMIT_MINUTES = 20160

        const val MAX_RECONNECT_ATTEMPTS = 30

        /** After the fast attempts run out: retry forever at this cadence, never give up. */
        val SLOW_RETRY: Duration = Duration.ofMinutes(5)

        /** Transport detail that means "Bluetooth is off right now": retry, never give up. */
        const val BLUETOOTH_OFF = "bluetooth_off"

        /** Transport detail for a missing BLUETOOTH_CONNECT permission: retryable too. */
        const val BLUETOOTH_PERMISSION = "bluetooth_permission"
    }
}
