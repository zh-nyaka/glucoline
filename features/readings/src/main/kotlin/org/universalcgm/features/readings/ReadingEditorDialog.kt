@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package org.universalcgm.features.readings
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.universalcgm.core.model.GlucoseBounds
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.ui.unitLabel
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** The glucose value editor dialog of «Данные» (manual meter entries). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditorDialog(state: EditorState, unit: GlucoseUnit, viewModel: ReadingsViewModel) {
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
                    label = { Text(stringResource(R.string.editor_value), maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
                    label = { Text(stringResource(R.string.editor_note), maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
internal fun valueErrorText(e: ValueError): String = stringResource(
    when (e) {
        ValueError.EMPTY -> R.string.error_value_empty
        ValueError.NOT_A_NUMBER -> R.string.error_value_nan
        ValueError.OUT_OF_RANGE -> R.string.error_value_range
    },
)
