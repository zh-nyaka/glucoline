package org.universalcgm.features.settings
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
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
import org.universalcgm.core.export.CsvDialect
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.ui.unitLabel
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import org.universalcgm.core.model.parseDecimal

/**
 * The settings screen's building blocks: export section, insulin pickers, unit/theme
 * rows and the small shared composables.
 */
@Composable
internal fun ExportSection(
    state: SettingsUiState,
    viewModel: SettingsViewModel,
    onExport: () -> Unit,
    onExportRecords: () -> Unit = {},
) {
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
    // Owner request 2026-12-01: the diary too — with the glucose CSV it is the whole picture.
    Text(stringResource(R.string.export_records_count, state.recordsCount), style = MaterialTheme.typography.bodyMedium)
    Button(onClick = onExportRecords, enabled = state.range.isValid && state.recordsCount > 0) {
        Text(stringResource(R.string.export_records_button))
    }
    // Owner request 2026-12-02: both files at once, by any route the phone offers (Bluetooth too).
    if (viewModel.canShare) {
        Button(
            onClick = viewModel::shareAll,
            enabled = state.range.isValid && (state.rangeCount > 0 || state.recordsCount > 0),
        ) { Text(stringResource(R.string.export_share_button)) }
        Text(stringResource(R.string.export_share_note), style = MaterialTheme.typography.bodySmall)
    }
    Text(stringResource(R.string.export_note), style = MaterialTheme.typography.bodySmall)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DateButton(label: String, date: LocalDate, onPicked: (LocalDate) -> Unit) {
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
internal fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
}

@Composable
internal fun RadioRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, onClick = onClick, role = Role.RadioButton).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 12.dp))
    }
}

/**
 * The TIR target band (owner request 2026-11-26): user-configurable in mg/dL, entered
 * in the display unit.
 */
@Composable
internal fun TargetRangeSection(state: SettingsUiState, viewModel: SettingsViewModel) {
    val unit = state.settings.unit
    Section(stringResource(R.string.target_range_title))
    var lowText by remember(state.settings.targetLowMgDl) {
        mutableStateOf(formatTarget(state.settings.targetLowMgDl, unit))
    }
    var highText by remember(state.settings.targetHighMgDl) {
        mutableStateOf(formatTarget(state.settings.targetHighMgDl, unit))
    }
    // The calculator's aim (owner request 2026-11-30); blank = the middle of the range.
    var targetText by remember(state.settings.targetMgDl) {
        mutableStateOf(state.settings.targetMgDl?.let { formatTarget(it, unit) } ?: "")
    }
    var error by remember { mutableStateOf(false) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = lowText,
            onValueChange = { lowText = it; error = false },
            label = { Text(stringResource(R.string.target_low_label, unitLabel(unit)), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            isError = error,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        OutlinedTextField(
            value = highText,
            onValueChange = { highText = it; error = false },
            label = { Text(stringResource(R.string.target_high_label, unitLabel(unit)), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            isError = error,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
    }
    OutlinedTextField(
        value = targetText,
        onValueChange = { targetText = it; error = false },
        label = { Text(stringResource(R.string.target_value_label, unitLabel(unit)), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingText = { Text(stringResource(R.string.target_value_hint)) },
        isError = error,
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.fillMaxWidth(),
    )
    if (error) {
        Text(stringResource(R.string.target_range_invalid), style = MaterialTheme.typography.bodySmall)
    }
    OutlinedButton(onClick = {
        val low = lowText.parseDecimal()
        val high = highText.parseDecimal()
        if (low == null || high == null) {
            error = true
            return@OutlinedButton
        }
        val lowMg = unit.toMgDl(low)
        val highMg = unit.toMgDl(high)
        val targetMg = targetText.takeIf { it.isNotBlank() }?.let { t -> t.parseDecimal()?.let(unit::toMgDl) ?: Double.NaN }
        if (lowMg !in 40.0..150.0 || highMg !in 120.0..400.0 || lowMg >= highMg ||
            (targetMg != null && (targetMg.isNaN() || targetMg !in lowMg..highMg))
        ) {
            error = true
            return@OutlinedButton
        }
        viewModel.setTargetRange(lowMg, highMg, targetMg)
    }) {
        Text(stringResource(R.string.target_range_save))
    }
}

/**
 * The glucose chart plot height (owner request 2026-11-28: «в настройках устанавливать
 * высоту графика»): a slider, 120–400 dp in 20 dp steps, saved on release.
 */
@Composable
internal fun ChartHeightSection(state: SettingsUiState, viewModel: SettingsViewModel) {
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

internal fun formatTarget(mgDl: Double, unit: GlucoseUnit): String {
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
internal fun LanguageSection(languageStore: org.universalcgm.core.database.LanguageStore) {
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

internal fun android.content.Context.findActivity(): android.app.Activity? {
    var ctx = this
    while (ctx is android.content.ContextWrapper) {
        if (ctx is android.app.Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}
