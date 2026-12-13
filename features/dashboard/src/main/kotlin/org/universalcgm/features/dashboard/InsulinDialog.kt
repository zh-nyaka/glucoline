@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package org.universalcgm.features.dashboard
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.unit.dp
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.universalcgm.core.model.formatAmount
import org.universalcgm.core.model.parseDecimal
import org.universalcgm.core.ui.DatePickerHost
import org.universalcgm.core.ui.TimePickerHost
import org.universalcgm.core.ui.DialogTitle

/** The injection dialog (owner feature 2026-11-26) — dose and time fixed at the top,
 * the insulin picker scrolling below. */
/**
 * Records an injection (owner 2026-11-26). Layout per the owner: the DOSE and TIME stay
 * FIXED at the top; the insulin picker scrolls BELOW and never overlaps them. When the
 * settings already name this kind's insulin the picker is skipped entirely.
 */
@Composable
internal fun InsulinDialog(
    bolus: Boolean,
    defaultId: String?,
    /** Bolus now → eat in, per carb speed (owner request 2026-12-02); null = not shown. */
    mealWaits: Map<org.universalcgm.core.model.CarbKind, Int>? = null,
    /** Carb ratio (g/U) for the «сколько углеводов покрывает эта доза» hint; null = hidden. */
    carbRatioGPerUnit: Double? = null,
    onSave: (profileId: String, units: Double, at: java.time.Instant?) -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedId by remember { mutableStateOf(defaultId) }
    var unitsText by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    // Injection time: empty = "now" (owner: "если не указано то время добавления метки").
    var dateState by remember { mutableStateOf(java.time.LocalDate.now()) }
    var timeState by remember { mutableStateOf(java.time.LocalTime.now().truncatedTo(java.time.temporal.ChronoUnit.MINUTES)) }
    var useNow by remember { mutableStateOf(true) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        // Owner request 2026-11-26: ✕ closes the dialog (no «Отмена» button).
        title = { DialogTitle(stringResource(if (bolus) R.string.insulin_add_bolus else R.string.insulin_add_basal), onDismiss) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                // FIXED section: dose first (owner: "вверху поле с дозой"), then the time.
                OutlinedTextField(
                    value = unitsText,
                    onValueChange = {
                        unitsText = it
                        error = false
                    },
                    label = { Text(stringResource(R.string.insulin_units_label), maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
                        stringResource(R.string.insulin_units_invalid),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                // Owner request 2026-11-26: peak and end as CLOCK TIMES for the injection time.
                if (selectedId != null) {
                    org.universalcgm.core.model.InsulinCatalog.byId(selectedId!!)?.let { p ->
                        val injectAt = if (useNow) {
                            java.time.LocalTime.now()
                        } else {
                            timeState
                        }
                        val peakAt = injectAt.plusMinutes((p.delayMinutes + p.peakMinutes).toLong())
                        val endAt = injectAt.plusMinutes((p.delayMinutes + p.durationMinutes).toLong())
                        Text(
                            stringResource(
                                R.string.insulin_timing,
                                peakAt.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm")),
                                endAt.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm")),
                                (p.delayMinutes + p.durationMinutes) / 60,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                // Owner request 2026-12-02: «при вводе инсулина пишется когда есть».
                if (bolus && useNow && mealWaits != null) {
                    val english = org.universalcgm.core.database.currentLanguage(androidx.compose.ui.platform.LocalContext.current) == "en"
                    org.universalcgm.core.ui.MealTimingLine(
                        if (english) "Eat after this shot:" else "Есть после этого укола:",
                        mealWaits, java.time.Instant.now(), english,
                    )
                }
                // Owner request 2026-12-13 («внизу сколько примерно грамм углеводов можно
                // съесть на эту дозу»): live math as the dose is typed.
                if (bolus && carbRatioGPerUnit != null && carbRatioGPerUnit > 0) {
                    val units = unitsText.parseDecimal()
                    if (units != null && units > 0) {
                        val english = org.universalcgm.core.database.currentLanguage(
                            androidx.compose.ui.platform.LocalContext.current,
                        ) == "en"
                        val grams = kotlin.math.round(units * carbRatioGPerUnit)
                        val crText = org.universalcgm.core.model.formatAmount(carbRatioGPerUnit)
                        Text(
                            if (english) {
                                "≈ ${grams.toInt()} g of carbs on this dose (CR $crText g/U)"
                            } else {
                                "≈ ${grams.toInt()} г углеводов на эту дозу (УК $crText г/ЕД)"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
                // Owner request 2026-11-28: checkbox rows are full-width toggleable —
                // every checkbox in these dialogs aligns under the others.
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
                // Owner request 2026-11-26: time via PICKERS (no ±15 min steppers).
                if (!useNow) {
                    OutlinedButton(onClick = { showDatePicker = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.editor_date, dateState.format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy"))))
                    }
                    OutlinedButton(onClick = { showTimePicker = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.editor_time, timeState.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))))
                    }
                }
                // The picker — only when Настройки has no default for this kind.
                if (selectedId == null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.insulin_pick_hint),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Column(
                        Modifier.fillMaxWidth().heightIn(max = 260.dp).verticalScroll(rememberScrollState()),
                    ) {
                        org.universalcgm.core.model.InsulinKind.entries
                            .filter { it.bolus == bolus }
                            .forEach { kind ->
                                Text(
                                    stringResource(insulinKindLabel(kind)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 6.dp),
                                )
                                org.universalcgm.core.model.InsulinCatalog.all.filter { it.kind == kind }.forEach { profile ->
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .selectable(
                                                selected = false,
                                                role = androidx.compose.ui.semantics.Role.RadioButton,
                                                onClick = { selectedId = profile.id },
                                            ),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        RadioButton(selected = false, onClick = null)
                                        org.universalcgm.core.ui.ColorDot(org.universalcgm.core.ui.TreatmentColors.insulin(profile), Modifier.padding(start = 8.dp))
                                        Text(profileName(profile), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 8.dp))
                                    }
                                }
                            }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val units = unitsText.parseDecimal()
                if (selectedId == null || units == null || units !in 0.1..100.0) {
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
                    onSave(selectedId!!, units, at)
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
