@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package org.universalcgm.features.readings
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.universalcgm.core.model.InsulinCatalog
import org.universalcgm.core.model.InsulinDose
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import org.universalcgm.core.model.parseDecimal
import org.universalcgm.core.model.formatAmount
import org.universalcgm.core.ui.DatePickerHost
import org.universalcgm.core.ui.TimePickerHost
import org.universalcgm.core.ui.DialogTitle

/** The insulin-injection editor of the «Инсулин» tab (owner 2026-11-26). */
@Composable
internal fun InsulinEditorDialog(
    existing: InsulinDose?,
    defaultProfileId: String?,
    onSave: (existingId: java.util.UUID?, profileId: String, units: Double, at: Instant) -> Unit,
    onDismiss: () -> Unit,
    onDelete: ((java.util.UUID) -> Unit)? = null,
) {
    var selectedId by remember { mutableStateOf(existing?.profileId ?: defaultProfileId ?: "aspart") }
    var unitsText by remember { mutableStateOf(existing?.units?.let { formatAmount(it) } ?: "") }
    var error by remember { mutableStateOf(false) }
    var date by remember { mutableStateOf(existing?.injectedAt?.atZone(ZoneId.systemDefault())?.toLocalDate() ?: LocalDate.now()) }
    var time by remember { mutableStateOf(existing?.injectedAt?.atZone(ZoneId.systemDefault())?.toLocalTime() ?: LocalTime.now().withSecond(0).withNano(0)) }
    var showDate by remember { mutableStateOf(false) }
    var showTime by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { DialogTitle(stringResource(if (existing == null) R.string.insulin_add_bolus_short else R.string.insulin_edit_title), onDismiss) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = unitsText,
                    onValueChange = { unitsText = it; error = false },
                    label = { Text(stringResource(R.string.insulin_units_label), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    isError = error,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (error) {
                    Text(stringResource(R.string.insulin_units_invalid), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                // Owner request 2026-11-26: date and time stacked one under another.
                OutlinedButton(onClick = { showDate = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.editor_date, date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))))
                }
                OutlinedButton(onClick = { showTime = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.editor_time, time.format(DateTimeFormatter.ofPattern("HH:mm"))))
                }
                Text(
                    stringResource(R.string.insulin_pick_hint),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState()),
                ) {
                    InsulinCatalog.all.forEach { profile ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = selectedId == profile.id,
                                    role = Role.RadioButton,
                                    onClick = { selectedId = profile.id },
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = selectedId == profile.id, onClick = null)
                            org.universalcgm.core.ui.ColorDot(org.universalcgm.core.ui.TreatmentColors.insulin(profile), Modifier.padding(start = 8.dp))
                            Text(profileDisplayName(profile), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row {
                Button(onClick = {
                    val units = unitsText.parseDecimal()
                    if (units == null || units !in 0.1..100.0) {
                        error = true
                    } else {
                        val at = date.atTime(time).atZone(ZoneId.systemDefault()).toInstant()
                        onSave(existing?.id, selectedId, units, at)
                    }
                }) { Text(stringResource(R.string.editor_save)) }
                existing?.let { e ->
                    TextButton(onClick = { onDelete?.invoke(e.id) }) { Text(stringResource(R.string.editor_delete)) }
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

/** Editor for a carb meal: grams on top, speed + food below, date/time.
 *  Owner request 2026-11-27: Еда | Алкоголь tabs INSIDE the modal; the FPU note
 *  always on top; protein & fat hidden by default (checkbox or a second-injection
 *  food reveals them). */
