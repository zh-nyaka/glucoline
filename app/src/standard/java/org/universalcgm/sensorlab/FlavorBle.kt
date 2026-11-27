package org.universalcgm.sensorlab

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import org.universalcgm.drivers.api.SensorDriver
import org.universalcgm.features.sensorlab.SensorLabViewModel

/**
 * Standard build: no Stage B. The Libre 2 BLE module is not on the classpath at all, no
 * research drivers are registered and SensorLab shows no BLE section.
 */
object FlavorBle {
    fun init(app: android.app.Application) {}

    fun extraDrivers(container: AppContainer): List<SensorDriver> = emptyList()

    fun gen2EnableHook(container: AppContainer): ((android.nfc.Tag) -> Unit)? = null

    fun gen2ReadHook(container: AppContainer): ((android.nfc.Tag) -> Unit)? = null

    fun sensorWear(container: AppContainer): kotlinx.coroutines.flow.Flow<org.universalcgm.core.model.SensorWear?> = kotlinx.coroutines.flow.flowOf(null)

    /** Research builds add a scan card to the dashboard; the standard build shows nothing. */
    @Composable
    fun DashboardScanCard(container: AppContainer, modifier: Modifier = Modifier) {
    }

    /** Standard build: no CGM, so meter readings never calibrate anything. */
    fun addMeterCalibration(container: AppContainer, meterMgDl: Double) {
    }

    /** Research builds add controls under the dashboard cards; the standard build shows nothing. */
    @Composable
    fun DashboardExtra(container: AppContainer) {
    }

    /** Research builds add the Libre 2 block to Настройки; the standard build shows nothing. */
    @Composable
    fun SettingsSectionDiabetes(container: AppContainer) {
    }

    /** Ottai research NFC lifecycle hooks; the standard build has no second NFC consumer. */
    fun onNfcResume(activity: android.app.Activity) {}

    fun onNfcPause(activity: android.app.Activity) {}

    /** Research builds add the phone checklist; the standard build shows nothing. */
    @Composable
    fun SettingsSectionPhone() {
    }
}
