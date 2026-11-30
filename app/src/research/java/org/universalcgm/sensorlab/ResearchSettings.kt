package org.universalcgm.sensorlab

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.ui.unitLabel
import org.universalcgm.drivers.libre2ble.Libre2BleDriver
import org.universalcgm.drivers.libre2ble.StreamStatus
import org.universalcgm.drivers.libre2ble.RawCalibration

/**
 * The Libre 2 block in Настройки (owner redesign 2026-11-26): everything that used to live
 * in the SensorLab tab — receive mode, calibration pairs, alarms (with a melody picker),
 * the phone-setup checklist and a compact stream status. Only controls and states; no
 * explanatory text (owner request 2026-11-26: "только необходимое").
 */
@Composable
internal fun Libre2SettingsSection(container: AppContainer) {
    val driver = remember(container) { FlavorBle.driver(container) }
    val status by driver.streamStatus.collectAsStateWithLifecycle()
    val appSettings by container.settings.settings.collectAsStateWithLifecycle(initialValue = null)
    val unit = appSettings?.unit ?: GlucoseUnit.MMOL_L

    SettingsHeading(stringResource(R.string.ble_settings_title))
    if (!driver.provisioned) {
        Text(stringResource(R.string.ble_settings_not_connected), style = MaterialTheme.typography.bodyMedium)
    } else {
        StreamStatusLine(status, unit)
        PollSection(driver)
        CalibrationSection(driver, unit)
        AlarmSection(driver, unit)
    }
}

/** The phone-setup checklist — the «Телефон» tab in Настройки (owner request 2026-11-26). */
@Composable
internal fun PhoneSettingsSection() {
    PhoneSetupCard()
}

@Composable
private fun SettingsHeading(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.semantics { heading() },
    )
}

@Composable
private fun StreamStatusLine(status: StreamStatus, unit: GlucoseUnit) {
    Text(
        buildString {
            append(stringResource(R.string.ble_phase, phaseLabel(status.phase, status.phaseDetail)))
            status.currentEstimateMgDl?.let {
                append('\n')
                append(GlucoseFormat.value(it, unit))
                append(' ')
                append(unitLabel(unit))
            }
            status.sensorMinute?.let {
                append('\n')
                append(stringResource(R.string.ble_minute, it))
            }
            append('\n')
            append(stringResource(R.string.ble_frames, status.framesReceived, status.framesDecoded))
        },
        style = MaterialTheme.typography.bodyMedium,
    )
}

/** Reading mode: continuous (every minute) or battery-saving poll. */
@Composable
private fun PollSection(driver: Libre2BleDriver) {
    val context = LocalContext.current
    val prefs = remember(context) { ResearchPrefs.prefs(context) }
    var minutes by remember(context) { mutableStateOf(prefs.getInt(ResearchPrefs.KEY_POLL_MINUTES, 0)) }
    SettingsHeading(stringResource(R.string.ble_poll_title))
    // Owner request 2026-11-26: the chips may take TWO rows instead of clipping.
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (option in listOf(0, 5, 10, 15)) {
            FilterChip(
                selected = minutes == option,
                onClick = {
                    minutes = option
                    prefs.edit().putInt(ResearchPrefs.KEY_POLL_MINUTES, option).apply()
                    driver.setPollIntervalMinutes(option)
                },
                label = {
                    Text(
                        if (option == 0) {
                            stringResource(R.string.ble_poll_continuous)
                        } else {
                            stringResource(R.string.ble_poll_minutes, option)
                        },
                    )
                },
            )
        }
    }
}

/** Stored calibration pairs + reset (pairs are ADDED from the scan screen). */
@Composable
private fun CalibrationSection(driver: Libre2BleDriver, unit: GlucoseUnit) {
    val unitName = unitLabel(unit)
    SettingsHeading(stringResource(R.string.ble_calibration_title))
    Text(stringResource(R.string.ble_calibration_settings_hint), style = MaterialTheme.typography.bodySmall)
    val pairs = driver.calibrationPairs().take(RawCalibration.MAX_PAIRS)
    if (pairs.isEmpty()) {
        Text(stringResource(R.string.ble_calibration_none), style = MaterialTheme.typography.bodySmall)
    } else {
        pairs.forEach { pair ->
            Text(
                stringResource(
                    R.string.ble_calibration_pair_line,
                    pair.rawAdc,
                    GlucoseFormat.value(pair.meterMgDl, unit),
                    unitName,
                    pair.sensorMinute,
                ),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        OutlinedButton(onClick = driver::clearCalibration) {
            Text(stringResource(R.string.ble_calibration_reset))
        }
    }
}
