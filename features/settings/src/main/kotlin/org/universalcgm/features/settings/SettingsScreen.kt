package org.universalcgm.features.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.ui.ScreenScaffold
import kotlinx.coroutines.launch
import org.universalcgm.core.ui.FirstTimeHint
import org.universalcgm.core.ui.PageTabs

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    appVersion: String,
    /** Research builds add the Libre 2 block (receive mode, calibration, alarms) on the
     *  «Диабет» tab — owner redesign 2026-11-26. */
    researchDiabetes: @Composable () -> Unit = {},
    /** Research builds add the phone-setup checklist on the «Телефон» tab. */
    researchPhone: @Composable () -> Unit = {},
    /** The insulin defaults picker (owner feature 2026-11-26). */
    insulinSelection: org.universalcgm.core.database.InsulinSelectionStore? = null,
    /** In-app language: ru / en (owner request 2026-11-26); null = no switcher. */
    languageStore: org.universalcgm.core.database.LanguageStore? = null,
    /** The devices list + diagnostics, hosted on the «Устройства» tab (owner 2026-11-26). */
    devicesContent: @Composable () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val context = LocalContext.current
    var confirmDelete by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(viewModel) {
        viewModel.messages.collect { m ->
            val text = when (m) {
                is SettingsMessage.Exported -> context.getString(R.string.export_done, m.count)
                is SettingsMessage.RecordsExported -> context.getString(R.string.export_records_done, m.count)
                is SettingsMessage.Imported -> context.getString(R.string.import_done, m.count)
                is SettingsMessage.Shared -> context.getString(R.string.export_share_done, m.glucose, m.records, m.forecasts)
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
    val recordsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        uri?.let { viewModel.exportRecords(it.toString()) }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { viewModel.import(it.toString()) }
    }

    // Owner request 2026-11-30: four tabs, each about ONE thing — diabetes (units, target,
    // insulins), the chart (how it looks), the phone (language, export, privacy) and devices.
    var settingsTab by rememberSaveable { mutableStateOf(0) }

    ScreenScaffold(title = stringResource(R.string.settings_title), snackbarHostState = snackbar) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            PageTabs(
                listOf(
                    stringResource(R.string.settings_tab_diabetes),
                    stringResource(R.string.settings_tab_chart),
                    stringResource(R.string.settings_tab_phone),
                    stringResource(R.string.settings_tab_devices),
                ),
                selected = settingsTab,
                onSelect = { settingsTab = it },
            )
            when (settingsTab) {
                // Diabetes: units, target range, insulins, Libre 2 (research).
                0 -> Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    FirstTimeHint("settings", stringResource(R.string.settings_hint))
                    Section(stringResource(R.string.units_title))
                    Column(Modifier.selectableGroup()) {
                        RadioRow(stringResource(R.string.units_mmol), state.settings.unit == GlucoseUnit.MMOL_L) { viewModel.setUnit(GlucoseUnit.MMOL_L) }
                        RadioRow(stringResource(R.string.units_mg), state.settings.unit == GlucoseUnit.MG_DL) { viewModel.setUnit(GlucoseUnit.MG_DL) }
                    }
                    HorizontalDivider()

                    TargetRangeSection(state, viewModel)
                    HorizontalDivider()

                    if (insulinSelection != null) {
                        InsulinSection(insulinSelection)
                        HorizontalDivider()
                    }

                    researchDiabetes()
                }
                // Chart: how the Home chart looks, plus what its colors mean.
                1 -> Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ColorLegendSection()
                    HorizontalDivider()

                    ChartHeightSection(state, viewModel)
                    HorizontalDivider()

                    ChartTopSection(state, viewModel)
                    HorizontalDivider()

                    if (insulinSelection != null) {
                        Section(stringResource(R.string.chart_curves_title))
                        MergeChartsSwitch(insulinSelection)
                    }
                }
                // Phone: permissions + system settings.
                2 -> Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    researchPhone()
                    HorizontalDivider()

                    if (languageStore != null) {
                        LanguageSection(languageStore)
                        HorizontalDivider()
                    }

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
                    ExportSection(
                        state,
                        viewModel,
                        onExport = { exportLauncher.launch(viewModel.suggestedFileName()) },
                        onExportRecords = { recordsLauncher.launch(viewModel.suggestedRecordsFileName()) },
                    )
                    // Owner request 2026-12-15: «импортировать данные, которые выгружали ранее».
                    OutlinedButton(onClick = {
                        importLauncher.launch(arrayOf("text/csv", "text/comma-separated-values", "application/csv"))
                    }, modifier = Modifier.padding(top = 8.dp)) {
                        Text(stringResource(R.string.import_button))
                    }
                    HorizontalDivider()

                    Section(stringResource(R.string.privacy_title))
                    Text(stringResource(R.string.privacy_body), style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton(onClick = viewModel::rotatePseudonyms) { Text(stringResource(R.string.privacy_rotate)) }
                    OutlinedButton(onClick = { confirmDelete = true }, enabled = state.totalCount > 0) {
                        Text(stringResource(R.string.privacy_delete_all))
                    }
                    HorizontalDivider()

                    Section(stringResource(R.string.hints_title))
                    val hintsContext = LocalContext.current
                    OutlinedButton(onClick = {
                        org.universalcgm.core.ui.FirstTimeHints.resetAll(hintsContext)
                        scope.launch { snackbar.showSnackbar(hintsContext.getString(R.string.hints_reset_done)) }
                    }) { Text(stringResource(R.string.hints_reset)) }
                    HorizontalDivider()

                    Section(stringResource(R.string.about_title))
                    Text(stringResource(R.string.about_version, appVersion), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.about_guide), style = MaterialTheme.typography.bodySmall)
                }
                // Devices: the former bottom-nav tab content.
                else -> devicesContent()
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.privacy_delete_title)) },
            text = { Text(stringResource(R.string.privacy_delete_body, state.totalCount)) },
            confirmButton = {
                // 2026-12-10: destructive button in red, like the journal deletions.
                TextButton(
                    onClick = {
                        viewModel.deleteAll()
                        confirmDelete = false
                    },
                    colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
