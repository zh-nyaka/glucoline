package org.universalcgm.features.dashboard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.universalcgm.core.charts.TimeWindow
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.QualityStatus
import org.universalcgm.core.model.TrendDirection
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.ui.NoLiveDataBanner
import org.universalcgm.core.ui.ScreenScaffold
import org.universalcgm.core.ui.SourceGlyph
import org.universalcgm.core.ui.SourceTag
import org.universalcgm.core.ui.StatusCard
import org.universalcgm.core.ui.StatusKind
import org.universalcgm.core.ui.TimeFormat
import org.universalcgm.core.ui.ageText
import org.universalcgm.core.ui.seriesColor
import org.universalcgm.core.ui.sourceLabel
import org.universalcgm.core.ui.unitLabel

@Composable
fun DashboardScreen(viewModel: DashboardViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    ScreenScaffold(title = stringResource(R.string.dashboard_title)) { padding ->
        val s = state ?: return@ScreenScaffold
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            NoLiveDataBanner()
            if (s.demoMode) {
                StatusCard(
                    title = stringResource(R.string.demo_mode_title),
                    kind = StatusKind.WARNING,
                    message = stringResource(R.string.demo_mode_body),
                )
            }
            LatestCgmCard(s)
            LatestManualCard(s)
            Text(stringResource(R.string.window_label), style = MaterialTheme.typography.labelLarge)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                TimeWindow.entries.forEachIndexed { i, w ->
                    SegmentedButton(
                        selected = s.window == w,
                        onClick = { viewModel.selectWindow(w) },
                        shape = SegmentedButtonDefaults.itemShape(i, TimeWindow.entries.size),
                    ) { Text(windowLabel(w)) }
                }
            }
            SourceChips(s, viewModel::toggleSource)
            GlucoseChart(s.chart, s.window)
            SummaryCardsRow(s)
            Legend(s)
        }
    }
}

@Composable
private fun LatestCgmCard(s: DashboardUiState) {
    val m = s.latestCgm ?: return
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(R.string.latest_cgm_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            val value = GlucoseFormat.value(m.valueMgDl, s.unit)
            val unit = unitLabel(s.unit)
            val time = TimeFormat.dateTime(m.measuredAt)
            val age = ageText(m.measuredAt, s.now)
            val description = stringResource(R.string.latest_cgm_description, value, unit, time, age)
            Column(Modifier.clearAndSetSemantics { contentDescription = description }) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(value, style = MaterialTheme.typography.displayMedium)
                    s.cgmTrend?.let {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            TrendDirection.arrowGlyph(it),
                            style = MaterialTheme.typography.displayMedium,
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(unit, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 8.dp))
                }
                Text("$time · $age", style = MaterialTheme.typography.bodyLarge)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                SourceTag(MeasurementSource.CGM, long = true)
                Text(
                    stringResource(
                        if (m.qualityStatus == QualityStatus.UNCALIBRATED) {
                            R.string.latest_cgm_uncalibrated
                        } else {
                            R.string.latest_cgm_unverified
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun LatestManualCard(s: DashboardUiState) {    val m = s.latestManual
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(R.string.latest_manual_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            if (m == null) {
                Text(stringResource(R.string.latest_manual_none), style = MaterialTheme.typography.bodyMedium)
                return@Column
            }
            val value = GlucoseFormat.value(m.valueMgDl, s.unit)
            val unit = unitLabel(s.unit)
            val time = TimeFormat.dateTime(m.measuredAt)
            val age = ageText(m.measuredAt, s.now)
            val description = stringResource(R.string.latest_manual_description, value, unit, time, age)
            Column(Modifier.clearAndSetSemantics { contentDescription = description }) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(value, style = MaterialTheme.typography.displayMedium)
                    Spacer(Modifier.width(8.dp))
                    Text(unit, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 8.dp))
                }
                Text("$time · $age", style = MaterialTheme.typography.bodyLarge)
            }
            SourceTag(MeasurementSource.MANUAL_METER, long = true)
            Text(stringResource(R.string.latest_manual_not_cgm), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourceChips(s: DashboardUiState, onToggle: (MeasurementSource) -> Unit) {
    Text(stringResource(R.string.sources_label), style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (source in MeasurementSource.entries) {
            val enabled = when (source) {
                MeasurementSource.MANUAL_METER -> true
                MeasurementSource.DEMO -> s.demoMode
                MeasurementSource.CGM -> true
            }
            if (source == MeasurementSource.DEMO && !s.demoMode) continue
            val selected = enabled && source in s.selectedSources
            FilterChip(
                selected = selected,
                enabled = enabled,
                onClick = { onToggle(source) },
                label = {
                    Text(sourceLabel(source))
                },
                leadingIcon = {
                    if (selected) Icon(Icons.Filled.Check, null, Modifier.size(18.dp)) else SourceGlyph(source, seriesColor(source))
                },
            )
        }
    }
}

/** Two cards under the chart: the TIR ring and the sensor wear countdown (owner request). */
@Composable
private fun SummaryCardsRow(s: DashboardUiState) {
    if (s.timeInRange == null && s.sensorWear == null) return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        TirRingCard(s, Modifier.weight(1f))
        SensorWearCard(s, Modifier.weight(1f))
    }
}

@Composable
private fun TirRingCard(s: DashboardUiState, modifier: Modifier = Modifier) {
    val tir = s.timeInRange ?: return
    Card(modifier) {
        Column(
            Modifier.fillMaxWidth().padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(Modifier.size(96.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
                val track = MaterialTheme.colorScheme.surfaceVariant
                val arc = MaterialTheme.colorScheme.primary
                androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                    val stroke = 10.dp.toPx()
                    val arcSize = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke)
                    val topLeft = androidx.compose.ui.geometry.Offset(stroke / 2, stroke / 2)
                    drawArc(
                        color = track,
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round),
                        size = arcSize,
                        topLeft = topLeft,
                    )
                    drawArc(
                        color = arc,
                        startAngle = -90f,
                        sweepAngle = 360f * tir.inRangePercent / 100f,
                        useCenter = false,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round),
                        size = arcSize,
                        topLeft = topLeft,
                    )
                }
                Text("${tir.inRangePercent}%", style = MaterialTheme.typography.titleLarge)
            }
            Text(stringResource(R.string.tir_card_label), style = MaterialTheme.typography.labelMedium)
            Text(
                stringResource(R.string.tir_card_detail, tir.belowPercent, tir.abovePercent),
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

@Composable
private fun SensorWearCard(s: DashboardUiState, modifier: Modifier = Modifier) {
    val wear = s.sensorWear ?: return
    Card(modifier) {
        Column(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(stringResource(R.string.sensor_card_title), style = MaterialTheme.typography.labelMedium)
            if (wear.remainingMinutes > 0) {
                val days = wear.remainingMinutes / 1440
                val hours = (wear.remainingMinutes % 1440) / 60
                val text = if (days > 0) "$days д $hours ч" else "$hours ч"
                Text(stringResource(R.string.sensor_card_left), style = MaterialTheme.typography.labelMedium)
                Text(text, style = MaterialTheme.typography.titleLarge)
            } else {
                Text(stringResource(R.string.sensor_card_expired), style = MaterialTheme.typography.titleLarge)
            }
        }
    }
}

@Composable
private fun Legend(s: DashboardUiState) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        s.chart.series.filter { it.pointCount > 0 }.forEach { SourceTag(it.source, long = true) }
        if (s.chart.gaps.isNotEmpty()) Text(stringResource(R.string.legend_gap), style = MaterialTheme.typography.labelMedium)
        if ((s.window == TimeWindow.D7 || s.window == TimeWindow.D30) && s.chart.series.any { it.aggregated && it.pointCount > 0 }) {
            Text(stringResource(R.string.legend_aggregated), style = MaterialTheme.typography.labelMedium)
        }
    }
}
