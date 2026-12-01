package org.universalcgm.sensorlab

import androidx.compose.ui.text.style.TextOverflow
import android.app.Activity
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.ui.unitLabel
import org.universalcgm.drivers.libre2ble.Libre2BleDriver
import org.universalcgm.core.model.parseDecimal

/**
 * The «Тревоги» block of the Libre 2 settings (owner redesign 2026-11-26): thresholds,
 * per-kind melodies, the real-path test button and the signal-loss toggle. Only controls;
 * the ringing itself is [GlucoseAlarmNotifications]/[AlarmRinger].
 */

/** Threshold alarms: enable, limits, melody, test signal. */
@Composable
internal fun AlarmSection(driver: Libre2BleDriver, unit: GlucoseUnit) {
    AlarmSettingsHeading(stringResource(R.string.ble_alarm_settings_title))
    val context = LocalContext.current
    val prefs = remember(context) { ResearchPrefs.prefs(context) }
    val unitName = unitLabel(unit)
    val initial = remember(context) { prefs.readAlarmConfig() }
    var enabled by remember(context) { mutableStateOf(initial.enabled) }
    var lowText by remember(context) { mutableStateOf(formatBound(initial.lowMgDl ?: 70.0, unit)) }
    var highText by remember(context) { mutableStateOf(formatBound(initial.highMgDl ?: 180.0, unit)) }
    var error by remember { mutableStateOf(false) }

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
                prefs.edit().putString(ResearchPrefs.alarmSoundKey(suffix), uri?.toString() ?: "none").apply()
                NotificationChannels.create(context)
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
            label = { Text(stringResource(R.string.ble_alarm_low_threshold, unitName), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            isError = error,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        OutlinedTextField(
            value = highText,
            onValueChange = { highText = it; error = false },
            label = { Text(stringResource(R.string.ble_alarm_high_threshold, unitName), maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
        OutlinedButton(onClick = { GlucoseAlarmNotifications.postTestAlarm(context) }) {
            Text(stringResource(R.string.ble_alarm_test_button))
        }
    }
    // Melodies: one row per alarm kind.
    listOf(
        "low" to R.string.ble_alarm_low_title,
        "high" to R.string.ble_alarm_high_title,
        "loss" to R.string.ble_alarm_loss_title,
    ).forEach { (suffix, titleRes) ->
        val current = prefs.getString(ResearchPrefs.alarmSoundKey(suffix), null)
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
        mutableStateOf(prefs.getBoolean(ResearchPrefs.KEY_ALARM_SIGNAL_LOSS, false))
    }
    Row(
        Modifier.fillMaxWidth().toggleable(
            value = signalLossEnabled,
            role = androidx.compose.ui.semantics.Role.Checkbox,
            onValueChange = {
                signalLossEnabled = it
                prefs.edit().putBoolean(ResearchPrefs.KEY_ALARM_SIGNAL_LOSS, it).apply()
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
    val low = lowText.parseDecimal() ?: return false
    val high = highText.parseDecimal() ?: return false
    val lowMg = unit.toMgDl(low)
    val highMg = unit.toMgDl(high)
    if (lowMg !in LOW_MIN_MG_DL..LOW_MAX_MG_DL ||
        highMg !in HIGH_MIN_MG_DL..HIGH_MAX_MG_DL ||
        lowMg >= highMg
    ) {
        return false
    }
    prefs.edit()
        .putBoolean(ResearchPrefs.KEY_ALARM_ENABLED, enabled)
        .putFloat(ResearchPrefs.KEY_ALARM_LOW, lowMg.toFloat())
        .putFloat(ResearchPrefs.KEY_ALARM_HIGH, highMg.toFloat())
        .apply()
    driver.setAlarmThresholds(
        if (enabled) lowMg else null,
        if (enabled) highMg else null,
    )
    return true
}

private data class AlarmConfig(val enabled: Boolean, val lowMgDl: Double?, val highMgDl: Double?)

private fun android.content.SharedPreferences.readAlarmConfig(): AlarmConfig {
    val hasLow = contains(ResearchPrefs.KEY_ALARM_LOW)
    return AlarmConfig(
        enabled = getBoolean(ResearchPrefs.KEY_ALARM_ENABLED, false),
        lowMgDl = if (hasLow) getFloat(ResearchPrefs.KEY_ALARM_LOW, 70f).toDouble() else null,
        highMgDl = if (hasLow) getFloat(ResearchPrefs.KEY_ALARM_HIGH, 180f).toDouble() else null,
    )
}

@Composable
private fun AlarmSettingsHeading(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.semantics { heading() },
    )
}
