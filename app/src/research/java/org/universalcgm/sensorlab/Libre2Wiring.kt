package org.universalcgm.sensorlab

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.nfc.Tag
import android.nfc.tech.NfcV
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.universalcgm.core.model.DiagnosticCategory
import org.universalcgm.core.model.DiagnosticEvent
import org.universalcgm.core.model.DiagnosticSeverity
import org.universalcgm.drivers.api.SensorDriver
import org.universalcgm.drivers.libre2.GuardedNfcTransport
import org.universalcgm.drivers.libre2.NfcCommandPolicy
import org.universalcgm.drivers.libre2.PatchInfoResult
import org.universalcgm.drivers.libre2ble.Gen2NfcSession
import org.universalcgm.drivers.libre2ble.Libre2BleDriver
import org.universalcgm.drivers.libre2ble.Libre2BleTransport
import org.universalcgm.drivers.libre2ble.NfcScanOutcome
import java.io.IOException
import java.time.Clock

/**
 * The research flavor's Libre 2 wiring: creates (once) and owns the [Libre2BleDriver], runs
 * the two NFC sessions — the Gen2 enable-streaming exchange and the instant glucose read —
 * on the NFC binder thread, and restores the persisted settings into every fresh driver.
 *
 * Everything the standard build must never see is reachable only from here
 * (docs/PROTOCOL_RESEARCH.md, Stage B). The public surface is stable API for the rest of
 * the research flavor; [FlavorBle] is the thin facade over it.
 */
object Libre2Wiring {
    /** Result of the last NFC enable attempt, surfaced to the UI (and auto-actions). */
    sealed interface EnableOutcome {
        data object Success : EnableOutcome
        data class Failed(val stage: String) : EnableOutcome
    }

    @Volatile
    internal var application: Application? = null
        private set

    @Volatile
    private var driver: Libre2BleDriver? = null

    private val _enableResult = MutableStateFlow<EnableOutcome?>(null)
    val enableResult: kotlinx.coroutines.flow.StateFlow<EnableOutcome?> = _enableResult.asStateFlow()

    private val _nfcReadResult = MutableStateFlow<NfcScanOutcome?>(null)
    val nfcReadResult: kotlinx.coroutines.flow.StateFlow<NfcScanOutcome?> = _nfcReadResult.asStateFlow()

    /** Called once from [AppContainer] init (research build only). */
    fun init(app: Application) {
        application = app
    }

    /** The driver singleton: created on first use, restored from prefs, never rebuilt. */
    fun driver(container: AppContainer): Libre2BleDriver {
        val app = application
        check(app != null) { "Libre2Wiring.init must run first" }
        val existing = driver
        if (existing != null) return existing
        val created = Libre2BleDriver(
            streamSource = Libre2BleTransport(app),
            store = PrefsSensorProvisioningStore(app),
            scope = container.streamScope,
            clock = container.clock,
            calibrationSink = CalibrationPrefs::save,
            logSink = logcatMirror(container),
            // Synchronous sink: NFC reads happen on the NFC binder thread, and the
            // readings()-flow collector on Main may not be subscribed yet — without this,
            // values were silently dropped instead of being saved to «Измерения».
            measurementSink = { measurement ->
                container.appScope.launch { container.measurements.save(measurement) }
            },
        )
        CalibrationPrefs.restorePairs(created)
        // A repeat may wait when the alarm was answered with a treatment (owner 2026-12-01).
        AlarmQuietGate.start(container)
        created.setAlarmRefireGate(AlarmQuietGate::mayRefire)
        CalibrationPrefs.restoreAlarmThresholds(created)
        created.setPollIntervalMinutes(ResearchPrefs.prefs(app).getInt(ResearchPrefs.KEY_POLL_MINUTES, 0))
        // The Abbott factory-calibration path (owner decision 2026-12-02, «путь 1»): values
        // become LibreLink's own numbers while the bridge answers; the finger-stick fit
        // stays as the fallback. Needs LibreLink installed — retried after every NFC tap.
        AbbottFactoryEstimator.install(container, created)
        driver = created
        container.appScope.launch {
            created.readings().collect { measurement ->
                // 2026-12-07 (BLE retention debugging): every reading also goes to logcat
                // so a live adb session sees when the stream's frames stop arriving.
                android.util.Log.i(
                    "Libre2Ble",
                    "reading ${"%.1f".format(measurement.valueMgDl)} mg/dL at ${measurement.measuredAt}",
                )
                container.measurements.save(measurement)
            }
        }
        return created
    }

    /**
     * The diagnostic sink that ALSO mirrors every `ble.*` event into logcat (tag
     * "Libre2Ble"). The in-app report stays the source of truth; the mirror exists for
     * live debugging with adb (owner request 2026-12-07: the stream drops after
     * ~3 minutes — the exact drop status and the last frame time are only visible this way).
     */
    private fun logcatMirror(container: AppContainer): org.universalcgm.core.model.DiagnosticSink =
        org.universalcgm.core.model.DiagnosticSink { event ->
            container.diagnosticLog.record(event)
            val priority = when (event.severity) {
                org.universalcgm.core.model.DiagnosticSeverity.ERROR -> android.util.Log.ERROR
                org.universalcgm.core.model.DiagnosticSeverity.WARNING -> android.util.Log.WARN
                else -> android.util.Log.INFO
            }
            android.util.Log.println(
                priority,
                "Libre2Ble",
                buildString {
                    append(event.code)
                    if (event.details.isNotEmpty()) {
                        append(' ')
                        event.details.entries.joinTo(this, " ") { (k, v) -> "$k=$v" }
                    }
                },
            )
        }

    fun extraDrivers(container: AppContainer): List<SensorDriver> = listOf(driver(container))

    /**
     * The Stage B NFC hook. Runs on the NFC binder thread inside an armed reader-mode session;
     * every byte it sends passes the [NfcCommandPolicy] allowlist with the Gen2 shapes enabled.
     */
    fun gen2EnableHook(container: AppContainer): (Tag) -> Unit = { tag ->
        runEnableSession(container, tag)
    }

    /** Instant NFC glucose scan: authenticated FRAM read on an armed tap (research only). */
    fun gen2ReadHook(container: AppContainer): (Tag) -> Unit = { tag ->
        runGlucoseReadSession(container, tag)
    }

    /** Called when a new scan is armed: clears the previous outcome so the UI can show loading. */
    fun resetNfcReadResult() {
        _nfcReadResult.value = null
    }

    private fun runEnableSession(container: AppContainer, tag: Tag) {
        val sink = container.diagnosticLog
        val clock: Clock = container.clock
        val bleDriver = driver(container)
        val nfcV = NfcV.get(tag)
        if (nfcV == null) {
            _enableResult.value = EnableOutcome.Failed("no_nfcv")
            sink.record(DiagnosticEvent(clock.instant(), DiagnosticCategory.BLE, DiagnosticSeverity.WARNING, "ble.enable_failed", mapOf("stage" to "no_nfcv")))
            return
        }
        try {
            nfcV.connect()
            val guarded = GuardedNfcTransport(raw = { nfcV.transceive(it) }, gen2ResearchEnabled = true)

            // Identify first: never send the enable command to an unknown sensor.
            val patch = PatchInfoResult.parse(guarded.send(NfcCommandPolicy.READ_PATCH_INFO.toByteArray()))
            val securityGeneration = (patch as? PatchInfoResult.Ok)?.info?.securityGeneration
            if (securityGeneration != 2) {
                _enableResult.value = EnableOutcome.Failed("not_security_gen2")
                sink.record(
                    DiagnosticEvent(
                        clock.instant(), DiagnosticCategory.BLE, DiagnosticSeverity.WARNING, "ble.enable_refused",
                        mapOf("reason" to "not_security_gen2", "security_gen" to (securityGeneration?.toString() ?: "?")),
                    ),
                )
                return
            }
            // The Abbott factory bridge needs these 6 bytes for every call — keep the
            // freshest copy of the sensor's patch info.
            (patch as? PatchInfoResult.Ok)?.info?.bytes?.toByteArray()?.let { bytes ->
                application?.let { AbbottFactoryEstimator.savePatchInfo(it, bytes) }
            }

            val result = bleDriver.enableStreamingOverNfc(tag.id ?: ByteArray(0), guarded::send)
            val event = when (result) {
                is Gen2NfcSession.EnableResult.Success -> {
                    _enableResult.value = EnableOutcome.Success
                    // The patch info was just captured: the factory estimator can install
                    // now even if LibreLink appeared after the driver was created.
                    // Synchronous: this NFC binder thread is off the UI, and the stream
                    // packets that follow should carry factory values right away.
                    AbbottFactoryEstimator.install(container, bleDriver, synchronous = true)
                    // One tap does everything: start the background stream right away so a
                    // value appears without another button press (owner request 2026-11-25).
                    // Only when BLUETOOTH_CONNECT is already granted; otherwise the UI asks
                    // for it and the scan button starts the stream.
                    application?.let { app ->
                        if (Build.VERSION.SDK_INT < 31 ||
                            ContextCompat.checkSelfPermission(
                                app,
                                Manifest.permission.BLUETOOTH_CONNECT,
                            ) == PackageManager.PERMISSION_GRANTED
                        ) {
                            try {
                                Libre2StreamService.start(app)
                            } catch (_: RuntimeException) {
                                // FGS start restricted (app backgrounded mid-tap): the scan
                                // button starts it instead.
                            }
                        }
                    }
                    DiagnosticEvent(
                        clock.instant(), DiagnosticCategory.BLE, DiagnosticSeverity.INFO, "ble.streaming_enabled",
                        mapOf("root_slot" to result.rootSlot.toString()),
                    )
                }
                is Gen2NfcSession.EnableResult.Failed -> {
                    _enableResult.value = EnableOutcome.Failed(result.stage)
                    DiagnosticEvent(
                        clock.instant(), DiagnosticCategory.BLE, DiagnosticSeverity.WARNING, "ble.enable_failed",
                        mapOf("stage" to result.stage),
                    )
                }
            }
            sink.record(event)
        } catch (_: IOException) {
            _enableResult.value = EnableOutcome.Failed("tag_lost")
            sink.record(DiagnosticEvent(clock.instant(), DiagnosticCategory.BLE, DiagnosticSeverity.WARNING, "ble.enable_failed", mapOf("stage" to "tag_lost")))
        } catch (_: org.universalcgm.drivers.libre2.NfcCommandDeniedException) {
            _enableResult.value = EnableOutcome.Failed("command_denied")
            sink.record(DiagnosticEvent(clock.instant(), DiagnosticCategory.BLE, DiagnosticSeverity.ERROR, "ble.enable_failed", mapOf("stage" to "command_denied")))
        } finally {
            try {
                nfcV.close()
            } catch (_: IOException) {
                // already gone
            }
        }
    }

    private fun runGlucoseReadSession(container: AppContainer, tag: Tag) {
        val sink = container.diagnosticLog
        val clock: Clock = container.clock
        val driver = driver(container)
        val nfcV = NfcV.get(tag)
        if (nfcV == null) {
            _nfcReadResult.value = NfcScanOutcome.Failed("no_nfcv")
            sink.record(DiagnosticEvent(clock.instant(), DiagnosticCategory.BLE, DiagnosticSeverity.WARNING, "ble.nfc_read_failed", mapOf("stage" to "no_nfcv")))
            return
        }
        try {
            nfcV.connect()
            val guarded = GuardedNfcTransport(raw = { nfcV.transceive(it) }, gen2ResearchEnabled = true)
            val uid = tag.id ?: ByteArray(0)
            // Refresh the patch info the factory bridge feeds on (harmless read, and the
            // sensor may have been replaced since the last enable).
            PatchInfoResult.parse(guarded.send(NfcCommandPolicy.READ_PATCH_INFO.toByteArray()))
                .let { it as? PatchInfoResult.Ok }
                ?.info?.bytes?.toByteArray()
                ?.let { bytes -> application?.let { app -> AbbottFactoryEstimator.savePatchInfo(app, bytes) } }
            // Synchronous (NFC binder thread): the scan that follows wants the factory value.
            AbbottFactoryEstimator.install(container, driver, synchronous = true)
            _nfcReadResult.value = driver.readNfcNow(uid, guarded::send)
        } catch (_: IOException) {
            _nfcReadResult.value = NfcScanOutcome.Failed("tag_lost")
            sink.record(DiagnosticEvent(clock.instant(), DiagnosticCategory.BLE, DiagnosticSeverity.WARNING, "ble.nfc_read_failed", mapOf("stage" to "tag_lost")))
        } catch (_: org.universalcgm.drivers.libre2.NfcCommandDeniedException) {
            _nfcReadResult.value = NfcScanOutcome.Failed("command_denied")
            sink.record(DiagnosticEvent(clock.instant(), DiagnosticCategory.BLE, DiagnosticSeverity.ERROR, "ble.nfc_read_failed", mapOf("stage" to "command_denied")))
        } finally {
            try {
                nfcV.close()
            } catch (_: IOException) {
                // already gone
            }
        }
    }
}
