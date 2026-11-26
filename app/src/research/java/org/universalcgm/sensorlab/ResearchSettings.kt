package org.universalcgm.sensorlab

import android.app.Activity
import android.content.Context
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
private fun StreamStatusLine(status: Libre2BleDriver.StreamStatus, unit: GlucoseUnit) {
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
    val prefs = remember(context) { context.getSharedPreferences(RESEARCH_PREFS, Context.MODE_PRIVATE) }
    var minutes by remember(context) { mutableStateOf(prefs.getInt(KEY_POLL_MINUTES, 0)) }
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
                    prefs.edit().putInt(KEY_POLL_MINUTES, option).apply()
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

/** Threshold alarms: enable, limits, melody, test signal. */
@Composable
private fun AlarmSection(driver: Libre2BleDriver, unit: GlucoseUnit) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences(RESEARCH_PREFS, Context.MODE_PRIVATE) }
    val unitName = unitLabel(unit)
    val initial = remember(context) { prefs.readAlarmConfig() }
    var enabled by remember(context) { mutableStateOf(initial.enabled) }
    var lowText by remember(context) { mutableStateOf(formatBound(initial.lowMgDl ?: 70.0, unit)) }
    var highText by remember(context) { mutableStateOf(formatBound(initial.highMgDl ?: 180.0, unit)) }
    var error by remember { mutableStateOf(false) }

    SettingsHeading(stringResource(R.string.ble_alarm_settings_title))
    // Owner request 2026-11-26: one melody per alarm kind (low / high / signal loss);
    // "Без звука" in the picker = vibration only.
    val melodyLaunchers = listOf("low", "high", "loss").associateWith { suffix ->
        rememberLauncherForActivityResult(
            ActivityResultContracts.StartActivityForResult(),
        ) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                val uri = if (Build.VERSION.SDK_INT >= 33) {
                    result.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    result.data?.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
                }
                // null from the picker = "No sound" → vibration only; store "none".
                prefs.edit().putString("alarm_sound_$suffix", uri?.toString() ?: "none").apply()
                Libre2StreamService.createChannels(context)
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(
            checked = enabled,
            onCheckedChange = {
                enabled = it
                applyAlarmConfig(prefs, driver, enabled, lowText, highText, unit)?.let { ok -> error = !ok }
            },
        )
        Text(stringResource(R.string.ble_alarm_enabled), style = MaterialTheme.typography.bodyMedium)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = lowText,
            onValueChange = { lowText = it; error = false },
            label = { Text(stringResource(R.string.ble_alarm_low_threshold, unitName)) },
            isError = error,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        OutlinedTextField(
            value = highText,
            onValueChange = { highText = it; error = false },
            label = { Text(stringResource(R.string.ble_alarm_high_threshold, unitName)) },
            isError = error,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
    }
    if (error) {
        Text(stringResource(R.string.ble_alarm_invalid, unitName), style = MaterialTheme.typography.bodySmall)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
            val ok = applyAlarmConfig(prefs, driver, enabled, lowText, highText, unit)
            error = !ok
        }) {
            Text(stringResource(R.string.ble_alarm_save_button))
        }
        OutlinedButton(onClick = { Libre2StreamService.postTestAlarm(context) }) {
            Text(stringResource(R.string.ble_alarm_test_button))
        }
    }
    // Melodies: one row per alarm kind.
    listOf(
        "low" to R.string.ble_alarm_low_title,
        "high" to R.string.ble_alarm_high_title,
        "loss" to R.string.ble_alarm_loss_title,
    ).forEach { (suffix, titleRes) ->
        val current = prefs.getString("alarm_sound_$suffix", null)
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(titleRes), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = {
                val existing = when (current) {
                    null, "" -> null
                    "none" -> android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_ALARM)
                    else -> Uri.parse(current)
                }
                melodyLaunchers.getValue(suffix).launch(
                    android.content.Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
                        putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
                        putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, existing)
                    },
                )
            }) {
                Text(stringResource(R.string.ble_alarm_melody))
            }
        }
    }
    // Owner request 2026-11-26: a separate signal-loss alarm toggle.
    var signalLossEnabled by remember(context) {
        mutableStateOf(prefs.getBoolean(Libre2StreamService.KEY_ALARM_SIGNAL_LOSS, false))
    }
    Row(
        Modifier.fillMaxWidth().toggleable(
            value = signalLossEnabled,
            role = androidx.compose.ui.semantics.Role.Checkbox,
            onValueChange = {
                signalLossEnabled = it
                prefs.edit().putBoolean(Libre2StreamService.KEY_ALARM_SIGNAL_LOSS, it).apply()
            },
        ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = signalLossEnabled, onCheckedChange = null)
        Text(stringResource(R.string.ble_alarm_signal_loss), style = MaterialTheme.typography.bodyMedium)
    }
}

/** Bounds in mg/dL; validated in the display unit after conversion. */
private const val LOW_MIN_MG_DL = 40.0
private const val LOW_MAX_MG_DL = 150.0
private const val HIGH_MIN_MG_DL = 120.0
private const val HIGH_MAX_MG_DL = 400.0

private fun formatBound(mgDl: Double, unit: GlucoseUnit): String {
    val display = unit.fromMgDl(mgDl)
    return if (unit == GlucoseUnit.MMOL_L) {
        String.format(java.util.Locale.getDefault(), "%.1f", display)
    } else {
        display.toInt().toString()
    }
}

/** Validates in the display unit, stores and sets in mg/dL; false return = invalid input. */
private fun applyAlarmConfig(
    prefs: android.content.SharedPreferences,
    driver: Libre2BleDriver,
    enabled: Boolean,
    lowText: String,
    highText: String,
    unit: GlucoseUnit,
): Boolean {
    val low = lowText.trim().replace(',', '.').toDoubleOrNull() ?: return false
    val high = highText.trim().replace(',', '.').toDoubleOrNull() ?: return false
    val lowMg = unit.toMgDl(low)
    val highMg = unit.toMgDl(high)
    if (lowMg !in LOW_MIN_MG_DL..LOW_MAX_MG_DL ||
        highMg !in HIGH_MIN_MG_DL..HIGH_MAX_MG_DL ||
        lowMg >= highMg
    ) {
        return false
    }
    prefs.edit()
        .putBoolean(KEY_ALARM_ENABLED, enabled)
        .putFloat(KEY_ALARM_LOW, lowMg.toFloat())
        .putFloat(KEY_ALARM_HIGH, highMg.toFloat())
        .apply()
    driver.setAlarmThresholds(
        if (enabled) lowMg else null,
        if (enabled) highMg else null,
    )
    return true
}

private data class AlarmConfig(val enabled: Boolean, val lowMgDl: Double?, val highMgDl: Double?)

private fun android.content.SharedPreferences.readAlarmConfig(): AlarmConfig {
    val hasLow = contains(KEY_ALARM_LOW)
    return AlarmConfig(
        enabled = getBoolean(KEY_ALARM_ENABLED, false),
        lowMgDl = if (hasLow) getFloat(KEY_ALARM_LOW, 70f).toDouble() else null,
        highMgDl = if (hasLow) getFloat(KEY_ALARM_HIGH, 180f).toDouble() else null,
    )
}

internal const val RESEARCH_PREFS = "libre2_ble_research"
internal const val KEY_POLL_MINUTES = "poll_minutes"
internal const val KEY_ALARM_ENABLED = "alarm_enabled"
internal const val KEY_ALARM_LOW = "alarm_low"
internal const val KEY_ALARM_HIGH = "alarm_high"
internal const val KEY_ALARM_SOUND = "alarm_sound_uri"
internal const val KEY_ALARM_SOUND_APPLIED = "alarm_sound_applied"
