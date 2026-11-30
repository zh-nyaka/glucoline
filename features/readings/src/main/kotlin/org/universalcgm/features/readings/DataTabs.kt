@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package org.universalcgm.features.readings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.universalcgm.core.model.CarbMeal
import org.universalcgm.core.model.InsulinCatalog
import org.universalcgm.core.model.InsulinDose
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.ui.TimeFormat
import java.time.Instant
import org.universalcgm.core.model.formatAmount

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
