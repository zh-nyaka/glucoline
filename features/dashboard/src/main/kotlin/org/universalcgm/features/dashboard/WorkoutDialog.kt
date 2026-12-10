@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package org.universalcgm.features.dashboard
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.universalcgm.core.ui.DialogTitle
import org.universalcgm.core.ui.DatePickerHost
import org.universalcgm.core.ui.TimePickerHost

/** The workout dialog (TD1 system 05, owner request 2026-11-28). */
/**
 * Records a workout (TD1 system 05): cardio drops now, lifting rises then drops 12–24 h
 * later. Owner request 2026-11-28: the duration is chosen here and drawn as the band
 * width on the chart. Owner request 2026-12-07: the start time can be set to «другое
 * время» — a workout entered after the fact no longer has to sit at "now" (same control
 * as the injection dialog).
 */
@Composable
internal fun WorkoutDialog(
    onSave: (type: org.universalcgm.core.model.WorkoutType, durationMinutes: Int, at: java.time.Instant?) -> Unit,
    onDismiss: () -> Unit,
) {
    var duration by remember { mutableStateOf(60) }
    // Workout time: empty = "now", exactly like the injection dialog (owner 2026-12-07).
    var dateState by remember { mutableStateOf(java.time.LocalDate.now()) }
    var timeState by remember { mutableStateOf(java.time.LocalTime.now().truncatedTo(java.time.temporal.ChronoUnit.MINUTES)) }
    var useNow by remember { mutableStateOf(true) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }

    fun selectedAt(): java.time.Instant? =
        if (useNow) {
            null
        } else {
            dateState.atTime(timeState).atZone(java.time.ZoneId.systemDefault()).toInstant()
        }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { DialogTitle(stringResource(R.string.workout_add_button), onDismiss) },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // Owner request 2026-12-10 («у тренировки тоже хочу установить другое
                // время»): the option EXISTED but sat below the type buttons and was
                // never seen — the workout got tapped and saved at "now". Time first,
                // like the injection dialog (dose/time above, choices below).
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
                Text(stringResource(R.string.workout_cardio_label), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.workout_cardio_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = { onSave(org.universalcgm.core.model.WorkoutType.CARDIO, duration, selectedAt()) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.workout_cardio))
                }
                Text(stringResource(R.string.workout_lifting_label), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.workout_lifting_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = { onSave(org.universalcgm.core.model.WorkoutType.LIFTING, duration, selectedAt()) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.workout_lifting))
                }
                Text(
                    stringResource(R.string.workout_duration_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(30, 45, 60, 90, 120).forEach { minutes ->
                        val selected = duration == minutes
                        Box(
                            Modifier
                                .weight(1f)
                                .height(32.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(
                                    if (selected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.surfaceVariant,
                                )
                                .clickable { duration = minutes },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                stringResource(R.string.workout_duration_option, minutes),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {},
    )

    if (showDatePicker) {
        DatePickerHost(initial = dateState) { d -> dateState = d; showDatePicker = false }
    }
    if (showTimePicker) {
        TimePickerHost(initial = timeState) { t -> timeState = t; showTimePicker = false }
    }
}

internal fun insulinKindLabel(kind: org.universalcgm.core.model.InsulinKind): Int = when (kind) {
    org.universalcgm.core.model.InsulinKind.RAPID -> R.string.insulin_kind_rapid
    org.universalcgm.core.model.InsulinKind.SHORT -> R.string.insulin_kind_short
    org.universalcgm.core.model.InsulinKind.INTERMEDIATE -> R.string.insulin_kind_intermediate
    org.universalcgm.core.model.InsulinKind.LONG -> R.string.insulin_kind_long
}
