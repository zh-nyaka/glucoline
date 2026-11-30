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
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.universalcgm.core.model.CarbMeal
import org.universalcgm.core.model.InsulinDose
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.TimeOfDaySegments
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.ui.TimeFormat
import org.universalcgm.core.ui.unitLabel
import java.time.Instant
import java.time.ZoneId
import org.universalcgm.core.model.parseDecimal
import org.universalcgm.core.model.formatAmount
import org.universalcgm.core.model.CoefficientEstimates

/**
 * The «Соотношение» tab (owner 2026-11-26): carb-ratio and ISF statistics by segment,
 * with a table per time-of-day segment.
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
    val isf1800 = remember(doses, now) { CoefficientEstimates.isf1800(doses, now) }
    val isfAuto = customIsf ?: isf1800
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
            val v = isfText.parseDecimal()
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
