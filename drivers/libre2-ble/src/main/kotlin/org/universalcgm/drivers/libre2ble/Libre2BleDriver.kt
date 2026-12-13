package org.universalcgm.drivers.libre2ble

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.universalcgm.core.model.Capability
import org.universalcgm.core.model.ConnectionState
import org.universalcgm.core.model.DriverError
import org.universalcgm.core.model.Measurement
import org.universalcgm.drivers.api.BaseSensorDriver
import org.universalcgm.drivers.api.DriverResult
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.ArrayDeque

/**
 * FreeStyle Libre 2 "security generation 2" BLE streaming driver — the Juggluco-style direct
 * reading path, research builds only. Pipeline: NFC enable-streaming (before [start], record
 * kept in [store]) → GATT connect → Gen2 login handshake → per-minute frames → decrypt →
 * raw ADC → glucose **only** through the user's finger-stick calibration ([RawCalibration]);
 * no Abbott conversion algorithm is used.
 *
 * Calibration pairs belong to ONE physical sensor (owner rule 2026-11-30: «если датчик
 * менялся, то прошлые калибровки к нему не относятся»): a replaced sensor's raw scale is
 * different, so every sensor identification — NFC enable, NFC scan, or a stream minute
 * regression — drops the previous sensor's pairs.
 *
 * Facade over single-purpose collaborators ([SRP]): [StreamSessionLoop] (reconnect cadence),
 * [StreamFrameHandler] (frames), [SensorReadingPipeline] (raw → readings, shared with the
 * NFC path, [DRY]), [NfcGlucoseReader], [DriverCalibration], [TrendEstimator],
 * [StreamReconnectPolicy], [DriverEventLogger], [DriverSelfDiagnosis].
 *
 * Safety boundaries (docs/PROTOCOL_RESEARCH.md, Stage B): enabling streaming breaks
 * LibreLink alarms for that sensor — the NFC command leaves this app only through the
 * [org.universalcgm.drivers.libre2.NfcCommandPolicy] allowlist, in research builds, after an
 * explicit user action. Values are UNVERIFIED / UNCALIBRATED (owner decision 2026-11-25:
 * calibration is optional and values always flow).
 */
class Libre2BleDriver(
    private val streamSource: Libre2StreamSource,
    private val store: SensorProvisioningStore,
    private val scope: CoroutineScope,
    private val clock: Clock,
    private val random: SecureRandom = SecureRandom(),
    private val historyWindow: Duration = Duration.ofHours(24),
    /** Called with the sensor UID and the current pairs whenever they change; persist them. */
    private val calibrationSink: ((ByteArray?, List<RawCalibration.CalibrationPair>) -> Unit)? = null,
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

    override val descriptor = libre2BleDescriptor()

    private val state = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    override fun observeState(): Flow<ConnectionState> = state.asStateFlow()

    private val status = MutableStateFlow(StreamStatus.INITIAL)
    val streamStatus: StateFlow<StreamStatus> = status.asStateFlow()

    /**
     * Whether a sensor is provisioned, as a flow: the scan card and «Забыть датчик»
     * react to [forget]/[enableStreamingOverNfc] at once. Owner report 2026-12-07:
     * «забыть датчик не работает» — the card read a plain snapshot and kept offering
     * plain READ scans after the store was already cleared, so the re-enable flow
     * never appeared.
     */
    private val _provisionedState = MutableStateFlow(store.load() != null)
    val provisionedState: StateFlow<Boolean> = _provisionedState.asStateFlow()

    private val measurements = MutableSharedFlow<Measurement>(extraBufferCapacity = 64)
    override fun readings(): SharedFlow<Measurement> = measurements.asSharedFlow()

    /** Threshold alarms (best effort, research only; see [AlarmEngine]). */
    private val alarmEvents = MutableSharedFlow<AlarmEngine.AlarmEvent>(extraBufferCapacity = 8)
    val alarms: SharedFlow<AlarmEngine.AlarmEvent> = alarmEvents.asSharedFlow()

    private val history = ArrayDeque<Measurement>()
    private var streamJob: Job? = null

    private val logger = DriverEventLogger(clock, logSink)
    private val calibrationStore = DriverCalibration(calibrationSink, logger)
    private val readingPipeline = SensorReadingPipeline(
        driverId = DRIVER_ID,
        calibration = calibrationStore.provider(),
        status = status,
        measurements = measurements,
        measurementSink = measurementSink,
        alarmEngine = alarmEngine,
        alarmEvents = alarmEvents,
        history = history,
        historyWindow = historyWindow,
        logger = logger,
    )
    private val frameHandler = StreamFrameHandler(
        clock = clock,
        status = status,
        connectionState = state,
        pipeline = readingPipeline,
        calibration = calibrationStore.provider(),
        logger = logger,
        onSensorExpired = { streamJob?.cancel() },
        onSensorReplaced = { onStreamSensorReplaced() },
        estimator = { packet, minute, receivedAt ->
            packetEstimator?.invoke(packet, minute, receivedAt)
        },
    )
    private val sessionLoop = StreamSessionLoop(
        streamSource = streamSource,
        clock = clock,
        status = status,
        connectionState = state,
        pollIntervalMinutes = { pollIntervalMinutes },
        onFrame = frameHandler::accept,
        onFatalFailure = { detail ->
            state.value = ConnectionState.Failed(DriverError.Unexpected(detail))
        },
        logger = logger,
    )
    private val nfcReader = NfcGlucoseReader(
        random = random,
        clock = clock,
        pipeline = readingPipeline,
        status = status,
        logger = logger,
        scanEstimator = { uid, fram, minute -> scanEstimator?.invoke(uid, fram, minute) },
        measurementSink = measurementSink,
        driverId = DRIVER_ID,
    )
    private val selfDiagnosis = DriverSelfDiagnosis(
        driverId = DRIVER_ID,
        clock = clock,
        provisioned = { provisioned },
        status = { status.value },
        calibrationPairs = { calibrationPairs() },
        alarmsEnabled = { alarmEngine.enabled },
    )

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

    /** See [AlarmEngine.refireGate] — the app decides whether a repeat may wait. */
    fun setAlarmRefireGate(gate: ((AlarmEngine.AlarmKind, Double, java.time.Instant) -> Boolean)?) {
        alarmEngine.refireGate = gate
    }

    // ---------------------------------------------------------------- factory estimator

    /**
     * Research (drivers/libre2-abbott): an estimator that converts each DECRYPTED stream
     * packet into a factory-calibrated estimate. When it returns a value for a reading,
     * that value replaces the finger-stick estimate (measurement marked
     * [org.universalcgm.core.model.QualityStatus.FACTORY]); when it returns null the
     * finger-stick path runs exactly as before. Called on the GATT thread — must be
     * fast and never throw.
     */
    @Volatile
    private var packetEstimator: ((packet: ByteArray, sensorMinute: Int, receivedAt: Instant) -> PacketEstimate?)? = null

    /**
     * Research: the NFC-scan counterpart — (sensor UID, decrypted 344-byte FRAM, sensor
     * minute) → estimate. Same fallback rules as [setPacketEstimator].
     */
    @Volatile
    private var scanEstimator: ((uid: ByteArray, fram: ByteArray, sensorMinute: Int) -> PacketEstimate?)? = null

    /** Installs/clears the stream packet estimator; null restores the finger-stick-only path. */
    fun setPacketEstimator(estimator: ((packet: ByteArray, sensorMinute: Int, receivedAt: Instant) -> PacketEstimate?)?) {
        packetEstimator = estimator
        logger.info("ble.estimate_source", mapOf("factory_packet_estimator" to (estimator != null).toString()))
    }

    /** Installs/clears the NFC scan estimator; null restores the finger-stick-only path. */
    fun setScanEstimator(estimator: ((uid: ByteArray, fram: ByteArray, sensorMinute: Int) -> PacketEstimate?)?) {
        scanEstimator = estimator
        logger.info("ble.estimate_source", mapOf("factory_scan_estimator" to (estimator != null).toString()))
    }

    // ---------------------------------------------------------------- NFC (Stage B, step 1)

    /**
     * Runs the NFC enable-streaming exchange over [transceive] (which must be policy-guarded)
     * and keeps the provisioning record. After this the sensor's BLE link belongs to this
     * phone: LibreLink alarms stop working for it.
     */
    fun enableStreamingOverNfc(
        uid: ByteArray,
        transceive: (ByteArray) -> ByteArray?,
    ): Gen2NfcSession.EnableResult {
        val result = Gen2NfcSession(transceive, random).enableStreaming(uid)
        if (result is Gen2NfcSession.EnableResult.Success) {
            // A replaced sensor starts a NEW raw scale and a NEW minute timeline: drop the
            // previous sensor's calibration pairs (owner rule 2026-11-30) and re-anchor the
            // stream epoch, so frames are stamped on the new sensor's clock.
            if (calibrationStore.onSensor(uid)) {
                frameHandler.resetEpoch()
                status.value = status.value.copy(calibration = calibrationStore.current)
            }
            store.save(
                SensorProvisioning(
                    uid = uid.copyOf(),
                    provisioning = result.provisioning,
                    bleAddress = result.bleAddress,
                    enabledAt = clock.instant(),
                ),
            )
            _provisionedState.value = true
        }
        return result
    }

    /** True when [start] can connect without a new NFC tap. */
    val provisioned: Boolean get() = store.load() != null    /** Reads the sensor's FRAM over NFC right now — see [NfcGlucoseReader]. */
    fun readNfcNow(uid: ByteArray, transceive: (ByteArray) -> ByteArray?): NfcScanOutcome {
        // The scanned sensor's raw scale is the one the estimate must use: a different UID
        // than the stored pairs belong to (owner rule 2026-11-30) drops them first.
        if (calibrationStore.onSensor(uid)) {
            status.value = status.value.copy(calibration = calibrationStore.current)
        }
        val outcome = nfcReader.read(uid, transceive)
        if (outcome is NfcScanOutcome.Success) {
            // The tap just woke the sensor: it advertises only for a short window now.
            // Kick the stream loop out of its backoff so the reconnect happens inside
            // that window (owner report 2026-12-07: the loop slept 5+ minutes and missed
            // it on every tap — the scan value arrived, the stream never followed).
            sessionLoop.kick()
        }
        return outcome
    }

    /** The stored provisioning record, if any (for UI display of the enable time). */
    fun provisioningSnapshot(): SensorProvisioning? = store.load()

    /** Drops the stored provisioning: the next stream needs a new NFC enable tap. */
    fun forget() {
        streamJob?.cancel()
        streamJob = null
        state.value = ConnectionState.Idle
        frameHandler.resetEpoch()
        store.clear()
        _provisionedState.value = false
    }

    override suspend fun start(): DriverResult<Unit> = guarded(Capability.BLE_STREAM) {
        if (streamJob?.isActive == true) return@guarded DriverResult.Success(Unit)
        val provisioning = store.load()
            ?: return@guarded DriverResult.Failure(DriverError.Unexpected("not_provisioned"))
        val sensorKey = Gen2Crypto.deriveSensorKey(provisioning.rootSlot, provisioning.uid)
            ?: return@guarded DriverResult.Failure(DriverError.Unexpected("key_derivation_failed"))
        state.value = ConnectionState.Streaming()
        streamJob = scope.launch {
            sessionLoop.run(provisioning, sensorKey)
        }
        DriverResult.Success(Unit)
    }

    override suspend fun stop(): DriverResult<Unit> = guarded(Capability.BLE_STREAM) {
        streamJob?.cancel()
        streamJob = null
        state.value = ConnectionState.Idle
        DriverResult.Success(Unit)
    }

    override suspend fun readHistory(): DriverResult<List<Measurement>> = guarded(Capability.HISTORY) {
        synchronized(history) { DriverResult.Success(history.toList()) }
    }

    override suspend fun diagnose() = selfDiagnosis.build()

    // ---------------------------------------------------------------- calibration

    /** Whether [meterMgDl] may calibrate right now ([CalibrationGate]). */
    fun checkCalibration(meterMgDl: Double, now: Instant): CalibrationGate.Verdict {
        val s = status.value
        return CalibrationGate.check(
            meterMgDl = meterMgDl,
            now = now,
            lastFrameAt = s.lastFrameAt,
            sensorMinute = s.sensorMinute,
            history = synchronized(history) { history.toList() },
            pairs = calibrationStore.current.pairs(),
        )
    }

    fun addCalibrationPair(rawAdc: Int, meterMgDl: Double, sensorMinute: Int?) {
        val minute = sensorMinute ?: status.value.sensorMinute ?: 0
        // The pair joins the CURRENT sensor: when the store has no tag yet (e.g. the
        // previous sensor's pairs were dropped at restore), adopt the provisioned UID so
        // the very first pair of the new sensor is already attributed to it.
        if (calibrationStore.sensorUid == null && calibrationStore.current.pairs().isEmpty()) {
            store.load()?.uid?.let(calibrationStore::onSensor)
        }
        // Owner request 2026-12-08 («как либре — предсказание»): the sensor's raw is the
        // interstitial glucose, ~7 min behind blood. Pair the raw against the DELAYED
        // blood (meter − rate×lag) so the calibration line lives on the sensor's frame;
        // the pipeline adds rate×lag back for the display, and right after a calibration
        // the shown value equals the entered meter number exactly. The rate is the
        // RAW-signal rate (2026-12-08: the display-based rate fed back into itself).
        val rate = readingPipeline.lastRateMgDlPerMin
        val paired = if (rate != 0.0) meterMgDl - rate * RawCalibration.BLOOD_LAG_MINUTES else meterMgDl
        calibrationStore.addPair(rawAdc, paired, minute)
        status.value = status.value.copy(calibration = calibrationStore.current)
    }

    /**
     * Restores persisted calibration pairs (e.g. after a process restart) — but ONLY the
     * pairs of the provisioned sensor (owner rule 2026-11-30: «если датчик менялся, то
     * прошлые калибровки к нему не относятся»). Untagged pairs (pre-2026-11-30 format,
     * possibly mixed across sensors) and pairs of another sensor are dropped with a log
     * event instead of being applied.
     *
     * @return true when the pairs were restored, false when they were dropped.
     */
    fun restoreCalibration(sensorUid: ByteArray?, pairs: List<RawCalibration.CalibrationPair>): Boolean {
        if (pairs.isEmpty()) return false
        val provisioningUid = store.load()?.uid
        val foreign = sensorUid == null ||
            (provisioningUid != null && !sensorUid.contentEquals(provisioningUid))
        if (foreign) {
            logger.info(
                "ble.calibration_restore_dropped",
                mapOf(
                    "pairs" to pairs.size.toString(),
                    "reason" to if (sensorUid == null) "untagged" else "sensor_changed",
                ),
            )
            return false
        }
        calibrationStore.restore(sensorUid, pairs)
        status.value = status.value.copy(calibration = calibrationStore.current)
        return true
    }

    fun clearCalibration() {
        calibrationStore.clear()
        status.value = status.value.copy(calibration = calibrationStore.current)
    }

    fun calibrationPairs(): List<RawCalibration.CalibrationPair> = calibrationStore.current.pairs()

    /**
     * Nudges the reconnect loop awake right now (owner report 2026-12-13: overnight the
     * phone's deep sleep froze even the wake-lock hunt — [Libre2StreamService]'s
     * RTC alarm calls this, the same interrupt the NFC tap uses).
     */
    fun nudgeReconnect() {
        sessionLoop.kick()
    }

    /** A stream-detected sensor replacement: the old sensor's pairs no longer apply. */
    private fun onStreamSensorReplaced() {
        calibrationStore.dropForSensorChange()
        status.value = status.value.copy(calibration = calibrationStore.current)
    }

    companion object {
        const val DRIVER_ID = "libre2-ble-research"

        /** Juggluco NumericParameters defaults: 60 min warm-up, 14 days wear. */
        const val WARMUP_MINUTES = 60
        const val WEAR_LIMIT_MINUTES = 20160
    }
}
