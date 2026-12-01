@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package org.universalcgm.features.dashboard
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.universalcgm.core.charts.TimeWindow
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.TrendDirection
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.ui.SourceTag
import org.universalcgm.core.ui.TimeFormat
import org.universalcgm.core.ui.unitLabel
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The dashboard's value cards: latest value, window/source bar, the summary row
 * with the TIR ring and sensor wear, and the action-curve legend.
 */
/** The one latest value (CGM or finger-stick, whichever is newer) with its time — no badges. */
@Composable
internal fun LatestValueCard(s: DashboardUiState) {
    val m = listOfNotNull(s.latestCgm, s.latestManual).maxByOrNull { it.measuredAt } ?: return
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val value = GlucoseFormat.value(m.valueMgDl, s.unit)
            val unit = unitLabel(s.unit)
            val time = TimeFormat.dateTime(m.measuredAt)
            val description = stringResource(R.string.latest_value_description, value, unit, time)
            // Owner request 2026-11-26: compact — value, unit, time and trend on ONE line.
            Row(
                verticalAlignment = Alignment.Bottom,
                modifier = Modifier.clearAndSetSemantics { contentDescription = description },
            ) {
                Text(value, style = MaterialTheme.typography.headlineLarge)
                Text(" $unit", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(bottom = 4.dp))
                if (m.sourceType == MeasurementSource.CGM) {
                    s.cgmTrend?.let {
                        Text(" " + TrendDirection.arrowGlyph(it), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 2.dp))
                    }
                }
                Spacer(Modifier.weight(1f))
                Text(time, style = MaterialTheme.typography.titleSmall)
            }
            SourceTag(m.sourceType, long = true)
            // Owner request 2026-12-01: where it is heading with the recorded insulin and food.
            forecastLine(s)?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** «прогноз: через 1 ч ~6,8, через 2 ч ~7,4 ммоль/л» from [DashboardUiState.forecast]; null without one. */
@Composable
private fun forecastLine(s: DashboardUiState): String? {
    if (s.forecast.isEmpty()) return null
    val parts = listOf(60L, 120L).mapNotNull { min ->
        s.forecast.firstOrNull { it.first == s.now.plusSeconds(min * 60) }?.let { min to it.second }
    }.ifEmpty { return null }
    val english = org.universalcgm.core.database.currentLanguage(androidx.compose.ui.platform.LocalContext.current) == "en"
    val values = parts.joinToString(", ") { (min, mg) ->
        (if (english) "in ${min / 60} h ~" else "через ${min / 60} ч ~") + GlucoseFormat.value(mg, s.unit)
    }
    return (if (english) "forecast: " else "прогноз: ") + values + " " + unitLabel(s.unit)
}

/** Calendar arrows + colored period chips: selected is marked by COLOR only, no checkmark. */
@Composable
internal fun WindowBar(s: DashboardUiState, viewModel: DashboardViewModel) {
    val zone = ZoneId.systemDefault()
    val dateLabel = DateTimeFormatter.ofPattern("d MMMM").withZone(zone).format(
        if (s.chartPanned) s.chart.end else s.now,
    )
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = { viewModel.pageChart(forward = false) }) {
            Icon(Icons.Filled.KeyboardArrowLeft, contentDescription = stringResource(R.string.chart_page_back))
        }
        Text(
            dateLabel,
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        IconButton(onClick = { viewModel.pageChart(forward = true) }) {
            Icon(Icons.Filled.KeyboardArrowRight, contentDescription = stringResource(R.string.chart_page_forward))
        }
    }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        TimeWindow.entries.forEach { w ->
            val selected = s.window == w
            val label = windowLabel(w)
            Box(
                Modifier
                    .weight(1f)
                    .height(36.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(
                        if (selected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.surfaceVariant,
                    )
                    .clickable { viewModel.selectWindow(w) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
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

/**
 * TIR on the left; the scan card and the sensor-lifetime card stacked one under another
 * next to it (owner request 2026-11-26).
 */
@Composable
internal fun SummaryRow(s: DashboardUiState, rowCard: @Composable () -> Unit) {
    if (s.timeInRange == null && s.sensorWear == null) {
        rowCard()
        return
    }
    Row(
        Modifier.fillMaxWidth().height(150.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TirRingCard(s, Modifier.weight(1f).fillMaxHeight())
        Column(
            Modifier.weight(1f).fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.weight(1f)) { rowCard() }
            SensorWearCard(s, Modifier.weight(1f))
        }
    }
}

@Composable
internal fun TirRingCard(s: DashboardUiState, modifier: Modifier = Modifier) {
    val tir = s.timeInRange ?: return
    Card(modifier) {
        Column(
            Modifier.fillMaxSize().padding(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(Modifier.size(44.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
                val track = MaterialTheme.colorScheme.surfaceVariant
                val arc = MaterialTheme.colorScheme.primary
                androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                    val stroke = 7.dp.toPx()
                    val arcSize = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke)
                    val topLeft = androidx.compose.ui.geometry.Offset(stroke / 2, stroke / 2)
                    drawArc(
                        color = track,
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(
                            width = stroke,
                            cap = androidx.compose.ui.graphics.StrokeCap.Round,
                        ),
                        size = arcSize,
                        topLeft = topLeft,
                    )
                    drawArc(
                        color = arc,
                        startAngle = -90f,
                        sweepAngle = 360f * tir.inRangePercent / 100f,
                        useCenter = false,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(
                            width = stroke,
                            cap = androidx.compose.ui.graphics.StrokeCap.Round,
                        ),
                        size = arcSize,
                        topLeft = topLeft,
                    )
                }
                Text("${tir.inRangePercent}%", style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
            Text(
                stringResource(R.string.tir_card_label),
                style = MaterialTheme.typography.labelSmall,
                textAlign = TextAlign.Center,
                maxLines = 1,
            )
            Text(
                stringResource(R.string.tir_card_detail, tir.belowPercent, tir.abovePercent),
                style = MaterialTheme.typography.labelSmall,
                textAlign = TextAlign.Center,
                maxLines = 1,
            )
            s.hbA1c?.let {
                Text(
                    stringResource(R.string.hba1c_card, it),
                    style = MaterialTheme.typography.labelSmall,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
