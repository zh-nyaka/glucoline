@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package org.universalcgm.features.readings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.universalcgm.core.model.GlucoseBounds
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.ui.ScreenScaffold
import org.universalcgm.core.ui.SourceTag
import org.universalcgm.core.ui.TimeFormat
import org.universalcgm.core.ui.sourceLabel
import org.universalcgm.core.ui.unitLabel
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
fun ReadingsScreen(viewModel: ReadingsViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val editor by viewModel.editor.collectAsStateWithLifecycle()
    val pendingDelete by viewModel.pendingDelete.collectAsStateWithLifecycle()
    // Owner request 2026-11-26: data tabs — glucose, CGM (Bluetooth), insulin, meals and
    // the carb-ratio calculator.
    var tab by rememberSaveable { mutableStateOf(0) }
    // Owner request 2026-11-27: the Еда tab splits into meals + alcohol.
    var foodSubTab by rememberSaveable { mutableStateOf(0) }
    var insulinEditorFor by remember { mutableStateOf<org.universalcgm.core.model.InsulinDose?>(null) }
    var insulinEditorOpen by remember { mutableStateOf(false) }
    var mealEditorFor by remember { mutableStateOf<org.universalcgm.core.model.CarbMeal?>(null) }
    var mealEditorOpen by remember { mutableStateOf(false) }

    ScreenScaffold(
        title = stringResource(R.string.readings_title),
        floatingActionButton = {
            val label = stringResource(
                when (tab) {
                    0 -> R.string.readings_add
                    1 -> R.string.tab_insulin
                    2 -> R.string.tab_meals
                    else -> R.string.readings_add
                },
            )
            if (tab == 0 || tab == 1 || tab == 2) {
                ExtendedFloatingActionButton(
                    onClick = {
                        when (tab) {
                            0 -> viewModel.openNew()
                            1 -> {
                                insulinEditorFor = null
                                insulinEditorOpen = true
                            }
                            2 -> {
                                mealEditorFor = null
                                mealEditorOpen = true
                            }
                        }
                    },
                    modifier = Modifier.semantics { contentDescription = label },
                    icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                    text = { Text(label) },
                )
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            TabRow(selectedTabIndex = tab) {
                // Owner request 2026-11-26: ALL glucose (manual + CGM) in one tab.
                listOf(
                    R.string.tab_glucose,
                    R.string.tab_insulin,
                    R.string.tab_meals,
                ).forEachIndexed { i, res ->
                    Tab(
                        selected = tab == i,
                        onClick = { tab = i },
                        text = { Text(stringResource(res), maxLines = 1) },
                    )
                }
            }
            when (tab) {
                0 -> Column(Modifier.fillMaxSize()) {
                    OutlinedTextField(
                        value = state.query,
                        onValueChange = viewModel::setQuery,
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        label = { Text(stringResource(R.string.readings_search)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                    when {
                        state.totalCount == 0 -> Text(stringResource(R.string.readings_empty), Modifier.padding(16.dp))
                        state.items.isEmpty() -> Text(stringResource(R.string.readings_no_matches), Modifier.padding(16.dp))
                    }
                    LazyColumn(contentPadding = PaddingValues(bottom = 96.dp)) {
                        var lastDate: LocalDate? = null
                        for (m in state.items) {
                            val date = m.measuredAt.atZone(ZoneId.systemDefault()).toLocalDate()
                            if (date != lastDate) {
                                lastDate = date
                                item(key = "h$date") {
                                    Text(
                                        TimeFormat.date(m.measuredAt),
                                        style = MaterialTheme.typography.titleSmall,
                                        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp).semantics { heading() },
                                    )
                                }
                            }
                            item(key = m.id.toString()) { ReadingRow(m, state.unit) { viewModel.openEdit(m) } }
                        }
                    }
                }
                1 -> InsulinTab(state.doses, onEdit = { dose ->
                    insulinEditorFor = dose
                    insulinEditorOpen = true
                })
                2 -> Column(Modifier.fillMaxSize()) {
                    // Еда | Алкоголь (owner request 2026-11-27).
                    Row(
                        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        androidx.compose.material3.FilterChip(
                            selected = foodSubTab == 0,
                            onClick = { foodSubTab = 0 },
                            label = { Text(stringResource(R.string.tab_meals)) },
                        )
                        androidx.compose.material3.FilterChip(
                            selected = foodSubTab == 1,
                            onClick = { foodSubTab = 1 },
                            label = { Text(stringResource(R.string.tab_alcohol)) },
                        )
                    }
                    if (foodSubTab == 0) {
                        MealsTab(state.meals) { meal ->
                            mealEditorFor = meal
                            mealEditorOpen = true
                        }
                    } else {
                        val context = androidx.compose.ui.platform.LocalContext.current
                        AlcoholTab(
                            carbRatio = viewModel.latestCarbRatio(),
                            onRecord = { drink, carbs ->
                                viewModel.saveCarbMeal(
                                    null, carbs, drink.kind,
                                    if (org.universalcgm.core.database.currentLanguage(context) == "en") drink.nameEn else drink.name,
                                    Instant.now(),
                                )
                            },
                        )
                    }
                }

            }
        }
    }

    editor?.let { EditorDialog(it, state.unit, viewModel) }
    // When the editor closes, don't let focus fall back into the search field (pops the keyboard).
    val focusManager = LocalFocusManager.current
    LaunchedEffect(editor == null) { if (editor == null) focusManager.clearFocus() }

    pendingDelete?.let { m ->
        AlertDialog(
            onDismissRequest = viewModel::cancelDelete,
            title = { Text(stringResource(R.string.delete_title)) },
            text = {
                Text(stringResource(R.string.delete_body, GlucoseFormat.value(m.valueMgDl, state.unit), unitLabel(state.unit), TimeFormat.dateTime(m.measuredAt)))
            },
            confirmButton = { TextButton(onClick = viewModel::confirmDelete) { Text(stringResource(R.string.editor_delete)) } },
            dismissButton = { TextButton(onClick = viewModel::cancelDelete) { Text(stringResource(R.string.editor_cancel)) } },
        )
    }

    if (insulinEditorOpen) {
        InsulinEditorDialog(
            existing = insulinEditorFor,
            defaultProfileId = null,
            onSave = { existingId, profileId, units, at ->
                viewModel.saveInsulinDose(existingId, profileId, units, at)
                insulinEditorOpen = false
            },
            onDismiss = { insulinEditorOpen = false },
            onDelete = { id ->
                viewModel.deleteInsulinDose(id)
                insulinEditorOpen = false
            },
        )
    }
    if (mealEditorOpen) {
        MealEditorDialog(
            existing = mealEditorFor,
            carbRatio = viewModel.latestCarbRatio(),
            onSave = { existingId, carbs, kind, foodName, at, protein, fat ->
                viewModel.saveCarbMeal(existingId, carbs, kind, foodName, at, protein, fat)
                mealEditorOpen = false
            },
            onDismiss = { mealEditorOpen = false },
            onDelete = { id ->
                viewModel.deleteCarbMeal(id)
                mealEditorOpen = false
            },
        )
    }
}

@Composable
private fun ReadingRow(m: Measurement, unit: GlucoseUnit, onClick: () -> Unit) {
    val value = GlucoseFormat.value(m.valueMgDl, unit)
    val description = stringResource(
        R.string.readings_item_description,
        value,
        unitLabel(unit),
        TimeFormat.time(m.measuredAt),
        sourceLabel(m.sourceType),
    ) + (m.note?.let { ", $it" } ?: "")
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .clearAndSetSemantics { contentDescription = description }
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value, style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.width(6.dp))
            Text(unitLabel(unit), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 4.dp))
            Spacer(Modifier.weight(1f))
            Text(TimeFormat.time(m.measuredAt), style = MaterialTheme.typography.titleMedium)
        }
        SourceTag(m.sourceType)
        m.note?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
    HorizontalDivider()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditorDialog(state: EditorState, unit: GlucoseUnit, viewModel: ReadingsViewModel) {
    var showDate by rememberSaveable { mutableStateOf(false) }
    var showTime by rememberSaveable { mutableStateOf(false) }
    Dialog(onDismissRequest = viewModel::closeEditor, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    stringResource(if (state.isEdit) R.string.editor_edit_title else R.string.editor_new_title),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.semantics { heading() },
                )
                Text(stringResource(R.string.editor_intro), style = MaterialTheme.typography.bodySmall)
                val (min, max) = when (unit) {
                    GlucoseUnit.MMOL_L -> GlucoseBounds.MIN_MMOL_L to GlucoseBounds.MAX_MMOL_L
                    // Whole mg/dL values inside GlucoseBounds (18.02–630.64 mg/dL).
                    GlucoseUnit.MG_DL -> 18.0 to 630.0
                }
                val hint = stringResource(
                    R.string.editor_value_hint,
                    GlucoseFormat.value(unit.toMgDl(min), unit),
                    GlucoseFormat.value(unit.toMgDl(max), unit),
                    unitLabel(unit),
                )
                OutlinedTextField(
                    value = state.valueText,
                    onValueChange = { t -> viewModel.updateEditor { it.copy(valueText = t) } },
                    label = { Text(stringResource(R.string.editor_value)) },
                    suffix = { Text(unitLabel(unit)) },
                    isError = state.valueError != null,
                    supportingText = { Text(state.valueError?.let { valueErrorText(it) } ?: hint) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    textStyle = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.fillMaxWidth().testTag("value_field"),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { showDate = true }) {
                        Text(stringResource(R.string.editor_date, state.date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))))
                    }
                    OutlinedButton(onClick = { showTime = true }) {
                        Text(stringResource(R.string.editor_time, state.time.format(DateTimeFormatter.ofPattern("HH:mm"))))
                    }
                }
                state.timeError?.let { Text(stringResource(R.string.error_time_future), color = MaterialTheme.colorScheme.error) }
                OutlinedTextField(
                    value = state.note,
                    onValueChange = { t -> viewModel.updateEditor { it.copy(note = t) } },
                    label = { Text(stringResource(R.string.editor_note)) },
                    isError = state.noteError != null,
                    supportingText = state.noteError?.let { { Text(stringResource(R.string.error_note_long, Measurement.MAX_NOTE_LENGTH)) } },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = viewModel::save) { Text(stringResource(R.string.editor_save)) }
                    OutlinedButton(onClick = viewModel::closeEditor) { Text(stringResource(R.string.editor_cancel)) }
                    state.existing?.let { m ->
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { viewModel.requestDelete(m) }) { Text(stringResource(R.string.editor_delete)) }
                    }
                }
            }
        }
    }

    if (showDate) {
        val todayUtcMs = remember { LocalDate.now().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }
        val picker = rememberDatePickerState(
            initialSelectedDateMillis = state.date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= todayUtcMs
            },
        )
        DatePickerDialog(
            onDismissRequest = { showDate = false },
            confirmButton = {
                TextButton(onClick = {
                    picker.selectedDateMillis?.let { ms ->
                        val d = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()
                        viewModel.updateEditor { it.copy(date = d) }
                    }
                    showDate = false
                }) { Text(stringResource(R.string.editor_ok)) }
            },
            dismissButton = { TextButton(onClick = { showDate = false }) { Text(stringResource(R.string.editor_cancel)) } },
        ) { DatePicker(picker) }
    }

    if (showTime) {
        val picker = rememberTimePickerState(initialHour = state.time.hour, initialMinute = state.time.minute, is24Hour = true)
        AlertDialog(
            onDismissRequest = { showTime = false },
            text = { TimePicker(picker) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.updateEditor { it.copy(time = LocalTime.of(picker.hour, picker.minute)) }
                    showTime = false
                }) { Text(stringResource(R.string.editor_ok)) }
            },
            dismissButton = { TextButton(onClick = { showTime = false }) { Text(stringResource(R.string.editor_cancel)) } },
        )
    }
}

@Composable
private fun valueErrorText(e: ValueError): String = stringResource(
    when (e) {
        ValueError.EMPTY -> R.string.error_value_empty
        ValueError.NOT_A_NUMBER -> R.string.error_value_nan
        ValueError.OUT_OF_RANGE -> R.string.error_value_range
    },
)
