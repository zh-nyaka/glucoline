package org.universalcgm.features.sensorlab
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import org.universalcgm.core.model.DiagnosticEvent
import org.universalcgm.core.ui.StatusCard
import org.universalcgm.core.ui.StatusKind
import org.universalcgm.core.ui.TimeFormat
import org.universalcgm.drivers.libre2.NfcDiscoveryState
import org.universalcgm.drivers.libre2.PatchInfoResult
import org.universalcgm.drivers.libre2.SensorRegion
import org.universalcgm.drivers.libre2.TagClassifier
import org.universalcgm.features.sensorlab.ble.BleScanState
import org.universalcgm.features.sensorlab.ble.SanitizedBleDevice

/**
 * The SensorLab cards: NFC discovery, BLE scan results and the device rows.
 */
@Composable
internal fun NfcCard(
    state: NfcDiscoveryState,
    patchInfoSupported: Boolean,
    readPatchInfo: Boolean,
    onReadPatchInfoChange: (Boolean) -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onSettings: () -> Unit,
) {
    val (kind, message) = when (state) {
        NfcDiscoveryState.NoHardware -> StatusKind.UNAVAILABLE to stringResource(R.string.nfc_no_hardware)
        NfcDiscoveryState.Disabled -> StatusKind.WARNING to stringResource(R.string.nfc_disabled)
        NfcDiscoveryState.Idle -> StatusKind.INFO to stringResource(R.string.nfc_idle)
        is NfcDiscoveryState.Waiting -> StatusKind.INFO to stringResource(R.string.nfc_waiting)
        NfcDiscoveryState.TimedOut -> StatusKind.WARNING to stringResource(R.string.nfc_timed_out)
        is NfcDiscoveryState.Failed -> StatusKind.ERROR to stringResource(R.string.nfc_failed, state.kind)
        is NfcDiscoveryState.Detected -> StatusKind.OK to stringResource(R.string.nfc_detected, TimeFormat.time(state.at))
    }
    StatusCard(title = stringResource(R.string.nfc_title), kind = kind, message = message) {
        if (state is NfcDiscoveryState.Detected) TagDetails(state)
        val canArm = state !is NfcDiscoveryState.NoHardware && state !is NfcDiscoveryState.Disabled &&
            state !is NfcDiscoveryState.Waiting
        if (patchInfoSupported && canArm) {
            Row(
                Modifier.fillMaxWidth().toggleable(readPatchInfo, role = Role.Checkbox, onValueChange = onReadPatchInfoChange),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = readPatchInfo, onCheckedChange = null)
                Text(stringResource(R.string.nfc_read_patch_info), style = MaterialTheme.typography.bodyMedium)
            }
            Text(stringResource(R.string.nfc_read_patch_info_note), style = MaterialTheme.typography.bodySmall)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when (state) {
                NfcDiscoveryState.NoHardware -> Unit
                NfcDiscoveryState.Disabled -> OutlinedButton(onClick = onSettings) { Text(stringResource(R.string.nfc_settings_button)) }
                is NfcDiscoveryState.Waiting -> Button(onClick = onStop) { Text(stringResource(R.string.nfc_stop_button)) }
                else -> Button(onClick = onStart) { Text(stringResource(R.string.nfc_wait_button)) }
            }
        }
        if (state !is NfcDiscoveryState.NoHardware) {
            Text(stringResource(R.string.nfc_official_app_note), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun TagDetails(state: NfcDiscoveryState.Detected) {
    val s = state.snapshot
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(tagCompatibilityLabel(state.compatibility), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.nfc_techs, s.techs.joinToString(", ")), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.nfc_id_length, s.idLength), style = MaterialTheme.typography.bodySmall)
        s.manufacturerCode?.let {
            val ti = if (it == TagClassifier.MANUFACTURER_TI) stringResource(R.string.nfc_manufacturer_ti) else ""
            Text(stringResource(R.string.nfc_manufacturer, it, ti), style = MaterialTheme.typography.bodySmall)
        }
        s.dsfId?.let { Text(stringResource(R.string.nfc_dsfid, it), style = MaterialTheme.typography.bodySmall) }
        Text(stringResource(R.string.nfc_pseudonym, s.pseudonym), style = MaterialTheme.typography.bodySmall)
        state.patchInfo?.let { PatchInfoDetails(it) }
    }
}

@Composable
internal fun PatchInfoDetails(result: PatchInfoResult) {
    HorizontalDivider(Modifier.padding(vertical = 4.dp))
    Text(stringResource(R.string.pi_title), style = MaterialTheme.typography.labelLarge)
    when (result) {
        is PatchInfoResult.Failed -> Text(stringResource(R.string.pi_failed, result.kind), style = MaterialTheme.typography.bodySmall)
        is PatchInfoResult.Unexpected -> Text(
            stringResource(R.string.pi_unexpected, result.length, result.errorFlag.toString()),
            style = MaterialTheme.typography.bodySmall,
        )
        is PatchInfoResult.Ok -> {
            val i = result.info
            Text(stringResource(R.string.pi_code, i.productCodeHex, i.unitBytesHex), style = MaterialTheme.typography.bodySmall)
            Text(
                stringResource(R.string.pi_product, i.knownProduct ?: stringResource(R.string.pi_product_unknown)),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(stringResource(R.string.pi_family, i.family.name, i.generation), style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.pi_region, regionLabel(i.region)), style = MaterialTheme.typography.bodySmall)
            Text(
                stringResource(
                    when (i.securityGeneration) {
                        2 -> R.string.pi_security_gen2
                        1 -> R.string.pi_security_gen1
                        0 -> R.string.pi_security_gen0
                        else -> R.string.pi_security_unknown
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
internal fun regionLabel(r: SensorRegion): String = stringResource(
    when (r) {
        SensorRegion.EUROPE -> R.string.pi_region_eu
        SensorRegion.USA -> R.string.pi_region_us
        SensorRegion.AUSTRALIA_CANADA -> R.string.pi_region_au
        SensorRegion.REST_OF_WORLD -> R.string.pi_region_row
        SensorRegion.UNKNOWN -> R.string.pi_region_unknown
    },
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BleCard(
    state: BleScanState,
    devices: List<SanitizedBleDevice>,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRequestPermissions: (List<String>) -> Unit,
    onAppSettings: () -> Unit,
    onBluetoothSettings: () -> Unit,
    onLocationSettings: () -> Unit,
) {
    val (kind, message) = when (state) {
        BleScanState.Unsupported -> StatusKind.UNAVAILABLE to stringResource(R.string.ble_unsupported)
        is BleScanState.PermissionRequired -> StatusKind.WARNING to stringResource(R.string.ble_permission)
        BleScanState.BluetoothOff -> StatusKind.WARNING to stringResource(R.string.ble_off)
        BleScanState.LocationServicesOff -> StatusKind.WARNING to stringResource(R.string.ble_location_off)
        BleScanState.Ready -> StatusKind.INFO to stringResource(R.string.ble_ready)
        is BleScanState.Scanning -> StatusKind.INFO to stringResource(R.string.ble_scanning, devices.size)
        is BleScanState.Throttled -> StatusKind.WARNING to stringResource(R.string.ble_throttled, state.retryAfterSeconds.toInt())
        is BleScanState.Completed -> StatusKind.OK to stringResource(
            if (state.stoppedByUser) R.string.ble_completed_user else R.string.ble_completed,
            state.deviceCount,
        )
        is BleScanState.Failed -> StatusKind.ERROR to stringResource(R.string.ble_failed, state.code)
    }
    StatusCard(title = stringResource(R.string.ble_title), kind = kind, message = message) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when (state) {
                BleScanState.Unsupported -> Unit
                is BleScanState.PermissionRequired -> {
                    Button(onClick = { onRequestPermissions(state.permissions) }) { Text(stringResource(R.string.ble_grant_button)) }
                    OutlinedButton(onClick = onAppSettings) { Text(stringResource(R.string.ble_app_settings_button)) }
                }
                BleScanState.BluetoothOff -> OutlinedButton(onClick = onBluetoothSettings) { Text(stringResource(R.string.ble_settings_button)) }
                BleScanState.LocationServicesOff -> OutlinedButton(onClick = onLocationSettings) {
                    Text(stringResource(R.string.ble_location_settings_button))
                }
                is BleScanState.Scanning -> Button(onClick = onStop) { Text(stringResource(R.string.ble_stop_button)) }
                else -> Button(onClick = onStart) { Text(stringResource(R.string.ble_scan_button)) }
            }
        }
        Text(stringResource(R.string.ble_note), style = MaterialTheme.typography.bodySmall)
        devices.forEach { DeviceRow(it) }
    }
}

@Composable
internal fun DeviceRow(d: SanitizedBleDevice) {
    val name = d.displayName ?: stringResource(if (d.hadName) R.string.ble_device_name_hidden else R.string.ble_device_no_name)
    val none = stringResource(R.string.ble_none)
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        HorizontalDivider()
        Text(stringResource(R.string.ble_device_line, name, d.rssi, d.pseudonym), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.ble_device_services, d.services.joinToString().ifEmpty { none }), style = MaterialTheme.typography.bodySmall)
        Text(
            stringResource(R.string.ble_device_manufacturers, d.manufacturerIds.joinToString().ifEmpty { none }),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
internal fun EventRow(e: DiagnosticEvent) {
    Column(Modifier.fillMaxWidth()) {
        Text(
            "${TimeFormat.time(e.at)} · ${severityLabel(e.severity)} · ${eventLabel(e.code)}",
            style = MaterialTheme.typography.bodyMedium,
        )
        if (e.details.isNotEmpty()) {
            Text(
                e.details.toSortedMap().entries.joinToString("  ") { "${it.key}=${it.value}" },
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}

internal fun Context.openSettings(action: String, data: Uri? = null) {
    try {
        startActivity(Intent(action).apply { data?.let { setData(it) } })
    } catch (_: ActivityNotFoundException) {
        startActivity(Intent(Settings.ACTION_SETTINGS))
    }
}
