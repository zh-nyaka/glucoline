package org.universalcgm.features.settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.universalcgm.core.model.CarbKind
import org.universalcgm.core.model.InsulinCatalog
import org.universalcgm.core.ui.ColorDot
import org.universalcgm.core.ui.TreatmentColors

/** What every color means — the same colors on the chart, in «Журнал» and the dialogs. */
@Composable
internal fun ColorLegendSection() {
    Section(stringResource(R.string.legend_title))
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        LegendRow(listOf(MaterialTheme.colorScheme.primary), stringResource(R.string.legend_glucose))
        LegendRow(listOf(MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)), stringResource(R.string.legend_target))
        LegendRow(
            InsulinCatalog.all.filter { it.kind.bolus }.take(3).map(TreatmentColors::insulin),
            stringResource(R.string.legend_short_insulin),
        )
        LegendRow(
            InsulinCatalog.all.filter { !it.kind.bolus }.take(3).map(TreatmentColors::insulin),
            stringResource(R.string.legend_long_insulin),
        )
        CarbKind.entries.forEach { k ->
            LegendRow(listOf(TreatmentColors.carbs(k)), stringResource(carbLabel(k)))
        }
        LegendRow(listOf(MaterialTheme.colorScheme.tertiary), stringResource(R.string.legend_workout))
    }
}

private fun carbLabel(k: CarbKind) = when (k) {
    CarbKind.FAST -> R.string.legend_carbs_fast
    CarbKind.MEDIUM -> R.string.legend_carbs_medium
    CarbKind.SLOW -> R.string.legend_carbs_slow
}

@Composable
private fun LegendRow(colors: List<Color>, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.padding(end = 10.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            colors.forEach { ColorDot(it) }
        }
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}
