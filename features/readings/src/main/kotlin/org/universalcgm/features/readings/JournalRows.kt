package org.universalcgm.features.readings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import org.universalcgm.core.database.currentLanguage
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.InsulinCatalog
import org.universalcgm.core.model.displayLabel
import org.universalcgm.core.model.formatAmount
import org.universalcgm.core.ui.ColorDot
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.ui.TimeFormat
import org.universalcgm.core.ui.TreatmentColors
import org.universalcgm.core.ui.sourceLabel
import org.universalcgm.core.ui.unitLabel
import java.time.Instant

/**
 * One feed row (owner request 2026-11-30): the colored dot says WHAT it is (teal glucose,
 * red short / blue long insulin, amber/lime/olive carbs, workout), then the value, a
 * detail line and the time. Tap = edit.
 */
@Composable
internal fun JournalRow(
    entry: JournalEntry,
    unit: GlucoseUnit,
    now: Instant,
    /** Why this record looks wrong (owner request 2026-12-01: shown in red); empty = fine. */
    warnings: List<String> = emptyList(),
    onClick: () -> Unit,
) {
    val english = currentLanguage(LocalContext.current) == "en"
    when (entry) {
        is JournalEntry.Glucose -> {
            val m = entry.measurement
            val value = GlucoseFormat.value(m.valueMgDl, unit)
            RowFrame(
                dot = MaterialTheme.colorScheme.primary,
                title = "$value ${unitLabel(unit)}",
                detail = sourceLabel(m.sourceType) + (m.note?.let { " · $it" } ?: ""),
                at = m.measuredAt,
                description = stringResource(R.string.readings_item_description, value, unitLabel(unit), TimeFormat.time(m.measuredAt), sourceLabel(m.sourceType)) +
                    (m.note?.let { ", $it" } ?: ""),
                warnings = warnings,
                onClick = onClick,
            )
        }
        is JournalEntry.Insulin -> {
            val dose = entry.dose
            val profile = InsulinCatalog.byId(dose.profileId)
            val name = profile?.let { profileDisplayName(it) } ?: dose.profileId
            val endAt = dose.injectedAt.plusSeconds(((profile?.delayMinutes ?: 0) + (profile?.durationMinutes ?: 0)) * 60L)
            val peakAt = dose.injectedAt.plusSeconds(((profile?.delayMinutes ?: 0) + (profile?.peakMinutes ?: 0)) * 60L)
            val active = endAt > now
            RowFrame(
                dot = profile?.let(TreatmentColors::insulin) ?: MaterialTheme.colorScheme.outline,
                title = "${formatAmount(dose.units)} ${stringResource(R.string.insulin_unit_short)} · $name",
                detail = "${stringResource(R.string.peak_at)} ${TimeFormat.time(peakAt)} · ${stringResource(R.string.until)} ${TimeFormat.time(endAt)}" +
                    if (active) " · ${stringResource(R.string.journal_active)}" else "",
                detailColor = if (active) MaterialTheme.colorScheme.primary else null,
                at = dose.injectedAt,
                warnings = warnings,
                onClick = onClick,
            )
        }
        is JournalEntry.Meal -> {
            val meal = entry.meal
            RowFrame(
                dot = TreatmentColors.carbs(meal.kind),
                title = "${formatAmount(meal.carbsGrams)} ${stringResource(R.string.carbs_unit)} · ${kindDisplayLabel(meal.kind)}",
                detail = meal.foodName,
                at = meal.eatenAt,
                warnings = warnings,
                onClick = onClick,
            )
        }
        is JournalEntry.Training -> {
            val w = entry.workout
            RowFrame(
                dot = MaterialTheme.colorScheme.tertiary,
                title = stringResource(R.string.workout_row, w.type.displayLabel(english).replaceFirstChar { it.uppercase() }, w.durationMinutes),
                detail = null,
                at = w.at,
                warnings = warnings,
                onClick = onClick,
            )
        }
    }
}

@Composable
private fun RowFrame(
    dot: Color,
    title: String,
    detail: String?,
    at: Instant,
    onClick: () -> Unit,
    detailColor: Color? = null,
    description: String? = null,
    warnings: List<String> = emptyList(),
) {
    val suspect = warnings.isNotEmpty()
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .let { m ->
                if (description != null) {
                    m.clearAndSetSemantics { contentDescription = (listOf(description) + warnings).joinToString(". ") }
                } else m
            }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ColorDot(dot, Modifier.padding(end = 12.dp), size = 12.dp)
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = if (suspect) MaterialTheme.colorScheme.error else Color.Unspecified,
            )
            detail?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = detailColor ?: MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            warnings.forEach {
                Text("⚠ $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
        Text(
            TimeFormat.time(at),
            style = MaterialTheme.typography.titleSmall,
            color = if (suspect) MaterialTheme.colorScheme.error else Color.Unspecified,
        )
    }
    HorizontalDivider()
}
