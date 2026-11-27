package org.universalcgm.sensorlab

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.nfc.Tag
import android.nfc.tech.NfcV
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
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
import org.universalcgm.drivers.libre2ble.RawCalibration
import org.universalcgm.features.sensorlab.SensorLabViewModel
import java.io.IOException
import java.time.Clock

/**
 * Research flavor wiring for Stage B (docs/PROTOCOL_RESEARCH.md): the Libre 2 Gen2 BLE module.
 *
 * Everything the standard build must never see is created here:
 * - the [Libre2BleDriver] (EXPERIMENTAL, BLE_STREAM + HISTORY);
 * - the NFC hook that runs the Gen2 enable-streaming exchange on an armed tap;
 * - the collection of streamed measurements into the on-device repository.
 */
object FlavorBle {
    /** Result of the last NFC enable attempt, surfaced to the UI (and auto-actions). */
    sealed interface EnableOutcome {
        data object Success : EnableOutcome
        data class Failed(val stage: String) : EnableOutcome
    }

    private val _enableResult = MutableStateFlow<EnableOutcome?>(null)
    val enableResult: kotlinx.coroutines.flow.StateFlow<EnableOutcome?> = _enableResult.asStateFlow()

    @Volatile
    private var driver: Libre2BleDriver? = null

    @Volatile
    private var application: Application? = null

    fun driver(container: AppContainer): Libre2BleDriver {
        val app = application
        check(app != null) { "FlavorBle.init must run first" }
        val existing = driver
        if (existing != null) return existing
        val store = PrefsSensorProvisioningStore(app)
        val created = Libre2BleDriver(
            streamSource = Libre2BleTransport(app),
            store = store,
            scope = container.streamScope,
            clock = container.clock,
            calibrationSink = { pairs -> saveCalibration(app, pairs) },
            logSink = container.diagnosticLog,
            // Synchronous sink: NFC reads happen on the NFC binder thread, and the
            // readings()-flow collector on Main may not be subscribed yet — without this,
            // values were silently dropped instead of being saved to «Измерения».
            measurementSink = { measurement ->
                container.appScope.launch { container.measurements.save(measurement) }
            },
        )
        restoreCalibration(app, created)
        restoreAlarmThresholds(app, created)
        created.setPollIntervalMinutes(
            app.getSharedPreferences(CALIBRATION_PREFS, Context.MODE_PRIVATE).getInt(KEY_POLL_MINUTES, 0),
        )
        driver = created
        container.appScope.launch {
            created.readings().collect { measurement ->
                container.measurements.save(measurement)
            }
        }
        return created
    }

    /** Called once from [AppContainer] init (research build only). */
    fun init(app: Application) {
        application = app
    }

    fun extraDrivers(container: AppContainer): List<SensorDriver> = listOf(driver(container))

    /**
     * The Stage B NFC hook. Runs on the NFC binder thread inside an armed reader-mode session;
     * every byte it sends passes the [NfcCommandPolicy] allowlist with the Gen2 shapes enabled.
     */
    fun gen2EnableHook(container: AppContainer): (Tag) -> Unit = { tag ->
        runEnableSession(container, tag)
    }

    /** Sensor wear countdown for the dashboard (research only). */
    fun sensorWear(container: AppContainer): kotlinx.coroutines.flow.Flow<org.universalcgm.core.model.SensorWear?> =
        driver(container).streamStatus.map { s ->
            s.sensorMinute?.let { org.universalcgm.core.model.SensorWear(Libre2BleDriver.WEAR_LIMIT_MINUTES - it.toLong()) }
        }

    /** Instant NFC glucose scan: authenticated FRAM read on an armed tap (research only). */
    fun gen2ReadHook(container: AppContainer): (Tag) -> Unit = { tag ->
        runGlucoseReadSession(container, tag)
    }

    private val _nfcReadResult = MutableStateFlow<Libre2BleDriver.NfcOutcome?>(null)
    val nfcReadResult: kotlinx.coroutines.flow.StateFlow<Libre2BleDriver.NfcOutcome?> = _nfcReadResult.asStateFlow()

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

            val result = bleDriver.enableStreamingOverNfc(tag.id ?: ByteArray(0), guarded::send)
            val event = when (result) {
                is Gen2NfcSession.EnableResult.Success -> {
                    _enableResult.value = EnableOutcome.Success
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
            _nfcReadResult.value = Libre2BleDriver.NfcOutcome.Failed("no_nfcv")
            sink.record(DiagnosticEvent(clock.instant(), DiagnosticCategory.BLE, DiagnosticSeverity.WARNING, "ble.nfc_read_failed", mapOf("stage" to "no_nfcv")))
            return
        }
        try {
            nfcV.connect()
            val guarded = GuardedNfcTransport(raw = { nfcV.transceive(it) }, gen2ResearchEnabled = true)
            val uid = tag.id ?: ByteArray(0)
            _nfcReadResult.value = driver.readNfcNow(uid, guarded::send)
        } catch (_: IOException) {
            _nfcReadResult.value = Libre2BleDriver.NfcOutcome.Failed("tag_lost")
            sink.record(DiagnosticEvent(clock.instant(), DiagnosticCategory.BLE, DiagnosticSeverity.WARNING, "ble.nfc_read_failed", mapOf("stage" to "tag_lost")))
        } catch (_: org.universalcgm.drivers.libre2.NfcCommandDeniedException) {
            _nfcReadResult.value = Libre2BleDriver.NfcOutcome.Failed("command_denied")
            sink.record(DiagnosticEvent(clock.instant(), DiagnosticCategory.BLE, DiagnosticSeverity.ERROR, "ble.nfc_read_failed", mapOf("stage" to "command_denied")))
        } finally {
            try {
                nfcV.close()
            } catch (_: IOException) {
                // already gone
            }
        }
    }

    /** Research-only «Сканировать датчик» card for the dashboard (owner request 2026-11-26). */
    @Composable
    fun DashboardScanCard(container: AppContainer, modifier: Modifier = Modifier) {
        org.universalcgm.sensorlab.DashboardScanCard(
            container,
            modifier.then(Modifier.fillMaxWidth().fillMaxHeight()),
        )
    }

    /**
     * Every newly saved finger-stick reading becomes a calibration pair (owner request
     * 2026-11-26: "любое значение с глюкометра считать калибровкой") — bound to the
     * sensor's CURRENT raw, and only when that raw is fresh (< 5 min); a stale stream
     * would poison the fit, so such pairs are skipped silently.
     */
    fun addMeterCalibration(container: AppContainer, meterMgDl: Double) {
        val driver = driver(container)
        val status = driver.streamStatus.value
        val raw = status.currentRawAdc ?: return
        val lastFrame = status.lastFrameAt ?: return
        val fresh = java.time.Duration.between(lastFrame, container.clock.instant()).toMinutes() < 5
        if (!fresh || !driver.provisioned) return
        driver.addCalibrationPair(rawAdc = raw, meterMgDl = meterMgDl, sensorMinute = status.sensorMinute)
    }

    /** Research-only controls under the dashboard cards («Забыть датчик»). */
    @Composable
    fun DashboardExtra(container: AppContainer) {
        org.universalcgm.sensorlab.DashboardForgetSensor(container)
    }

    /** Research-only Libre 2 block on the «Диабет» tab of Настройки (owner 2026-11-26). */
    @Composable
    fun SettingsSectionDiabetes(container: AppContainer) {
        org.universalcgm.sensorlab.Libre2SettingsSection(container)
        // Ottai/any-vendor sensor probe (owner request 2026-11-27): read-only NDEF/BLE/GATT.
        org.universalcgm.sensorlab.OttaiResearchSection(container)
    }

    /** Ottai research NFC reader-mode lifecycle (owner request 2026-11-27). */
    fun onNfcResume(activity: android.app.Activity) {
        org.universalcgm.sensorlab.OttaiResearch.onNfcResume(activity)
    }

    fun onNfcPause(activity: android.app.Activity) {
        org.universalcgm.sensorlab.OttaiResearch.onNfcPause(activity)
    }

    /** Research-only phone-setup checklist on the «Телефон» tab of Настройки. */
    @Composable
    fun SettingsSectionPhone() {
        org.universalcgm.sensorlab.PhoneSettingsSection()
    }

    /** Calibration pairs as "raw,meter,minute;…" — trivial to audit, nothing fancy. */
    private fun saveCalibration(app: Application, pairs: List<RawCalibration.CalibrationPair>) {
        val value = pairs.joinToString(";") { "${it.rawAdc},${it.meterMgDl},${it.sensorMinute}" }
        app.getSharedPreferences(CALIBRATION_PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_CALIBRATION, value).apply()
    }

    private fun restoreCalibration(app: Application, driver: Libre2BleDriver) {
        val value = app.getSharedPreferences(CALIBRATION_PREFS, Context.MODE_PRIVATE)
            .getString(KEY_CALIBRATION, null) ?: return
        val pairs = value.split(';').mapNotNull { entry ->
            val parts = entry.split(',')
            if (parts.size != 3) return@mapNotNull null
            val raw = parts[0].toIntOrNull() ?: return@mapNotNull null
            val meter = parts[1].toDoubleOrNull() ?: return@mapNotNull null
            val minute = parts[2].toIntOrNull() ?: return@mapNotNull null
            runCatching { RawCalibration.CalibrationPair(rawAdc = raw, meterMgDl = meter, sensorMinute = minute) }
                .getOrNull()
        }
        driver.restoreCalibration(pairs)
    }

    private fun restoreAlarmThresholds(app: Application, driver: Libre2BleDriver) {
        val prefs = app.getSharedPreferences(CALIBRATION_PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_ALARM_ENABLED, false)) return
        val low = prefs.getFloat(KEY_ALARM_LOW, 70f).toDouble()
        val high = prefs.getFloat(KEY_ALARM_HIGH, 180f).toDouble()
        driver.setAlarmThresholds(low, high)
    }

    private const val CALIBRATION_PREFS = "libre2_ble_research"
    private const val KEY_CALIBRATION = "calibration_pairs"
    private const val KEY_ALARM_ENABLED = "alarm_enabled"
    private const val KEY_ALARM_LOW = "alarm_low"
    private const val KEY_ALARM_HIGH = "alarm_high"
    private const val KEY_POLL_MINUTES = "poll_minutes"
}

