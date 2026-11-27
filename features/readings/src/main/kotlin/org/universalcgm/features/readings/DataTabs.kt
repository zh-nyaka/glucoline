@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package org.universalcgm.features.readings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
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
import org.universalcgm.core.model.CarbKind
import org.universalcgm.core.model.CarbMeal
import org.universalcgm.core.model.FoodCatalog
import org.universalcgm.core.model.InsulinCatalog
import org.universalcgm.core.model.InsulinDose
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.TimeOfDaySegments
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.ui.TimeFormat
import org.universalcgm.core.ui.unitLabel
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * The data tabs inside «Измерения» (owner request 2026-11-26): CGM (Bluetooth) values,
 * insulin injections and carb meals as LISTS — plus the carb-ratio calculator. Everything
 * is editable: tap an entry to edit, ✕ to delete.
 */

/** CGM (Bluetooth) values as a list, newest first. */
@Composable
internal fun CgmTab(
    items: List<Measurement>,
    unit: org.universalcgm.core.model.GlucoseUnit,
    onDelete: (Measurement) -> Unit,
) {
    if (items.isEmpty()) {
        EmptyHint(R.string.tab_cgm_empty)
        return
    }
    LazyColumn {
        items(items.sortedByDescending { it.measuredAt }, key = { it.id.toString() }) { m ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    GlucoseFormat.value(m.valueMgDl, unit),
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.weight(1f),
                )
                Text(TimeFormat.dateTime(m.measuredAt), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = { onDelete(m) }) { Text(stringResource(R.string.editor_delete)) }
            }
            HorizontalDivider()
        }
    }
}

/**
 * Insulin injections as a list, newest first; tap to edit. Each dose shows its
 * PEAK and END times — green while still active, grey when finished
 * (owner request 2026-11-26).
 */
@Composable
internal fun InsulinTab(
    doses: List<InsulinDose>,
    onEdit: (InsulinDose) -> Unit,
    now: java.time.Instant = java.time.Instant.now(),
) {
    if (doses.isEmpty()) {
        EmptyHint(R.string.tab_insulin_empty)
        return
    }
    LazyColumn {
        items(doses, key = { it.id.toString() }) { dose ->
            val profile = InsulinCatalog.byId(dose.profileId)
            val peakAt = dose.injectedAt.plusSeconds(((profile?.delayMinutes ?: 0) + (profile?.peakMinutes ?: 0)) * 60L)
            val endAt = dose.injectedAt.plusSeconds(((profile?.delayMinutes ?: 0) + (profile?.durationMinutes ?: 0)) * 60L)
            val stillActive = endAt > now
            val timingColor = if (stillActive) {
                androidx.compose.ui.graphics.Color(0xFF2E7D32) // green
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "${formatAmount(dose.units)} ${stringResource(R.string.insulin_unit_short)} · ${profile?.let { profileDisplayName(it) } ?: dose.profileId}",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(TimeFormat.dateTime(dose.injectedAt), style = MaterialTheme.typography.bodySmall)
                    Text(
                        "${stringResource(R.string.peak_at)} ${TimeFormat.time(peakAt)} · ${stringResource(R.string.until)} ${TimeFormat.time(endAt)}" +
                            (if (stillActive) "" else " ✓"),
                        style = MaterialTheme.typography.labelSmall,
                        color = timingColor,
                    )
                }
                OutlinedButton(onClick = { onEdit(dose) }) { Text(stringResource(R.string.editor_edit)) }
            }
            HorizontalDivider()
        }
    }
}

/** Carb meals as a list, newest first; tap to edit. */
@Composable
internal fun MealsTab(
    meals: List<CarbMeal>,
    onEdit: (CarbMeal) -> Unit,
) {
    if (meals.isEmpty()) {
        EmptyHint(R.string.tab_meals_empty)
        return
    }
    LazyColumn {
        items(meals, key = { it.id.toString() }) { meal ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "${formatAmount(meal.carbsGrams)} ${stringResource(R.string.carbs_unit)} · ${kindDisplayLabel(meal.kind)}",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        (meal.foodName?.let { "$it · " } ?: "") + TimeFormat.dateTime(meal.eatenAt),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                OutlinedButton(onClick = { onEdit(meal) }) { Text(stringResource(R.string.editor_edit)) }
            }
            HorizontalDivider()
        }
    }
}

/**
 * The carb-ratio calculator (owner request 2026-11-26): ISF input (auto = 1800/TDD),
 * the median estimate from matched meal+bolus+glucose events, the 500-rule reference
 * and the per-event rows for review. Method: docs/USER_GUIDE_RU.md (meal analysis,
 * OpenAPS Autotune median approach).
 */
@Composable
internal fun RatioTab(
    doses: List<org.universalcgm.core.model.InsulinDose>,
    meals: List<org.universalcgm.core.model.CarbMeal>,
    cgm: List<Measurement>,
    customIsf: Double?,
    onIsfChange: (Double?) -> Unit,
    now: Instant,
    unit: org.universalcgm.core.model.GlucoseUnit,
) {
    val zone = java.time.ZoneId.systemDefault()
    val tdd = remember(doses, now) { org.universalcgm.core.model.CarbRatioEstimator.tdd(doses, now) }
    val isfAuto = customIsf ?: if (tdd > 0) 1800.0 / tdd else null
    val result = remember(meals, doses, cgm, isfAuto, now) {
        isfAuto?.let { org.universalcgm.core.model.CarbRatioEstimator.estimate(meals, doses, cgm, it, now) }
    }
    // Owner request 2026-11-26: the sensitivity factor (ФЧИ) is CALCULATED from the
    // correction boluses too — median of drop/units over lone corrections.
    val isfResult = remember(doses, meals, cgm, now) {
        org.universalcgm.core.model.InsulinSensitivityEstimator.estimate(doses, meals, cgm, now)
    }
    var isfText by remember { mutableStateOf("") }
    var isfError by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(stringResource(R.string.ratio_title), style = MaterialTheme.typography.titleMedium)
        // ISF input (display unit per unit; empty = auto 1800/TDD).
        OutlinedTextField(
            value = isfText,
            onValueChange = { isfText = it; isfError = false },
            label = { Text(stringResource(R.string.ratio_isf_label, unitLabel(unit))) },
            isError = isfError,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium,
            supportingText = {
                Text(
                    isfAuto?.let { stringResource(R.string.ratio_isf_auto, GlucoseFormat.value(it, unit), unitLabel(unit)) }
                        ?: stringResource(R.string.ratio_isf_need_tdd),
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            modifier = Modifier.fillMaxWidth(),
        )
        if (isfError) {
            Text(stringResource(R.string.ratio_isf_invalid), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        OutlinedButton(onClick = {
            val v = isfText.trim().replace(',', '.').toDoubleOrNull()
            if (isfText.isBlank()) {
                onIsfChange(null)
            } else if (v != null && v > 0) {
                onIsfChange(unit.toMgDl(v))
            } else {
                isfError = true
            }
        }) {
            Text(stringResource(R.string.ratio_isf_apply))
        }

        val median = result?.medianCarbRatio
        if (median != null) {
            Text(
                stringResource(R.string.ratio_result, formatAmount(median)),
                style = MaterialTheme.typography.displaySmall,
            )
            Text(
                stringResource(R.string.ratio_events_count, result.events.size),
                style = MaterialTheme.typography.bodySmall,
            )
        } else {
            Text(stringResource(R.string.ratio_no_data), style = MaterialTheme.typography.bodyMedium)
        }
        // Circadian + drift (owner request 2026-11-26: УК и ФЧИ меняются по времени суток).
        if (result != null && result.events.isNotEmpty()) {
            SegmentTable(
                segments = TimeOfDaySegments.medianBySegment(
                    result.events, { it.meal.eatenAt }, { it.carbRatio }, zone,
                ),
                formatValue = { formatAmount(it) },
            )
            TimeOfDaySegments.medianRecent(result.events, { it.meal.eatenAt }, { it.carbRatio }, now, days = 7)?.let {
                Text(stringResource(R.string.recent_7, formatAmount(it)), style = MaterialTheme.typography.bodySmall)
            }
        }
        result?.reference500?.let {
            Text(stringResource(R.string.ratio_reference_500, formatAmount(it)), style = MaterialTheme.typography.bodySmall)
        }
        result?.tdd?.takeIf { it > 0 }?.let {
            Text(stringResource(R.string.ratio_tdd, formatAmount(it)), style = MaterialTheme.typography.bodySmall)
        }

        // ---- Фактор чувствительности (owner request 2026-11-26) ----
        HorizontalDivider()
        Text(stringResource(R.string.isf_title), style = MaterialTheme.typography.titleMedium)
        val isfMedian = isfResult.medianIsfMgDl
        if (isfMedian != null) {
            Text(
                stringResource(R.string.isf_result, GlucoseFormat.value(isfMedian, unit), unitLabel(unit)),
                style = MaterialTheme.typography.headlineMedium,
            )
            Text(
                stringResource(R.string.isf_events_count, isfResult.events.count { it.isfMgDl != null }),
                style = MaterialTheme.typography.bodySmall,
            )
            TextButton(onClick = {
                // Apply the calculated value to the input above (one tap).
                onIsfChange(isfMedian)
            }) { Text(stringResource(R.string.isf_use)) }
        } else {
            Text(stringResource(R.string.isf_no_events), style = MaterialTheme.typography.bodyMedium)
        }
        if (isfResult.events.isNotEmpty()) {
            SegmentTable(
                segments = TimeOfDaySegments.medianBySegment(
                    isfResult.events, { it.dose.injectedAt }, { it.isfMgDl }, zone,
                ),
                formatValue = { formatAmount(it) },
            )
            TimeOfDaySegments.medianRecent(isfResult.events, { it.dose.injectedAt }, { it.isfMgDl }, now, days = 7)?.let {
                Text(stringResource(R.string.recent_7, formatAmount(it)), style = MaterialTheme.typography.bodySmall)
            }
        }
        isfResult.reference1800?.let {
            Text(stringResource(R.string.isf_reference_1800, GlucoseFormat.value(it, unit), unitLabel(unit)), style = MaterialTheme.typography.bodySmall)
        }
        if (isfResult.events.isNotEmpty()) {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                items(isfResult.events) { e ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text(TimeFormat.date(e.dose.injectedAt), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(0.9f))
                        Text(
                            "${formatAmount(e.dose.units)} ${stringResource(R.string.insulin_unit_short)} · ${stringResource(R.string.isf_drop, formatAmount(e.dropMgDl))}",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1.5f),
                        )
                        Text(
                            e.isfMgDl?.let { stringResource(R.string.isf_event, GlucoseFormat.value(it, unit)) }
                                ?: stringResource(R.string.ratio_event_skip),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(0.9f),
                        )
                    }
                }
            }
        }
        // Per-event rows — review before adopting (the median hides outliers).
        if (result != null && result.events.isNotEmpty()) {
            HorizontalDivider()
            Text(stringResource(R.string.ratio_events_title), style = MaterialTheme.typography.titleSmall)
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                items(result.events) { e ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text(TimeFormat.date(e.meal.eatenAt), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(0.9f))
                        Text(
                            "${formatAmount(e.meal.carbsGrams)} ${stringResource(R.string.carbs_unit)} / ${formatAmount(e.bolus.units)} ${stringResource(R.string.insulin_unit_short)}",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1.4f),
                        )
                        Text(
                            e.carbRatio?.let { stringResource(R.string.ratio_event_cr, formatAmount(it)) }
                                ?: stringResource(R.string.ratio_event_skip),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(0.8f),
                        )
                    }
                }
            }
        }
    }
}

/** Four compact rows: «06–12: 9,5 (3)» — the circadian estimate table (owner 2026-11-26). */
@Composable
private fun SegmentTable(
    segments: List<org.universalcgm.core.model.TimeOfDaySegments.SegmentMedian>,
    formatValue: (Double) -> String,
) {
    Text(stringResource(R.string.by_time_title), style = MaterialTheme.typography.titleSmall)
    segments.forEach { seg ->
        Row(Modifier.fillMaxWidth()) {
            Text(seg.segment.label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(0.7f))
            Text(
                seg.median?.let { formatValue(it) } ?: stringResource(R.string.segment_none),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(0.6f),
            )
            Text(stringResource(R.string.segment_count, seg.count), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun EmptyHint(res: Int) {
    Text(stringResource(res), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
}

private fun formatAmount(v: Double): String =
    if (v == v.toInt().toDouble()) v.toInt().toString() else String.format(java.util.Locale.getDefault(), "%.1f", v)

/** Editor for an insulin injection: dose FIXED at top, profile picker below, date/time. */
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
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(if (existing == null) R.string.insulin_add_bolus_short else R.string.insulin_edit_title),
                    modifier = Modifier.weight(1f),
                )
                androidx.compose.material3.IconButton(onClick = onDismiss) {
                    androidx.compose.material3.Icon(
                        Icons.Filled.Close,
                        contentDescription = stringResource(R.string.dialog_close),
                    )
                }
            }
        },
        text = {
            Column(Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = unitsText,
                    onValueChange = { unitsText = it; error = false },
                    label = { Text(stringResource(R.string.insulin_units_label)) },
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
                            Text(profileDisplayName(profile), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row {
                Button(onClick = {
                    val units = unitsText.trim().replace(',', '.').toDoubleOrNull()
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
@Composable
internal fun MealEditorDialog(
    existing: CarbMeal?,
    carbRatio: Double? = null,
    onSave: (existingId: java.util.UUID?, carbs: Double, kind: CarbKind, foodName: String?, at: Instant, protein: Double, fat: Double) -> Unit,
    onRecordAlcohol: (drink: org.universalcgm.core.model.AlcoholicDrink, carbsGrams: Double) -> Unit = { _, _ -> },
    onDismiss: () -> Unit,
    onDelete: ((java.util.UUID) -> Unit)? = null,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val english = org.universalcgm.core.database.currentLanguage(context) == "en"
    var tab by remember { mutableStateOf(0) }
    var carbsText by remember { mutableStateOf(existing?.carbsGrams?.let { formatAmount(it) } ?: "") }
    var kind by remember { mutableStateOf(existing?.kind ?: CarbKind.MEDIUM) }
    var foodName by remember { mutableStateOf(existing?.foodName) }
    var proteinText by remember { mutableStateOf(existing?.proteinGrams?.takeIf { it > 0 }?.let { formatAmount(it) } ?: "") }
    var fatText by remember { mutableStateOf(existing?.fatGrams?.takeIf { it > 0 }?.let { formatAmount(it) } ?: "") }
    var showMacros by remember {
        mutableStateOf(existing != null && (existing.proteinGrams > 0 || existing.fatGrams > 0))
    }
    var error by remember { mutableStateOf(false) }
    var date by remember { mutableStateOf(existing?.eatenAt?.atZone(ZoneId.systemDefault())?.toLocalDate() ?: LocalDate.now()) }
    var time by remember { mutableStateOf(existing?.eatenAt?.atZone(ZoneId.systemDefault())?.toLocalTime() ?: LocalTime.now().withSecond(0).withNano(0)) }
    var showDate by remember { mutableStateOf(false) }
    var showTime by remember { mutableStateOf(false) }

    // Selecting a product scales its per-100 g protein/fat to the entered carbs and
    // reveals the fields when the food needs a second injection (owner 2026-11-27).
    fun autoFillMacros() {
        val food = FoodCatalog.byName(foodName ?: return) ?: return
        if (FoodCatalog.isFatProteinFood(food)) showMacros = true
        val carbs = carbsText.trim().replace(',', '.').toDoubleOrNull() ?: return
        if (food.carbsPer100g <= 0 || carbs <= 0) return
        val portion = carbs / food.carbsPer100g
        if (food.proteinPer100g > 0) proteinText = formatAmount(portion * food.proteinPer100g)
        if (food.fatPer100g > 0) fatText = formatAmount(portion * food.fatPer100g)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(if (existing == null) R.string.carbs_add_button else R.string.carbs_edit_title),
                    modifier = Modifier.weight(1f),
                )
                androidx.compose.material3.IconButton(onClick = onDismiss) {
                    androidx.compose.material3.Icon(
                        Icons.Filled.Close,
                        contentDescription = stringResource(R.string.dialog_close),
                    )
                }
            }
        },
        text = {
            Column(Modifier.fillMaxWidth()) {
                // Owner request 2026-11-27: Еда | Алкоголь tabs live in the modal.
                androidx.compose.material3.TabRow(selectedTabIndex = tab) {
                    listOf(R.string.tab_meals, R.string.tab_alcohol).forEachIndexed { i, res ->
                        androidx.compose.material3.Tab(
                            selected = tab == i,
                            onClick = { tab = i },
                            text = { Text(stringResource(res), maxLines = 1) },
                        )
                    }
                }
                if (tab == 1) {
                    org.universalcgm.core.ui.AlcoholPickerSection(
                        english = english,
                        carbRatio = carbRatio,
                        onRecord = onRecordAlcohol,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    return@Column
                }
                // The FPU подсказка always on top (owner request 2026-11-27).
                run {
                    val proteinNow = proteinText.trim().replace(',', '.').toDoubleOrNull() ?: 0.0
                    val fatNow = fatText.trim().replace(',', '.').toDoubleOrNull() ?: 0.0
                    org.universalcgm.core.model.FatProteinInsulin.compute(proteinNow, fatNow, carbRatio)?.let { d ->
                        val us = if (d.units == d.units.toInt().toDouble()) "${d.units.toInt()}" else "%.1f".format(d.units)
                        Text(
                            if (english) {
                                "Protein & fat: +$us U after ${d.afterHours} h (≈${"%.0f".format(d.hiddenCarbsGrams)} g late carbs, extended over ${d.durationHours} h)"
                            } else {
                                "Белки и жиры: +$us ЕД через ${d.afterHours} ч (≈${"%.0f".format(d.hiddenCarbsGrams)} г поздних углеводов, продлённо за ${d.durationHours} ч)"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                        )
                    }
                }
                OutlinedTextField(
                    value = carbsText,
                    onValueChange = { carbsText = it; error = false },
                    label = { Text(stringResource(R.string.carbs_grams_label)) },
                    isError = error,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (error) {
                    Text(stringResource(R.string.carbs_grams_invalid), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                // Owner request 2026-11-27: protein & fat are HIDDEN by default; the
                // checkbox (or a second-injection food) reveals them.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = showMacros,
                            role = androidx.compose.ui.semantics.Role.Checkbox,
                            onValueChange = { showMacros = it },
                        ),
                ) {
                    androidx.compose.material3.Checkbox(checked = showMacros, onCheckedChange = null)
                    Text(stringResource(R.string.carbs_show_macros), style = MaterialTheme.typography.bodyMedium)
                }
                if (showMacros) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = proteinText,
                            onValueChange = { proteinText = it },
                            label = { Text(stringResource(R.string.carbs_protein_label)) },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = fatText,
                            onValueChange = { fatText = it },
                            label = { Text(stringResource(R.string.carbs_fat_label)) },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                // Owner request 2026-11-26: date and time stacked one under another.
                OutlinedButton(onClick = { showDate = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.editor_date, date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))))
                }
                OutlinedButton(onClick = { showTime = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.editor_time, time.format(DateTimeFormatter.ofPattern("HH:mm"))))
                }
                CarbKind.entries.forEach { k ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(selected = kind == k, role = Role.RadioButton, onClick = { kind = k; foodName = null }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = kind == k, onClick = null)
                        Text(kindDisplayLabel(k), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 8.dp))
                    }
                }
                // Owner request 2026-11-27 (owner's video): per-speed carb advice —
                // fast carbs go with protein/fat/fiber or intense workouts.
                Text(
                    stringResource(
                        when (kind) {
                            CarbKind.FAST -> R.string.carbs_hint_fast
                            CarbKind.MEDIUM -> R.string.carbs_hint_medium
                            CarbKind.SLOW -> R.string.carbs_hint_slow
                        },
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Text(
                    stringResource(R.string.carbs_food_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
                Column(Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                    FoodCatalog.all.forEach { food ->
                        val marked = FoodCatalog.isFatProteinFood(food)
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = foodName == food.name,
                                    role = Role.Button,
                                    onClick = { kind = food.kind; foodName = food.name; autoFillMacros() },
                                )
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                if (english) food.nameEn else food.name,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                                color = if (foodName == food.name) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            )
                            if (marked) {
                                Text(
                                    if (english) "P+F" else "БЖ",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.tertiary,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row {
                Button(onClick = {
                    val carbs = carbsText.trim().replace(',', '.').toDoubleOrNull()
                    if (carbs == null || carbs !in 1.0..500.0) {
                        error = true
                    } else {
                        val protein = proteinText.trim().replace(',', '.').toDoubleOrNull() ?: 0.0
                        val fat = fatText.trim().replace(',', '.').toDoubleOrNull() ?: 0.0
                        onSave(existing?.id, carbs, kind, foodName, date.atTime(time).atZone(ZoneId.systemDefault()).toInstant(), protein, fat)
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

/** The date picker used by both editors (same pattern as the glucose editor). */
@Composable
private fun DatePickerHost(initial: LocalDate, onPick: (LocalDate) -> Unit) {
    val todayUtcMs = remember { LocalDate.now().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }
    val picker = rememberDatePickerState(
        initialSelectedDateMillis = initial.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= todayUtcMs
        },
    )
    DatePickerDialog(
        onDismissRequest = { onPick(initial) },
        confirmButton = {
            TextButton(onClick = {
                picker.selectedDateMillis?.let { ms ->
                    onPick(Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate())
                } ?: onPick(initial)
            }) { Text(stringResource(R.string.editor_ok)) }
        },
        dismissButton = { TextButton(onClick = { onPick(initial) }) { Text(stringResource(R.string.editor_cancel)) } },
    ) { DatePicker(picker) }
}

@Composable
private fun TimePickerHost(initial: LocalTime, onPick: (LocalTime) -> Unit) {
    val picker = rememberTimePickerState(initialHour = initial.hour, initialMinute = initial.minute, is24Hour = true)
    AlertDialog(
        onDismissRequest = { onPick(initial) },
        text = { TimePicker(picker) },
        confirmButton = {
            TextButton(onClick = { onPick(LocalTime.of(picker.hour, picker.minute)) }) { Text(stringResource(R.string.editor_ok)) }
        },
        dismissButton = { TextButton(onClick = { onPick(initial) }) { Text(stringResource(R.string.editor_cancel)) } },
    )
}


/** Profile display name in the current app language (ru → name, en → nameEn). */
@Composable
internal fun profileDisplayName(profile: org.universalcgm.core.model.InsulinProfile): String {
    val context = androidx.compose.ui.platform.LocalContext.current
    return if (org.universalcgm.core.database.currentLanguage(context) == "en") profile.nameEn else profile.name
}

/** Carb kind label in the current app language. */
@Composable
internal fun kindDisplayLabel(kind: org.universalcgm.core.model.CarbKind): String {
    val context = androidx.compose.ui.platform.LocalContext.current
    return if (org.universalcgm.core.database.currentLanguage(context) == "en") kind.labelEn else kind.label
}


/**
 * The insulin dose calculator (owner request 2026-11-27): enter carbs → get units + when
 * to eat; or enter a mmol/L drop → get correction units. Uses the latest UK/ФЧИ
 * estimates or manual values.
 */
@Composable
internal fun BolusCalculatorTab(
    latestCarbRatio: Double?,
    latestIsfMgDl: Double?,
    currentGlucoseMgDl: Double?,
    trendMgDlPerMin: Double?,
    targetLowMgDl: Double,
    targetHighMgDl: Double,
    unit: org.universalcgm.core.model.GlucoseUnit,
    onCarbRatioChange: (Double) -> Unit,
    onIsfChange: (Double) -> Unit,
) {
    var carbsText by remember { mutableStateOf("") }
    var dropText by remember { mutableStateOf("") }
    var manualRatio by remember(latestCarbRatio) { mutableStateOf(latestCarbRatio?.let { "%.1f".format(it) } ?: "") }
    var manualIsf by remember(latestIsfMgDl) { mutableStateOf(latestIsfMgDl?.let { GlucoseFormat.value(it, unit) } ?: "") }

    val carbRatio = manualRatio.replace(',', '.').toDoubleOrNull() ?: latestCarbRatio ?: 0.0
    val isfMgDl = if (manualIsf.isNotBlank()) unit.toMgDl(manualIsf.replace(',', '.').toDoubleOrNull() ?: 0.0) else (latestIsfMgDl ?: 0.0)
    val targetMgDl = (targetLowMgDl + targetHighMgDl) / 2.0

    val foodResult = remember(carbsText, carbRatio, isfMgDl, currentGlucoseMgDl, trendMgDlPerMin, targetMgDl) {
        val carbs = carbsText.trim().replace(',', '.').toDoubleOrNull()
        if (carbs != null && carbs > 0 && carbRatio > 0) {
            org.universalcgm.core.model.BolusCalculator.calculate(
                carbsGrams = carbs,
                glucoseMgDl = currentGlucoseMgDl,
                carbRatioGPerUnit = carbRatio,
                isfMgDlPerUnit = isfMgDl,
                targetMgDl = targetMgDl,
                trendMgDlPerMin = trendMgDlPerMin,
            )
        } else null
    }

    val correctionResult = remember(dropText, isfMgDl) {
        val drop = dropText.trim().replace(',', '.').toDoubleOrNull()
        if (drop != null && drop > 0 && isfMgDl > 0) {
            org.universalcgm.core.model.BolusCalculator.correctionUnits(drop, isfMgDl)
        } else null
    }

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.calc_title), style = MaterialTheme.typography.titleMedium)

        // UK and ФЧИ (editable, defaults from the estimators)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = manualRatio,
                onValueChange = { manualRatio = it; it.toDoubleOrNull()?.let(onCarbRatioChange) },
                label = { Text(stringResource(R.string.calc_carb_ratio)) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal),
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = manualIsf,
                onValueChange = { manualIsf = it; unit.toMgDl(it.replace(',', '.').toDoubleOrNull() ?: 0.0).let(onIsfChange) },
                label = { Text(stringResource(R.string.calc_isf, unitLabel(unit))) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal),
                modifier = Modifier.weight(1f),
            )
        }

        HorizontalDivider()

        // Food calculator
        Text(stringResource(R.string.calc_food_title), style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = carbsText,
            onValueChange = { carbsText = it },
            label = { Text(stringResource(R.string.carbs_grams_label)) },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth(),
        )
        foodResult?.let { r ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "${r.units}".let { if (it.endsWith(".0")) it.dropLast(2) else it } + " ЕД",
                        style = MaterialTheme.typography.displayLarge,
                    )
                    if (r.correctionUnits > 0.5) {
                        Text(
                            stringResource(R.string.calc_food_breakdown,
                                "%.1f".format(r.foodUnits), "%.1f".format(r.correctionUnits)),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Text(r.adviceText, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }

        HorizontalDivider()

        // Correction calculator
        Text(stringResource(R.string.calc_corr_title), style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = dropText,
            onValueChange = { dropText = it },
            label = { Text(stringResource(R.string.calc_drop_label, unitLabel(unit))) },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth(),
        )
        correctionResult?.let { units ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        "${units}".let { if (it.endsWith(".0")) it.dropLast(2) else it } + " ЕД",
                        style = MaterialTheme.typography.displayLarge,
                    )
                }
            }
        }
    }
}
