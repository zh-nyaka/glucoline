@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package org.universalcgm.features.readings
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.universalcgm.core.database.currentLanguage
import org.universalcgm.core.model.Workout
import org.universalcgm.core.model.WorkoutType
import org.universalcgm.core.model.displayLabel
import org.universalcgm.core.ui.DatePickerHost
import org.universalcgm.core.ui.DialogTitle
import org.universalcgm.core.ui.TimePickerHost
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Edits a workout's start date/time, type and duration, or deletes it (owner request
 * 2026-11-30). With [isNew] the same form records a new workout from «Журнал».
 */
@Composable
internal fun WorkoutEditorDialog(
    existing: Workout,
    onSave: (Workout) -> Unit,
    onDismiss: () -> Unit,
    onDelete: (java.util.UUID) -> Unit,
    isNew: Boolean = false,
) {
    val english = currentLanguage(LocalContext.current) == "en"
    val zoned = existing.at.atZone(ZoneId.systemDefault())
    var type by remember { mutableStateOf(existing.type) }
    var minutesText by remember { mutableStateOf(existing.durationMinutes.toString()) }
    var error by remember { mutableStateOf(false) }
    var date by remember { mutableStateOf(zoned.toLocalDate()) }
    var time by remember { mutableStateOf(zoned.toLocalTime().withSecond(0).withNano(0)) }
    var showDate by remember { mutableStateOf(false) }
    var showTime by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { DialogTitle(stringResource(if (isNew) R.string.workout_new_title else R.string.workout_edit_title), onDismiss) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                WorkoutType.entries.forEach { t ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = type == t, role = Role.RadioButton, onClick = { type = t }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = type == t, onClick = null)
                        Text(t.displayLabel(english).replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 8.dp))
                    }
                }
                OutlinedTextField(
                    value = minutesText,
                    onValueChange = { minutesText = it; error = false },
                    label = { Text(stringResource(R.string.workout_minutes_label), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    isError = error,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (error) {
                    Text(stringResource(R.string.workout_minutes_invalid), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                OutlinedButton(onClick = { showDate = true }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    Text(stringResource(R.string.editor_date, date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))))
                }
                OutlinedButton(onClick = { showTime = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.editor_time, time.format(DateTimeFormatter.ofPattern("HH:mm"))))
                }
            }
        },
        confirmButton = {
            Row {
                Button(onClick = {
                    val minutes = minutesText.trim().toIntOrNull()
                    if (minutes == null || minutes !in 5..600) {
                        error = true
                    } else {
                        val at = date.atTime(time).atZone(ZoneId.systemDefault()).toInstant()
                        onSave(existing.copy(type = type, at = at, durationMinutes = minutes))
                    }
                }) { Text(stringResource(R.string.editor_save)) }
                if (!isNew) {
                    TextButton(onClick = { onDelete(existing.id) }) { Text(stringResource(R.string.editor_delete)) }
                }
            }
        },
    )

    if (showDate) {
        DatePickerHost(initial = date) { d -> date = d; showDate = false }
    }
    if (showTime) {
        TimePickerHost(initial = time) { t -> time = t; showTime = false }
    }
}
