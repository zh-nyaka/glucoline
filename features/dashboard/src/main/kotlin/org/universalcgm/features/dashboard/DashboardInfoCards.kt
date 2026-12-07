@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package org.universalcgm.features.dashboard
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * The sensor-wear countdown card and the action-curve legend (owner requests
 * 2026-11-25/26).
 */
@Composable
internal fun SensorWearCard(s: DashboardUiState, modifier: Modifier = Modifier) {
    val wear = s.sensorWear ?: return
    // «д»/«ч» are Cyrillic short units — the English locale gets d/h (owner 2026-12-07).
    val english = org.universalcgm.core.database.currentLanguage(
        androidx.compose.ui.platform.LocalContext.current,
    ) == "en"
    val dayUnit = if (english) "d" else "д"
    val hourUnit = if (english) "h" else "ч"
    Card(modifier) {
        Column(
            Modifier.fillMaxSize().padding(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(stringResource(R.string.sensor_card_title), style = MaterialTheme.typography.labelSmall, maxLines = 1)
            if (wear.remainingMinutes > 0) {
                val days = wear.remainingMinutes / 1440
                val hours = (wear.remainingMinutes % 1440) / 60
                val text = if (days > 0) "$days $dayUnit $hours $hourUnit" else "$hours $hourUnit"
                Text(text, style = MaterialTheme.typography.titleLarge, maxLines = 1)
                Text(stringResource(R.string.sensor_card_left), style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center, maxLines = 1)
            } else {
                Text(stringResource(R.string.sensor_card_expired), style = MaterialTheme.typography.titleMedium, maxLines = 1)
            }
        }
    }
}

/**
 * The compact color legend (owner request 2026-11-26: no data lines under the chart —
 * the lists live in «Данные»; here only WHICH COLOR MEANS WHAT: one dot + label per
 * distinct curve color in the window).
 */
@Composable
internal fun CurveLegend(curves: List<org.universalcgm.core.charts.ActivityCurve>) {
    if (curves.isEmpty()) return
    val entries = curves
        .groupBy { it.family to it.colorIndex }
        .entries
        .sortedBy { it.key.first.ordinal * 100 + it.key.second }
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        entries.forEach { (_, group) ->
            val curve = group.first()
            val palette = if (curve.family == org.universalcgm.core.charts.CurveFamily.CARBS) CarbCurveColors else InsulinCurveColors
            val color = palette[curve.colorIndex % palette.size]
            val label = if (curve.family == org.universalcgm.core.charts.CurveFamily.CARBS) {
                stringResource(R.string.legend_carbs, kindLabel(org.universalcgm.core.model.CarbKind.entries[curve.colorIndex]))
            } else {
                curve.name
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(
                    Modifier
                        .size(10.dp)
                        .background(color, androidx.compose.foundation.shape.CircleShape),
                )
                Text(label, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
