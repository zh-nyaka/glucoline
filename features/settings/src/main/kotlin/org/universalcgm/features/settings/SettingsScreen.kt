package org.universalcgm.features.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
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
import org.universalcgm.core.ui.unitLabel
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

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

    // Owner request 2026-11-26: three tabs — diabetes settings first, phone/system
    // second, devices (moved from the removed bottom-nav tab) third.
    var settingsTab by rememberSaveable { mutableStateOf(0) }

    ScreenScaffold(title = stringResource(R.string.settings_title), snackbarHostState = snackbar) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            TabRow(selectedTabIndex = settingsTab) {
                listOf(
                    R.string.settings_tab_diabetes,
                    R.string.settings_tab_phone,
                    R.string.settings_tab_devices,
                ).forEachIndexed { i, res ->
                    Tab(
                        selected = settingsTab == i,
                        onClick = { settingsTab = i },
                        text = { Text(stringResource(res), maxLines = 1) },
                    )
                }
            }
            when (settingsTab) {
                // Diabetes: units, target range, insulins, Libre 2 (research).
                0 -> Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    researchDiabetes()
                    HorizontalDivider()

                    if (insulinSelection != null) {
                        InsulinSection(insulinSelection)
                        HorizontalDivider()
                    }

                    TargetRangeSection(state, viewModel)
                    HorizontalDivider()

                    ChartHeightSection(state, viewModel)
                    HorizontalDivider()

                    Section(stringResource(R.string.units_title))
                    Column(Modifier.selectableGroup()) {
                        RadioRow(stringResource(R.string.units_mmol), state.settings.unit == GlucoseUnit.MMOL_L) { viewModel.setUnit(GlucoseUnit.MMOL_L) }
                        RadioRow(stringResource(R.string.units_mg), state.settings.unit == GlucoseUnit.MG_DL) { viewModel.setUnit(GlucoseUnit.MG_DL) }
                    }
                }
                // Phone: permissions + system settings.
                1 -> Column(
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

/**
 * The owner's insulin defaults (owner feature 2026-11-26): bolus and basal pickers —
 * the injection dialog on Главная starts from the matching default; plus the
 * "curves on the glucose chart" checkbox. Selections live as Compose state backed by
 * the prefs store, so picking instantly updates the row (bug fix: the rows used to
 * keep showing the stale value — "не получается установить").
 */
@Composable
private fun InsulinSection(selection: org.universalcgm.core.database.InsulinSelectionStore) {
    Section(stringResource(R.string.insulin_title))
    var bolusId by remember { mutableStateOf(selection.bolusId()) }
    var basalId by remember { mutableStateOf(selection.basalId()) }
    var merge by remember { mutableStateOf(selection.mergeCharts()) }
    InsulinPickerRow(
        label = stringResource(R.string.insulin_bolus),
        profileId = bolusId,
        options = org.universalcgm.core.model.InsulinCatalog.bolusOptions(),
        onPick = {
            bolusId = it
            selection.setBolusId(it)
        },
    )
    InsulinPickerRow(
        label = stringResource(R.string.insulin_basal),
        profileId = basalId,
        options = org.universalcgm.core.model.InsulinCatalog.basalOptions(),
        onPick = {
            basalId = it
            selection.setBasalId(it)
        },
    )
    Row(
        Modifier.fillMaxWidth().toggleable(
            value = merge,
            role = Role.Switch,
            onValueChange = {
                merge = it
                selection.setMergeCharts(it)
            },
        ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.insulin_merge_charts), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = merge, onCheckedChange = null, modifier = Modifier.padding(start = 12.dp))
    }
}

@Composable
private fun InsulinPickerRow(
    label: String,
    profileId: String?,
    options: List<org.universalcgm.core.model.InsulinProfile>,
    onPick: (String?) -> Unit,
) {
    val context = LocalContext.current
    // Owner request 2026-11-28: «названия инсулинов — на выбранном языке» — this picker
    // was the only one still showing the Russian names in English mode.
    val english = org.universalcgm.core.database.currentLanguage(context) == "en"
    fun name(profile: org.universalcgm.core.model.InsulinProfile): String =
        if (english) profile.nameEn else profile.name
    val current = profileId?.let { org.universalcgm.core.model.InsulinCatalog.byId(it) }
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = false, onClick = { open = true })
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(
            current?.let { name(it) } ?: stringResource(R.string.insulin_not_selected),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(label) },
            text = {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                ) {
                    options.forEach { profile ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = profileId == profile.id,
                                    role = Role.RadioButton,
                                    onClick = {
                                        onPick(profile.id)
                                        open = false
                                    },
                                )
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = profileId == profile.id, onClick = null)
                            Text(name(profile), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { open = false }) { Text(stringResource(R.string.insulin_dialog_close)) }
            },
        )
    }
}

/**
 * The TIR target band (owner request 2026-11-26): the range-setting moved here from
 * nowhere — previously hardcoded 70–180 in core; now user-configurable in mg/dL,
 * entered in the display unit.
 */
@Composable
private fun TargetRangeSection(state: SettingsUiState, viewModel: SettingsViewModel) {
    val unit = state.settings.unit
    Section(stringResource(R.string.target_range_title))
    var lowText by remember(state.settings.targetLowMgDl) {
        mutableStateOf(formatTarget(state.settings.targetLowMgDl, unit))
    }
    var highText by remember(state.settings.targetHighMgDl) {
        mutableStateOf(formatTarget(state.settings.targetHighMgDl, unit))
    }
    var error by remember { mutableStateOf(false) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = lowText,
            onValueChange = { lowText = it; error = false },
            label = { Text(stringResource(R.string.target_low_label, unitLabel(unit))) },
            isError = error,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        OutlinedTextField(
            value = highText,
            onValueChange = { highText = it; error = false },
            label = { Text(stringResource(R.string.target_high_label, unitLabel(unit))) },
            isError = error,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
    }
    if (error) {
        Text(stringResource(R.string.target_range_invalid), style = MaterialTheme.typography.bodySmall)
    }
    OutlinedButton(onClick = {
        val low = lowText.trim().replace(',', '.').toDoubleOrNull()
        val high = highText.trim().replace(',', '.').toDoubleOrNull()
        if (low == null || high == null) {
            error = true
            return@OutlinedButton
        }
        val lowMg = unit.toMgDl(low)
        val highMg = unit.toMgDl(high)
        if (lowMg !in 40.0..150.0 || highMg !in 120.0..400.0 || lowMg >= highMg) {
            error = true
            return@OutlinedButton
        }
        viewModel.setTargetRange(lowMg, highMg)
    }) {
        Text(stringResource(R.string.target_range_save))
    }
}

/**
 * The glucose chart plot height (owner request 2026-11-28: «в настройках устанавливать
 * высоту графика»): a slider, 120–400 dp in 20 dp steps, saved on release.
 */
@Composable
private fun ChartHeightSection(state: SettingsUiState, viewModel: SettingsViewModel) {
    Section(stringResource(R.string.chart_height_title))
    var height by remember(state.settings.chartHeightDp) {
        mutableStateOf(state.settings.chartHeightDp.toFloat())
    }
    Text(
        stringResource(R.string.chart_height_value, height.toInt()),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Slider(
        value = height,
        onValueChange = { height = it },
        onValueChangeFinished = { viewModel.setChartHeight(height.toInt()) },
        valueRange = 120f..400f,
        steps = 13, // 20 dp steps between 120 and 400
    )
    Text(stringResource(R.string.chart_height_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private fun formatTarget(mgDl: Double, unit: GlucoseUnit): String {
    val display = unit.fromMgDl(mgDl)
    return if (unit == GlucoseUnit.MMOL_L) {
        String.format(java.util.Locale.getDefault(), "%.1f", display)
    } else {
        display.toInt().toString()
    }
}


/**
 * The in-app language switcher (owner request 2026-11-26): Russian / English. The choice
 * is persisted synchronously and the activity is recreated so every string switches
 * immediately.
 */
@Composable
private fun LanguageSection(languageStore: org.universalcgm.core.database.LanguageStore) {
    Section(stringResource(R.string.language_title))
    var current by remember { mutableStateOf(languageStore.language()) }
    val context = androidx.compose.ui.platform.LocalContext.current
    Column(Modifier.selectableGroup()) {
        RadioRow(stringResource(R.string.language_ru), current == "ru") {
            current = "ru"
            languageStore.setLanguage("ru")
            context.findActivity()?.recreate()
        }
        RadioRow(stringResource(R.string.language_en), current == "en") {
            current = "en"
            languageStore.setLanguage("en")
            context.findActivity()?.recreate()
        }
    }
}

private fun android.content.Context.findActivity(): android.app.Activity? {
    var ctx = this
    while (ctx is android.content.ContextWrapper) {
        if (ctx is android.app.Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}
