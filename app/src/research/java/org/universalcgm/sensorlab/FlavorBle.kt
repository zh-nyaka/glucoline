package org.universalcgm.sensorlab

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.universalcgm.drivers.libre2ble.CalibrationGate
import org.universalcgm.drivers.libre2ble.Libre2BleDriver
import org.universalcgm.drivers.libre2ble.NfcScanOutcome

/**
 * The research flavor's public facade: the one object the rest of the app sees. Every
 * member is a thin delegation — the driver factory, the NFC sessions and the persisted
 * settings live in [Libre2Wiring]/[CalibrationPrefs], the screens in their own files
 * ([DashboardScanCard] in ScanFlow.kt, [Libre2SettingsSection] in ResearchSettings.kt,
 * [OttaiResearchSection], [PhoneSetupCard]). Research builds only; the standard flavor's
 * [org.universalcgm.sensorlab.FlavorBle] mirror in `app/src/standard` stays empty.
 */
object FlavorBle {
    /** Called once from [AppContainer] init (research build only). */
    fun init(app: android.app.Application) = Libre2Wiring.init(app)

    /** The driver singleton: created on first use, restored from prefs, never rebuilt. */
    fun driver(container: AppContainer) = Libre2Wiring.driver(container)

    fun extraDrivers(container: AppContainer) = Libre2Wiring.extraDrivers(container)

    val enableResult: kotlinx.coroutines.flow.StateFlow<Libre2Wiring.EnableOutcome?>
        get() = Libre2Wiring.enableResult

    val nfcReadResult: kotlinx.coroutines.flow.StateFlow<NfcScanOutcome?>
        get() = Libre2Wiring.nfcReadResult

    fun resetNfcReadResult() = Libre2Wiring.resetNfcReadResult()

    fun gen2EnableHook(container: AppContainer): (android.nfc.Tag) -> Unit =
        Libre2Wiring.gen2EnableHook(container)

    fun gen2ReadHook(container: AppContainer): (android.nfc.Tag) -> Unit =
        Libre2Wiring.gen2ReadHook(container)

    /** Sensor wear countdown for the dashboard (research only). */
    fun sensorWear(container: AppContainer): kotlinx.coroutines.flow.Flow<org.universalcgm.core.model.SensorWear?> =
        driver(container).streamStatus.map { s ->
            s.sensorMinute?.let { org.universalcgm.core.model.SensorWear(Libre2BleDriver.WEAR_LIMIT_MINUTES - it.toLong()) }
        }

    /** A meter value still waiting for a sensor frame to pair with (see [addMeterCalibration]). */
    private var pendingCalibration: kotlinx.coroutines.Job? = null

    /**
     * Every newly saved finger-stick reading is offered as a calibration pair (owner request
     * 2026-11-26: "любое значение с глюкометра считать калибровкой"), bound to the
     * sensor's raw at that moment — but only when [CalibrationGate] accepts it (owner
     * request 2026-12-04): a fresh frame (≤ 3 min), a stable level (|rate| ≤ 1 mg/dL/min
     * over 15 min) and not a repeated entry. Half of the earlier pairs were taken on a
     * fast rise or mid drop-out and dragged the line 20–50 mg/dL off. A rejected value
     * stays a meter reading; the rejection and its reason are logged for the report.
     *
     * Without a fresh frame the value waits for the next one (stream packet or NFC scan)
     * for up to [PENDING_CALIBRATION_MIN] minutes — longer and the raw no longer matches
     * the finger-stick; a newer meter value replaces a waiting one.
     */
    fun addMeterCalibration(container: AppContainer, meterMgDl: Double) {
        val driver = driver(container)
        pendingCalibration?.cancel()
        if (!driver.provisioned) {
            logCalibration(container, "ble.calibration_skipped", meterMgDl, "not_provisioned")
            return
        }
        val now = container.clock.instant()
        val status = driver.streamStatus.value
        val lastFrame = status.lastFrameAt
        if (status.currentRawAdc != null && lastFrame != null &&
            java.time.Duration.between(lastFrame, now) <= CalibrationGate.MAX_FRAME_AGE
        ) {
            calibrateIfAccepted(container, driver, meterMgDl, now)
            return
        }
        logCalibration(container, "ble.calibration_pending", meterMgDl, "no_fresh_frame")
        pendingCalibration = container.appScope.launch {
            val next = kotlinx.coroutines.withTimeoutOrNull(PENDING_CALIBRATION_MIN * 60_000L) {
                driver.streamStatus.first { s -> s.currentRawAdc != null && s.lastFrameAt?.isAfter(now) == true }
            }
            if (next != null) {
                calibrateIfAccepted(container, driver, meterMgDl, next.lastFrameAt ?: now)
            } else {
                logCalibration(container, "ble.calibration_expired", meterMgDl, "no_frame_in_${PENDING_CALIBRATION_MIN}_min")
                notifyNotCalibrated(container, R.string.ble_calibration_rejected_stale)
            }
        }
    }

    private fun calibrateIfAccepted(container: AppContainer, driver: Libre2BleDriver, meterMgDl: Double, at: java.time.Instant) {
        when (val verdict = driver.checkCalibration(meterMgDl, at)) {
            CalibrationGate.Verdict.Accept -> {
                val s = driver.streamStatus.value
                val raw = s.currentRawAdc ?: return
                driver.addCalibrationPair(rawAdc = raw, meterMgDl = meterMgDl, sensorMinute = s.sensorMinute)
            }
            is CalibrationGate.Verdict.Reject -> {
                logCalibration(container, "ble.calibration_rejected", meterMgDl, verdict.reason, verdict.rateMgDlPerMin)
                notifyNotCalibrated(container, rejectionMessage(verdict.reason))
            }
        }
    }

    private fun rejectionMessage(reason: String): Int = when (reason) {
        CalibrationGate.UNSTABLE -> R.string.ble_calibration_rejected_unstable
        CalibrationGate.DUPLICATE -> R.string.ble_calibration_rejected_duplicate
        CalibrationGate.STALE_FRAME -> R.string.ble_calibration_rejected_stale
        else -> R.string.ble_calibration_rejected_not_enough_data
    }

    /** Tells the owner the saved meter value did not calibrate, and why (owner request 2026-12-04). */
    private fun notifyNotCalibrated(container: AppContainer, message: Int) {
        android.widget.Toast.makeText(container.appContext, message, android.widget.Toast.LENGTH_LONG).show()
    }

    private const val PENDING_CALIBRATION_MIN = 5L

    private fun logCalibration(
        container: AppContainer,
        code: String,
        meterMgDl: Double,
        reason: String,
        rateMgDlPerMin: Double? = null,
    ) {
        container.diagnosticLog.record(
            org.universalcgm.core.model.DiagnosticEvent(
                at = container.clock.instant(),
                category = org.universalcgm.core.model.DiagnosticCategory.BLE,
                severity = if (code.endsWith("pending")) org.universalcgm.core.model.DiagnosticSeverity.INFO
                else org.universalcgm.core.model.DiagnosticSeverity.WARNING,
                code = code,
                details = buildMap {
                    put("meter_mgdl", meterMgDl.toInt().toString())
                    put("reason", reason)
                    rateMgDlPerMin?.let { put("rate_mgdl_min", "%.1f".format(java.util.Locale.ROOT, it)) }
                },
            ),
        )
    }

    /** Research-only «Сканировать датчик» card for the dashboard (owner request 2026-11-26). */
    @Composable
    fun DashboardScanCard(container: AppContainer, modifier: Modifier = Modifier) {
        org.universalcgm.sensorlab.DashboardScanCard(
            container,
            modifier.then(Modifier.fillMaxWidth().fillMaxHeight()),
        )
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
}
