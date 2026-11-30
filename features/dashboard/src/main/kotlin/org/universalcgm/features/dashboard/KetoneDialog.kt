@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package org.universalcgm.features.dashboard
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.universalcgm.core.model.parseDecimal
import org.universalcgm.core.ui.DatePickerHost
import org.universalcgm.core.ui.TimePickerHost
import org.universalcgm.core.ui.DialogTitle

/** The blood-ketone dialog (owner request 2026-11-28). */
/**
 * Records a blood-ketone measurement (owner request 2026-11-28): value in mmol/L plus
 * the usual «другое время» checkbox. Elevated values surface the ketoacidosis banner
 * above the chart.
 */
@Composable
internal fun KetoneDialog(
    onSave: (valueMmolL: Double, at: java.time.Instant?) -> Unit,
    onDismiss: () -> Unit,
) {
    var valueText by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    var useNow by remember { mutableStateOf(true) }
    var dateState by remember { mutableStateOf(java.time.LocalDate.now()) }
    var timeState by remember { mutableStateOf(java.time.LocalTime.now().truncatedTo(java.time.temporal.ChronoUnit.MINUTES)) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { DialogTitle(stringResource(R.string.ketones_add_button), onDismiss) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = valueText,
                    onValueChange = {
                        valueText = it
                        error = false
                    },
                    label = { Text(stringResource(R.string.ketones_value_label)) },
                    isError = error,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (error) {
                    Text(
                        stringResource(R.string.ketones_value_invalid),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Text(
                    stringResource(R.string.ketones_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
                )
                // Owner request 2026-11-28: the checkbox row matches the food modal's
                // rows exactly — both full-width toggleable, one under the other.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = !useNow,
                            role = androidx.compose.ui.semantics.Role.Checkbox,
                            onValueChange = { useNow = !it },
                        ),
                ) {
                    Checkbox(checked = !useNow, onCheckedChange = null)
                    Text(stringResource(R.string.insulin_other_time), style = MaterialTheme.typography.bodyMedium)
                }
                if (!useNow) {
                    OutlinedButton(onClick = { showDatePicker = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.editor_date, dateState.format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy"))))
                    }
                    OutlinedButton(onClick = { showTimePicker = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.editor_time, timeState.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val value = valueText.parseDecimal()
                if (value == null || value !in 0.1..8.0) {
                    error = true
                } else {
                    val at = if (useNow) {
                        null
                    } else {
                        java.time.LocalDate.of(dateState.year, dateState.monthValue, dateState.dayOfMonth)
                            .atTime(timeState)
                            .atZone(java.time.ZoneId.systemDefault())
                            .toInstant()
                    }
                    onSave(value, at)
                }
            }) { Text(stringResource(R.string.insulin_save)) }
        },
    )

    if (showDatePicker) {
        DatePickerHost(initial = dateState) { d -> dateState = d; showDatePicker = false }
    }
    if (showTimePicker) {
        TimePickerHost(initial = timeState) { t -> timeState = t; showTimePicker = false }
    }
}

/** One line: [dot] «Кардио» [dot] «Силовая» — the workout band colors (owner 2026-11-28). */
