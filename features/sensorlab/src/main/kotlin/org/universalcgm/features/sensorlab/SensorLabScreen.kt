package org.universalcgm.features.sensorlab

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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

/** Newest events rendered directly in the hosting list; the full log lives in the report. */
private const val VISIBLE_EVENT_LIMIT = 50

/**
 * Passive sensor diagnostics: NFC/BLE discovery cards, the redacted event log and the
 * exportable diagnostic report. Formerly the SensorLab tab; since 2026-11-26 hosted by the
 * Устройства tab (owner redesign), with the Libre 2 daily controls living in Настройки and
 * the scan flow on Главная.
 */
@Composable
fun SensorDiagnostics(viewModel: SensorLabViewModel, modifier: Modifier = Modifier) {
    val nfc by viewModel.nfcState.collectAsStateWithLifecycle()
    val ble by viewModel.bleState.collectAsStateWithLifecycle()
    val devices by viewModel.bleDevices.collectAsStateWithLifecycle()
    val events by viewModel.events.collectAsStateWithLifecycle()
    val report by viewModel.report.collectAsStateWithLifecycle()
    val readPatchInfo by viewModel.readPatchInfo.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refresh() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { viewModel.onBackground() }

    // Report feedback («скопировано»/«сохранено») shown inside the report dialog — the
    // report flow is essential (owner 2026-11-26: "формирование отчетов нужно").
    val copied = stringResource(R.string.report_copied)
    val saved = stringResource(R.string.report_saved)
    val failed = stringResource(R.string.report_save_failed)
    var reportMessage by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(viewModel) {
        viewModel.messages.collect {
            reportMessage = when (it) {
                SensorLabMessage.REPORT_COPIED -> copied
                SensorLabMessage.REPORT_SAVED -> saved
                SensorLabMessage.REPORT_SAVE_FAILED -> failed
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        viewModel.onPermissionsResult(it)
    }
    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        uri?.let { viewModel.saveReport(it.toString()) }
    }

    // Hosted inside the Devices tab's LazyColumn: a plain Column, no nested lazy list
    // (the newest events render directly; the full log always lives in the report).
    Column(modifier, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        NfcCard(
            state = nfc,
            patchInfoSupported = viewModel.patchInfoSupported,
            readPatchInfo = readPatchInfo,
            onReadPatchInfoChange = viewModel::setReadPatchInfo,
            onStart = viewModel::startNfc,
            onStop = viewModel::stopNfc,
            onSettings = { context.openSettings(Settings.ACTION_NFC_SETTINGS) },
        )
        BleCard(
            state = ble,
            devices = devices,
            onStart = viewModel::startBle,
            onStop = viewModel::stopBle,
            onRequestPermissions = { permissionLauncher.launch(it.toTypedArray()) },
            onAppSettings = {
                context.openSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
            },
            onBluetoothSettings = { context.openSettings(Settings.ACTION_BLUETOOTH_SETTINGS) },
            onLocationSettings = { context.openSettings(Settings.ACTION_LOCATION_SOURCE_SETTINGS) },
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.log_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            TextButton(onClick = viewModel::openReport) { Text(stringResource(R.string.log_report_button)) }
            TextButton(onClick = viewModel::clearLog, enabled = events.isNotEmpty()) {
                Text(stringResource(R.string.log_clear_button))
            }
        }
        if (events.isEmpty()) {
            Text(stringResource(R.string.log_empty), style = MaterialTheme.typography.bodyMedium)
        } else {
            events.asReversed().take(VISIBLE_EVENT_LIMIT).forEach { EventRow(it) }
            if (events.size > VISIBLE_EVENT_LIMIT) {
                Text(
                    stringResource(R.string.log_more, events.size - VISIBLE_EVENT_LIMIT),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }

    report?.let { r ->
        val clipboard = LocalClipboardManager.current
        AlertDialog(
            onDismissRequest = viewModel::closeReport,
            title = { Text(stringResource(R.string.report_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    reportMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    Text(stringResource(R.string.report_privacy_note), style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = r.includePseudonyms, onCheckedChange = viewModel::setIncludePseudonyms)
                        Text(stringResource(R.string.report_include_pseudonyms), style = MaterialTheme.typography.bodySmall)
                    }
                    SelectionContainer {
                        Text(
                            r.text,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()),
                        )
                    }
                }
            },
            confirmButton = {
                Row {
                    TextButton(onClick = {
                        clipboard.setText(AnnotatedString(r.text))
                        viewModel.onReportCopied()
                    }) { Text(stringResource(R.string.report_copy)) }
                    TextButton(onClick = { saveLauncher.launch("diagnostics-universal-cgm.txt") }) {
                        Text(stringResource(R.string.report_save))
                    }
                }
            },
            dismissButton = { TextButton(onClick = viewModel::closeReport) { Text(stringResource(R.string.report_close)) } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NfcCard(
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
private fun TagDetails(state: NfcDiscoveryState.Detected) {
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
private fun PatchInfoDetails(result: PatchInfoResult) {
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
private fun regionLabel(r: SensorRegion): String = stringResource(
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
private fun BleCard(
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
private fun DeviceRow(d: SanitizedBleDevice) {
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
private fun EventRow(e: DiagnosticEvent) {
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

private fun Context.openSettings(action: String, data: Uri? = null) {
    try {
        startActivity(Intent(action).apply { data?.let { setData(it) } })
    } catch (_: ActivityNotFoundException) {
        startActivity(Intent(Settings.ACTION_SETTINGS))
    }
}
