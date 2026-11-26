package org.universalcgm.features.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.universalcgm.core.export.CsvDialect
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.ui.ScreenScaffold
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    appVersion: String,
    /** Research builds add the Libre 2 block (receive mode, calibration, alarms, phone
     *  setup) here — owner redesign 2026-11-26. */
    researchContent: @Composable () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    var confirmDelete by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(viewModel) {
        viewModel.messages.collect { m ->
            val text = when (m) {
                is SettingsMessage.Exported -> context.getString(R.string.export_done, m.count)
                SettingsMessage.ExportFailed -> context.getString(R.string.export_failed)
                SettingsMessage.PseudonymsRotated -> context.getString(R.string.privacy_rotated)
                SettingsMessage.AllDeleted -> context.getString(R.string.privacy_deleted)
            }
            snackbar.showSnackbar(text)
        }
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        uri?.let { viewModel.export(it.toString()) }
    }

    ScreenScaffold(title = stringResource(R.string.settings_title), snackbarHostState = snackbar) { padding ->
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            researchContent()
            HorizontalDivider()

            Section(stringResource(R.string.units_title))
            Column(Modifier.selectableGroup()) {
                RadioRow(stringResource(R.string.units_mmol), state.settings.unit == GlucoseUnit.MMOL_L) { viewModel.setUnit(GlucoseUnit.MMOL_L) }
                RadioRow(stringResource(R.string.units_mg), state.settings.unit == GlucoseUnit.MG_DL) { viewModel.setUnit(GlucoseUnit.MG_DL) }
            }
            HorizontalDivider()

            Section(stringResource(R.string.demo_title))
            Row(
                Modifier.fillMaxWidth().toggleable(
                    value = state.settings.demoMode,
                    role = Role.Switch,
                    onValueChange = viewModel::setDemoMode,
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.demo_body), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Switch(checked = state.settings.demoMode, onCheckedChange = null, modifier = Modifier.padding(start = 12.dp))
            }
            HorizontalDivider()

            Section(stringResource(R.string.export_title))
            ExportSection(state, viewModel) { exportLauncher.launch(viewModel.suggestedFileName()) }
            HorizontalDivider()

            Section(stringResource(R.string.privacy_title))
            Text(stringResource(R.string.privacy_body), style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = viewModel::rotatePseudonyms) { Text(stringResource(R.string.privacy_rotate)) }
            OutlinedButton(onClick = { confirmDelete = true }, enabled = state.totalCount > 0) {
                Text(stringResource(R.string.privacy_delete_all))
            }
            HorizontalDivider()

            Section(stringResource(R.string.about_title))
            Text(stringResource(R.string.about_version, appVersion), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.about_guide), style = MaterialTheme.typography.bodySmall)
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.privacy_delete_title)) },
            text = { Text(stringResource(R.string.privacy_delete_body, state.totalCount)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteAll()
                    confirmDelete = false
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExportSection(state: SettingsUiState, viewModel: SettingsViewModel, onExport: () -> Unit) {
    val fmt = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DateButton(stringResource(R.string.export_from, state.range.from.format(fmt)), state.range.from) { viewModel.setRange(from = it) }
        DateButton(stringResource(R.string.export_to, state.range.to.format(fmt)), state.range.to) { viewModel.setRange(to = it) }
    }
    Column(Modifier.selectableGroup()) {
        RadioRow(stringResource(R.string.export_dialect_standard), state.dialect == CsvDialect.STANDARD) { viewModel.setDialect(CsvDialect.STANDARD) }
        RadioRow(stringResource(R.string.export_dialect_excel_ru), state.dialect == CsvDialect.EXCEL_RU) { viewModel.setDialect(CsvDialect.EXCEL_RU) }
    }
    when {
        !state.range.isValid -> Text(stringResource(R.string.export_range_invalid), color = MaterialTheme.colorScheme.error)
        state.rangeCount == 0 -> Text(stringResource(R.string.export_empty), style = MaterialTheme.typography.bodyMedium)
        else -> Text(stringResource(R.string.export_count, state.rangeCount), style = MaterialTheme.typography.bodyMedium)
    }
    Button(onClick = onExport, enabled = state.range.isValid && state.rangeCount > 0) { Text(stringResource(R.string.export_button)) }
    Text(stringResource(R.string.export_note), style = MaterialTheme.typography.bodySmall)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateButton(label: String, date: LocalDate, onPicked: (LocalDate) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }) { Text(label) }
    if (open) {
        val picker = rememberDatePickerState(initialSelectedDateMillis = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { open = false },
            confirmButton = {
                TextButton(onClick = {
                    picker.selectedDateMillis?.let { onPicked(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                    open = false
                }) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.cancel)) } },
        ) { DatePicker(picker) }
    }
}

@Composable
private fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
}

@Composable
private fun RadioRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, onClick = onClick, role = Role.RadioButton).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 12.dp))
    }
}
