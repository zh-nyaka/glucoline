package org.universalcgm.features.sensorlab

import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle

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
