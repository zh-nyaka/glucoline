package org.universalcgm.sensorlab

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.map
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
