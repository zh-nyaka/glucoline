package org.universalcgm.features.dashboard

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.universalcgm.core.charts.TimeWindow
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.TrendDirection
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.ui.ScreenScaffold
import org.universalcgm.core.ui.SourceTag
import org.universalcgm.core.ui.StatusCard
import org.universalcgm.core.ui.StatusKind
import org.universalcgm.core.ui.TimeFormat
import org.universalcgm.core.ui.unitLabel
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The main screen (owner redesign 2026-11-26): ONLY what is about glucose or a malfunction —
 * the latest value with its time, the chart (colored window chips, calendar arrows, drag
 * panning), the time-in-range / sensor-lifetime / scan cards in ONE equal-height row, and
 * the research extras ([rowCard], [belowCards]). No banners, legends or explanations.
 */
@Composable
fun DashboardScreen(
    viewModel: DashboardViewModel,
    /** Research builds put the «Сканировать датчик» card here — third in the row. */
    rowCard: @Composable RowScope.() -> Unit = {},
    /** Research builds put the «Забыть датчик» control here, under the cards. */
    belowCards: @Composable () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var showInsulinDialog by remember { mutableStateOf(false) }
    ScreenScaffold(title = stringResource(R.string.dashboard_title)) { padding ->
        val s = state ?: return@ScreenScaffold
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (s.demoMode) {
                StatusCard(
                    title = stringResource(R.string.demo_mode_title),
                    kind = StatusKind.WARNING,
                    message = stringResource(R.string.demo_mode_body),
                )
            }
            LatestValueCard(s)
            WindowBar(s, viewModel)
            GlucoseChart(s.chart, s.window, onPanMillis = viewModel::panChartBy, insulin = s.insulin)
            // Insulin block (owner feature 2026-11-26): record an injection, see every
            // still-acting insulin with its peak and end.
            if (viewModel.insulinEnabled()) {
                OutlinedButton(onClick = { showInsulinDialog = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.insulin_add_button))
                }
                ActiveInsulinLines(s, viewModel::deleteInsulinDose)
            }
            SummaryRow(s, rowCard)
            belowCards()
        }
    }
    if (showInsulinDialog) {
        InsulinDialog(
            defaultId = viewModel.defaultInsulinId(),
            onSave = { profileId, units ->
                viewModel.addInsulinDose(profileId, units)
                showInsulinDialog = false
            },
            onDismiss = { showInsulinDialog = false },
        )
    }
}

/** The one latest value (CGM or finger-stick, whichever is newer) with its time — no badges. */
@Composable
private fun LatestValueCard(s: DashboardUiState) {
    val m = listOfNotNull(s.latestCgm, s.latestManual).maxByOrNull { it.measuredAt } ?: return
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val value = GlucoseFormat.value(m.valueMgDl, s.unit)
            val unit = unitLabel(s.unit)
            val time = TimeFormat.dateTime(m.measuredAt)
            val description = stringResource(R.string.latest_value_description, value, unit, time)
            Column(Modifier.clearAndSetSemantics { contentDescription = description }) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(value, style = MaterialTheme.typography.displayMedium)
                    if (m.sourceType == MeasurementSource.CGM) {
                        s.cgmTrend?.let {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                TrendDirection.arrowGlyph(it),
                                style = MaterialTheme.typography.displayMedium,
                                modifier = Modifier.padding(bottom = 8.dp),
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(unit, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 8.dp))
                }
                Text(time, style = MaterialTheme.typography.bodyLarge)
            }
            SourceTag(m.sourceType, long = true)
        }
    }
}

/** Calendar arrows + colored period chips: selected is marked by COLOR only, no checkmark. */
@Composable
private fun WindowBar(s: DashboardUiState, viewModel: DashboardViewModel) {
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
                    style = MaterialTheme.typography.labelMedium,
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
    if (s.chartPanned) {
        TextButton(onClick = viewModel::resetChartToNow) {
            Text(stringResource(R.string.chart_back_to_now))
        }
    }
}

/** TIR + sensor lifetime + the research scan card — one row, equal height. */
@Composable
private fun SummaryRow(s: DashboardUiState, rowCard: @Composable RowScope.() -> Unit) {
    if (s.timeInRange == null && s.sensorWear == null) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) { rowCard() }
        return
    }
    Row(
        Modifier.fillMaxWidth().height(140.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TirRingCard(s, Modifier.weight(1f))
        SensorWearCard(s, Modifier.weight(1f))
        rowCard()
    }
}

@Composable
private fun TirRingCard(s: DashboardUiState, modifier: Modifier = Modifier) {
    val tir = s.timeInRange ?: return
    Card(modifier) {
        Column(
            Modifier.fillMaxSize().padding(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Box(Modifier.size(60.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
                val track = MaterialTheme.colorScheme.surfaceVariant
                val arc = MaterialTheme.colorScheme.primary
                androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                    val stroke = 8.dp.toPx()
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
                Text("${tir.inRangePercent}%", style = MaterialTheme.typography.titleSmall)
            }
            Text(stringResource(R.string.tir_card_label), style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
            Text(
                stringResource(R.string.tir_card_detail, tir.belowPercent, tir.abovePercent),
                style = MaterialTheme.typography.labelSmall,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun SensorWearCard(s: DashboardUiState, modifier: Modifier = Modifier) {
    val wear = s.sensorWear ?: return
    Card(modifier) {
        Column(
            Modifier.fillMaxSize().padding(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.sensor_card_title), style = MaterialTheme.typography.labelSmall)
            if (wear.remainingMinutes > 0) {
                val days = wear.remainingMinutes / 1440
                val hours = (wear.remainingMinutes % 1440) / 60
                val text = if (days > 0) "$days д $hours ч" else "$hours ч"
                Text(text, style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.sensor_card_left), style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
            } else {
                Text(stringResource(R.string.sensor_card_expired), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

/**
 * One compact line per still-acting injection: insulin, dose, peak time, end time, with a
 * delete control (owner feature 2026-11-26: "видно как долго он будет ещё работать и когда
 * ждать пик действия").
 */
@Composable
private fun ActiveInsulinLines(s: DashboardUiState, onDelete: (java.util.UUID) -> Unit) {
    s.activeInsulin.forEach { dose ->
        val profile = org.universalcgm.core.model.InsulinCatalog.byId(dose.profileId) ?: return@forEach
        val peakAt = dose.injectedAt.plusSeconds(((profile.delayMinutes + profile.peakMinutes) * 60L))
        val endAt = dose.injectedAt.plusSeconds(((profile.delayMinutes + profile.durationMinutes) * 60L))
        val unitsLabel = if (dose.units == dose.units.toInt().toDouble()) {
            "${dose.units.toInt()}"
        } else {
            String.format(java.util.Locale.getDefault(), "%.1f", dose.units)
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(
                    R.string.insulin_line,
                    profile.name,
                    unitsLabel,
                    TimeFormat.time(peakAt),
                    TimeFormat.time(endAt),
                ),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            androidx.compose.material3.IconButton(onClick = { onDelete(dose.id) }) {
                androidx.compose.material3.Icon(
                    androidx.compose.material.icons.Icons.Filled.Close,
                    contentDescription = stringResource(R.string.insulin_delete),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/** Records an injection: insulin picker (grouped by kind) + dose in units. */
@Composable
private fun InsulinDialog(
    defaultId: String?,
    onSave: (profileId: String, units: Double) -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedId by remember { mutableStateOf(defaultId ?: "aspart") }
    var unitsText by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.insulin_dialog_title)) },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                org.universalcgm.core.model.InsulinKind.entries.forEach { kind ->
                    Text(
                        stringResource(insulinKindLabel(kind)),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    org.universalcgm.core.model.InsulinCatalog.all.filter { it.kind == kind }.forEach { profile ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = selectedId == profile.id,
                                    role = androidx.compose.ui.semantics.Role.RadioButton,
                                    onClick = { selectedId = profile.id },
                                )
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = selectedId == profile.id, onClick = null)
                            Spacer(Modifier.width(8.dp))
                            Text(profile.name, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = unitsText,
                    onValueChange = {
                        unitsText = it
                        error = false
                    },
                    label = { Text(stringResource(R.string.insulin_units_label)) },
                    isError = error,
                    singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (error) {
                    Text(stringResource(R.string.insulin_units_invalid), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val units = unitsText.trim().replace(',', '.').toDoubleOrNull()
                if (units == null || units !in 0.1..100.0) {
                    error = true
                } else {
                    onSave(selectedId, units)
                }
            }) { Text(stringResource(R.string.insulin_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.insulin_cancel)) }
        },
    )
}

private fun insulinKindLabel(kind: org.universalcgm.core.model.InsulinKind): Int = when (kind) {
    org.universalcgm.core.model.InsulinKind.RAPID -> R.string.insulin_kind_rapid
    org.universalcgm.core.model.InsulinKind.SHORT -> R.string.insulin_kind_short
    org.universalcgm.core.model.InsulinKind.INTERMEDIATE -> R.string.insulin_kind_intermediate
    org.universalcgm.core.model.InsulinKind.LONG -> R.string.insulin_kind_long
}
