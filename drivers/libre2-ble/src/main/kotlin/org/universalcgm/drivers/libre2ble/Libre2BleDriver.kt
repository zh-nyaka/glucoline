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
import java.util.ArrayDeque

/**
 * FreeStyle Libre 2 "security generation 2" BLE streaming driver — the Juggluco-style direct
 * reading path, research builds only. Pipeline: NFC enable-streaming (before [start], record
 * kept in [store]) → GATT connect → Gen2 login handshake → per-minute frames → decrypt →
 * raw ADC → glucose **only** through the user's finger-stick calibration ([RawCalibration]);
 * no Abbott conversion algorithm is used.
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

    override val descriptor = libre2BleDescriptor()

    private val state = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    override fun observeState(): Flow<ConnectionState> = state.asStateFlow()

    private val status = MutableStateFlow(StreamStatus.INITIAL)
    val streamStatus: StateFlow<StreamStatus> = status.asStateFlow()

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
    private val nfcReader = NfcGlucoseReader(random, clock, readingPipeline, status, logger)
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

    /** Reads the sensor's FRAM over NFC right now — see [NfcGlucoseReader]. */
    fun readNfcNow(uid: ByteArray, transceive: (ByteArray) -> ByteArray?): NfcScanOutcome =
        nfcReader.read(uid, transceive)

    /** The stored provisioning record, if any (for UI display of the enable time). */
    fun provisioningSnapshot(): SensorProvisioning? = store.load()

    /** Drops the stored provisioning: the next stream needs a new NFC enable tap. */
    fun forget() {
        streamJob?.cancel()
        streamJob = null
        state.value = ConnectionState.Idle
        frameHandler.resetEpoch()
        store.clear()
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

    fun addCalibrationPair(rawAdc: Int, meterMgDl: Double, sensorMinute: Int?) {
        val minute = sensorMinute ?: status.value.sensorMinute ?: 0
        calibrationStore.addPair(rawAdc, meterMgDl, minute)
        status.value = status.value.copy(calibration = calibrationStore.current)
    }

    /** Restores persisted calibration pairs (e.g. after a process restart) — newest kept. */
    fun restoreCalibration(pairs: List<RawCalibration.CalibrationPair>) {
        if (pairs.isEmpty()) return
        calibrationStore.restore(pairs)
        status.value = status.value.copy(calibration = calibrationStore.current)
    }

    fun clearCalibration() {
        calibrationStore.clear()
        status.value = status.value.copy(calibration = calibrationStore.current)
    }

    fun calibrationPairs(): List<RawCalibration.CalibrationPair> = calibrationStore.current.pairs()

    companion object {
        const val DRIVER_ID = "libre2-ble-research"

        /** Juggluco NumericParameters defaults: 60 min warm-up, 14 days wear. */
        const val WARMUP_MINUTES = 60
        const val WEAR_LIMIT_MINUTES = 20160
    }
}
