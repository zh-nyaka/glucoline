@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package org.universalcgm.features.dashboard

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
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
import org.universalcgm.core.model.BasalRateTest
import org.universalcgm.core.model.GlucoseUnit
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
    /** Research builds put the «Сканировать датчик» card here — beside the TIR ring. */
    rowCard: @Composable () -> Unit = {},
    /** Research builds put the «Забыть датчик» control here, under the cards. */
    belowCards: @Composable () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var insulinDialog by remember { mutableStateOf<InsulinDialogRequest?>(null) }
    var carbDialog by remember { mutableStateOf(false) }
    var workoutDialog by remember { mutableStateOf(false) }
    var ketoneDialog by remember { mutableStateOf(false) }
    var basalTestResult by remember { mutableStateOf<org.universalcgm.core.model.BasalRateTest.Result?>(null) }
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
            // Owner request 2026-11-26: the meal-timing hint banner (rule of 15 / the
            // pre-bolus wait ladder) — one slim line, only with fresh CGM data.
            // Owner request 2026-11-28: the ketoacidosis banner sits ABOVE it — ketones
            // outrank meal timing.
            s.ketoneAdvice?.let { ketone ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        ketone.text,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            if (s.advice.kind != org.universalcgm.core.model.GlucoseAdvice.Kind.NO_DATA) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(
                            when (s.advice.kind) {
                                org.universalcgm.core.model.GlucoseAdvice.Kind.TREAT_LOW -> MaterialTheme.colorScheme.errorContainer
                                org.universalcgm.core.model.GlucoseAdvice.Kind.NO_STACKING -> MaterialTheme.colorScheme.tertiaryContainer
                                else -> MaterialTheme.colorScheme.secondaryContainer
                            },
                            RoundedCornerShape(12.dp),
                        )
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        s.advice.text,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            LatestValueCard(s)
            WindowBar(s, viewModel)
            GlucoseChart(
                s.chart,
                s.window,
                onPanMillis = viewModel::panChartBy,
                overlay = s.overlay,
                curvesOnGlucoseChart = s.curvesOnGlucoseChart,
                targetLowMgDl = s.targetLowMgDl,
                targetHighMgDl = s.targetHighMgDl,
                chartHeightDp = s.chartHeightDp,
                workouts = s.workouts,
            )
            // Owner request 2026-11-28: which band color means which workout type.
            if (s.workouts.isNotEmpty()) {
                WorkoutBandLegend()
            }
            // Insulin / carbs (owner 2026-11-26): basal LEFT, bolus RIGHT (owner request),
            // food on its OWN row below.
            if (viewModel.insulinEnabled() || viewModel.carbsEnabled()) {
                if (viewModel.insulinEnabled()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { insulinDialog = InsulinDialogRequest(bolus = false) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                stringResource(R.string.insulin_add_basal),
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                        OutlinedButton(
                            onClick = { insulinDialog = InsulinDialogRequest(bolus = true) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                stringResource(R.string.insulin_add_bolus),
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
                // Owner request 2026-11-26: workout, food and basal test side by side.
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { workoutDialog = true }, modifier = Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.workout_add_button),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    if (viewModel.carbsEnabled()) {
                        OutlinedButton(onClick = { carbDialog = true }, modifier = Modifier.weight(1f)) {
                            Text(
                                stringResource(R.string.carbs_add_button),
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
                // Owner request 2026-11-28: blood ketones — own row under the food row.
                if (viewModel.ketonesEnabled()) {
                    OutlinedButton(onClick = { ketoneDialog = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            stringResource(R.string.ketones_add_button),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
                CurveLegend(s.overlayLegend)
            }
            SummaryRow(s, rowCard)
            belowCards()
        }
    }
    insulinDialog?.let { request ->
        InsulinDialog(
            bolus = request.bolus,
            defaultId = viewModel.insulinDefaultFor(request.bolus),
            onSave = { profileId, units, at ->
                viewModel.addInsulinDose(profileId, units, at)
                insulinDialog = null
            },
            onDismiss = { insulinDialog = null },
        )
    }
    basalTestResult?.let { result ->
        AlertDialog(
            onDismissRequest = { basalTestResult = null },
            title = { Text(stringResource(R.string.basal_test_result_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        BasalRateTest.recommendation(result),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    val unit = state?.unit ?: GlucoseUnit.MMOL_L
                    result.startMgDl?.let {
                        Text(
                            "${stringResource(R.string.basal_test_start)} ${GlucoseFormat.value(it, unit)}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    result.endMgDl?.let {
                        Text(
                            "${stringResource(R.string.basal_test_end)} ${GlucoseFormat.value(it, unit)}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { basalTestResult = null }) { Text("OK") }
            },
        )
    }
    if (workoutDialog) {
        WorkoutDialog(
            onSave = { type, durationMinutes ->
                viewModel.recordWorkout(type, durationMinutes)
                workoutDialog = false
            },
            onDismiss = { workoutDialog = false },
        )
    }
    if (ketoneDialog) {
        KetoneDialog(
            onSave = { value, at ->
                viewModel.addKetoneMeasurement(value, at)
                ketoneDialog = false
            },
            onDismiss = { ketoneDialog = false },
        )
    }
    if (carbDialog) {
        val dialogContext = androidx.compose.ui.platform.LocalContext.current
        CarbDialog(
            carbRatio = viewModel.carbRatioEstimate(),
            onSave = { carbs, kind, foodName, at, protein, fat ->
                viewModel.addCarbMeal(carbs, kind, foodName, at, protein, fat)
                carbDialog = false
            },
            onRecordAlcohol = { drink, carbs ->
                viewModel.addCarbMeal(
                    carbs, drink.kind,
                    if (org.universalcgm.core.database.currentLanguage(dialogContext) == "en") drink.nameEn else drink.name,
                )
                carbDialog = false
            },
            onDismiss = { carbDialog = false },
        )
    }
}

/** Which kind of injection the dialog was opened for. */
private data class InsulinDialogRequest(val bolus: Boolean)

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
private fun SummaryRow(s: DashboardUiState, rowCard: @Composable () -> Unit) {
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
private fun TirRingCard(s: DashboardUiState, modifier: Modifier = Modifier) {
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

@Composable
private fun SensorWearCard(s: DashboardUiState, modifier: Modifier = Modifier) {
    val wear = s.sensorWear ?: return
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
                val text = if (days > 0) "$days д $hours ч" else "$hours ч"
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
private fun CurveLegend(curves: List<org.universalcgm.core.charts.ActivityCurve>) {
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

/**
 * Records an injection (owner 2026-11-26). Layout per the owner: the DOSE and TIME stay
 * FIXED at the top; the insulin picker scrolls BELOW and never overlaps them. When the
 * settings already name this kind's insulin the picker is skipped entirely.
 */
@Composable
private fun InsulinDialog(
    bolus: Boolean,
    defaultId: String?,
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
        title = {
            // Owner request 2026-11-26: ✕ closes the dialog (no «Отмена» button).
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(if (bolus) R.string.insulin_add_bolus else R.string.insulin_add_basal),
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.dialog_close))
                }
            }
        },
        text = {
            Column(Modifier.fillMaxWidth()) {
                // FIXED section: dose first (owner: "вверху поле с дозой"), then the time.
                OutlinedTextField(
                    value = unitsText,
                    onValueChange = {
                        unitsText = it
                        error = false
                    },
                    label = { Text(stringResource(R.string.insulin_units_label)) },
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
                val units = unitsText.trim().replace(',', '.').toDoubleOrNull()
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

/**
 * Records a meal (owner 2026-11-26): carbs, the speed selection, the common-foods
 * hints. Owner request 2026-11-27: Еда | Алкоголь tabs INSIDE the modal; the FPU
 * подсказка always sits on top; protein & fat inputs are hidden by default and
 * revealed by the checkbox or by picking a food that needs a second injection.
 */
@Composable
private fun CarbDialog(
    carbRatio: Double?,
    onSave: (carbsGrams: Double, kind: org.universalcgm.core.model.CarbKind, foodName: String?, at: java.time.Instant?, protein: Double, fat: Double) -> Unit,
    onRecordAlcohol: (drink: org.universalcgm.core.model.AlcoholicDrink, carbsGrams: Double) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val english = org.universalcgm.core.database.currentLanguage(context) == "en"
    var tab by remember { mutableStateOf(0) }
    var carbsText by remember { mutableStateOf("") }
    var proteinText by remember { mutableStateOf("") }
    var fatText by remember { mutableStateOf("") }
    var showMacros by remember { mutableStateOf(false) }
    var kind by remember { mutableStateOf(org.universalcgm.core.model.CarbKind.MEDIUM) }
    var foodName by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf(false) }
    var useNow by remember { mutableStateOf(true) }
    var dateState by remember { mutableStateOf(java.time.LocalDate.now()) }
    var timeState by remember { mutableStateOf(java.time.LocalTime.now().truncatedTo(java.time.temporal.ChronoUnit.MINUTES)) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }

    // Selecting a product scales its per-100 g protein/fat to the entered carbs
    // (portion = carbs ÷ carbs/100 g), fills the fields and reveals them — a food
    // whose protein+fat need a second injection shows itself (owner 2026-11-27).
    fun autoFillMacros() {
        val food = org.universalcgm.core.model.FoodCatalog.byName(foodName ?: return) ?: return
        if (org.universalcgm.core.model.FoodCatalog.isFatProteinFood(food)) showMacros = true
        val carbs = carbsText.trim().replace(',', '.').toDoubleOrNull() ?: return
        if (food.carbsPer100g <= 0 || carbs <= 0) return
        val portion = carbs / food.carbsPer100g
        if (food.proteinPer100g > 0) proteinText = "%.1f".format(portion * food.proteinPer100g)
        if (food.fatPer100g > 0) fatText = "%.1f".format(portion * food.fatPer100g)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.carbs_add_button), modifier = Modifier.weight(1f))
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.dialog_close))
                }
            }
        },
        text = {
            Column(Modifier.fillMaxWidth()) {
                // Owner request 2026-11-27: Еда | Алкоголь tabs live in the modal.
                TabRow(selectedTabIndex = tab) {
                    listOf(R.string.carbs_food_tab, R.string.carbs_alcohol_tab).forEachIndexed { i, res ->
                        Tab(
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
                    val protein = proteinText.trim().replace(',', '.').toDoubleOrNull() ?: 0.0
                    val fat = fatText.trim().replace(',', '.').toDoubleOrNull() ?: 0.0
                    org.universalcgm.core.model.FatProteinInsulin.compute(protein, fat, carbRatio)?.let { d ->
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
                    onValueChange = {
                        carbsText = it
                        error = false
                    },
                    label = { Text(stringResource(R.string.carbs_grams_label)) },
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
                        stringResource(R.string.carbs_grams_invalid),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                // Owner request 2026-11-26: peak and end as CLOCK TIMES for the meal time.
                run {
                    val eatAt = if (useNow) java.time.LocalTime.now() else timeState
                    val peakAt = eatAt.plusMinutes(kind.peakMinutes.toLong())
                    val endAt = eatAt.plusMinutes(kind.durationMinutes.toLong())
                    Text(
                        stringResource(
                            R.string.carbs_timing,
                            peakAt.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm")),
                            endAt.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm")),
                            kind.durationMinutes / 60,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                // Owner request 2026-11-27: protein & fat are HIDDEN by default; the
                // checkbox (or a food that needs a second injection) reveals them.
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
                    Checkbox(checked = showMacros, onCheckedChange = null)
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
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal,
                            ),
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = fatText,
                            onValueChange = { fatText = it },
                            label = { Text(stringResource(R.string.carbs_fat_label)) },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium,
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal,
                            ),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                // Owner request 2026-11-28: «галочки в модалке + Еда — друг под другом» —
                // this row now matches the «Белки и жиры» row exactly (full-width
                // toggleable), so the two checkboxes line up.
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
                // Owner request 2026-11-26: time via PICKERS.
                if (!useNow) {
                    OutlinedButton(onClick = { showDatePicker = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.editor_date, dateState.format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy"))))
                    }
                    OutlinedButton(onClick = { showTimePicker = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.editor_time, timeState.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))))
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.carbs_speed_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState()),
                ) {
                    org.universalcgm.core.model.CarbKind.entries.forEach { k ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = kind == k,
                                    role = androidx.compose.ui.semantics.Role.RadioButton,
                                    onClick = {
                                        kind = k
                                        foodName = null
                                    },
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = kind == k, onClick = null)
                            // Owner request 2026-11-27: the absorption speed label follows
                            // the selected language (was always English here).
                            Text(kindLabel(k), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                    // Owner request 2026-11-27 (owner's video): the per-speed carb advice —
                    // fast carbs go with protein/fat/fiber or intense workouts, slow ones
                    // are preferred for a flat curve.
                    Text(
                        stringResource(
                            when (kind) {
                                org.universalcgm.core.model.CarbKind.FAST -> R.string.carbs_hint_fast
                                org.universalcgm.core.model.CarbKind.MEDIUM -> R.string.carbs_hint_medium
                                org.universalcgm.core.model.CarbKind.SLOW -> R.string.carbs_hint_slow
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
                    org.universalcgm.core.model.FoodCatalog.all.forEach { food ->
                        val marked = org.universalcgm.core.model.FoodCatalog.isFatProteinFood(food)
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    kind = food.kind
                                    foodName = food.name
                                    autoFillMacros()
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                if (english) food.nameEn else food.name,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                                color = if (foodName == food.name) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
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
            TextButton(onClick = {
                val carbs = carbsText.trim().replace(',', '.').toDoubleOrNull()
                if (carbs == null || carbs !in 1.0..500.0) {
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
                    onSave(carbs, kind, foodName, at, proteinText.trim().replace(',', '.').toDoubleOrNull() ?: 0.0, fatText.trim().replace(',', '.').toDoubleOrNull() ?: 0.0)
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

/** The date picker (same pattern as the glucose editor in «Данные»). */
@Composable
private fun DatePickerHost(initial: java.time.LocalDate, onPick: (java.time.LocalDate) -> Unit) {
    val todayUtcMs = remember { java.time.LocalDate.now().atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli() }
    val picker = androidx.compose.material3.rememberDatePickerState(
        initialSelectedDateMillis = initial.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli(),
        selectableDates = object : androidx.compose.material3.SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= todayUtcMs
        },
    )
    androidx.compose.material3.DatePickerDialog(
        onDismissRequest = { onPick(initial) },
        confirmButton = {
            TextButton(onClick = {
                picker.selectedDateMillis?.let { ms ->
                    onPick(java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneOffset.UTC).toLocalDate())
                } ?: onPick(initial)
            }) { Text(stringResource(R.string.dialog_ok)) }
        },
        dismissButton = { TextButton(onClick = { onPick(initial) }) { Text(stringResource(R.string.dialog_cancel)) } },
    ) { androidx.compose.material3.DatePicker(picker) }
}

@Composable
private fun TimePickerHost(initial: java.time.LocalTime, onPick: (java.time.LocalTime) -> Unit) {
    val picker = androidx.compose.material3.rememberTimePickerState(initialHour = initial.hour, initialMinute = initial.minute, is24Hour = true)
    AlertDialog(
        onDismissRequest = { onPick(initial) },
        text = { androidx.compose.material3.TimePicker(picker) },
        confirmButton = {
            TextButton(onClick = { onPick(java.time.LocalTime.of(picker.hour, picker.minute)) }) { Text(stringResource(R.string.dialog_ok)) }
        },
        dismissButton = { TextButton(onClick = { onPick(initial) }) { Text(stringResource(R.string.dialog_cancel)) } },
    )
}

private fun insulinKindLabel(kind: org.universalcgm.core.model.InsulinKind): Int = when (kind) {
    org.universalcgm.core.model.InsulinKind.RAPID -> R.string.insulin_kind_rapid
    org.universalcgm.core.model.InsulinKind.SHORT -> R.string.insulin_kind_short
    org.universalcgm.core.model.InsulinKind.INTERMEDIATE -> R.string.insulin_kind_intermediate
    org.universalcgm.core.model.InsulinKind.LONG -> R.string.insulin_kind_long
}

/**
 * Records a workout (TD1 system 05): cardio drops now, lifting rises then drops 12–24 h
 * later. Owner request 2026-11-28: the duration is chosen here and drawn as the band
 * width on the chart.
 */
@Composable
private fun WorkoutDialog(
    onSave: (type: org.universalcgm.core.model.WorkoutType, durationMinutes: Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var duration by remember { mutableStateOf(60) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.workout_add_button), modifier = Modifier.weight(1f))
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.dialog_close))
                }
            }
        },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.workout_cardio_label), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.workout_cardio_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = { onSave(org.universalcgm.core.model.WorkoutType.CARDIO, duration) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.workout_cardio))
                }
                Text(stringResource(R.string.workout_lifting_label), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.workout_lifting_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = { onSave(org.universalcgm.core.model.WorkoutType.LIFTING, duration) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.workout_lifting))
                }
                Text(
                    stringResource(R.string.workout_duration_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(30, 45, 60, 90, 120).forEach { minutes ->
                        val selected = duration == minutes
                        Box(
                            Modifier
                                .weight(1f)
                                .height(32.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(
                                    if (selected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.surfaceVariant,
                                )
                                .clickable { duration = minutes },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                stringResource(R.string.workout_duration_option, minutes),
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
        },
        confirmButton = {},
    )
}

/**
 * Records a blood-ketone measurement (owner request 2026-11-28): value in mmol/L plus
 * the usual «другое время» checkbox. Elevated values surface the ketoacidosis banner
 * above the chart.
 */
@Composable
private fun KetoneDialog(
    onSave: (valueMmolL: Double, at: java.time.Instant?) -> Unit,
    onDismiss: () -> Unit,
) {
    var valueText by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    var useNow by remember { mutableStateOf(true) }
    var dateState by remember { mutableStateOf(java.time.LocalDate.now()) }
    var timeState by remember { mutableStateOf(java.time.LocalTime.now().truncatedTo(java.time.temporal.ChronoUnit.MINUTES)) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.ketones_add_button), modifier = Modifier.weight(1f))
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.dialog_close))
                }
            }
        },
        text = {
            Column(Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = valueText,
                    onValueChange = {
                        valueText = it
                        error = false
                    },
                    label = { Text(stringResource(R.string.ketones_value_label)) },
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
                        stringResource(R.string.ketones_value_invalid),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Text(
                    stringResource(R.string.ketones_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
                )
                // Owner request 2026-11-28: the checkbox row matches the food modal's
                // rows exactly — both full-width toggleable, one under the other.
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
                if (!useNow) {
                    OutlinedButton(onClick = { showDatePicker = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.editor_date, dateState.format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy"))))
                    }
                    OutlinedButton(onClick = { showTimePicker = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.editor_time, timeState.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val value = valueText.trim().replace(',', '.').toDoubleOrNull()
                if (value == null || value !in 0.1..8.0) {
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
                    onSave(value, at)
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

/** One line: [dot] «Кардио» [dot] «Силовая» — the workout band colors (owner 2026-11-28). */
@Composable
private fun WorkoutBandLegend() {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        listOf(
            MaterialTheme.colorScheme.tertiary to stringResource(R.string.workout_cardio),
            MaterialTheme.colorScheme.secondary to stringResource(R.string.workout_lifting),
        ).forEach { (color, label) ->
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


/** Profile display name in the current app language (ru → name, en → nameEn). */
@Composable
private fun profileName(profile: org.universalcgm.core.model.InsulinProfile): String {
    val context = androidx.compose.ui.platform.LocalContext.current
    return if (org.universalcgm.core.database.currentLanguage(context) == "en") profile.nameEn else profile.name
}

/** Carb kind label in the current app language. */
@Composable
private fun kindLabel(kind: org.universalcgm.core.model.CarbKind): String {
    val context = androidx.compose.ui.platform.LocalContext.current
    return if (org.universalcgm.core.database.currentLanguage(context) == "en") kind.labelEn else kind.label
}


/**
 * The basal rate test (mySugr method, owner request 2026-11-27): fast for a time window,
 * the CGM tracks, the app analyzes the drift. Shows preconditions when not running,
 * a live timer when running.
 */
@Composable
private fun BasalTestDialog(
    viewModel: DashboardViewModel,
    onResult: (org.universalcgm.core.model.BasalRateTest.Result?) -> Unit,
    onDismiss: () -> Unit,
) {
    val testStart by viewModel.basalTest.collectAsStateWithLifecycle()
    val running = testStart != null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.basal_test_title), modifier = Modifier.weight(1f))
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.dialog_close))
                }
            }
        },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!running) {
                    Text(stringResource(R.string.basal_test_hint), style = MaterialTheme.typography.bodyMedium)
                    val problems = viewModel.basalTestPreconditions()
                    if (problems.isNotEmpty()) {
                        Text(stringResource(R.string.basal_test_problems), style = MaterialTheme.typography.titleSmall)
                        problems.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                        Button(onClick = { viewModel.startBasalTest() }, enabled = false, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.basal_test_start_button))
                        }
                    } else {
                        Text("✓ ${stringResource(R.string.basal_test_ready)}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                        Button(
                            onClick = {
                                viewModel.startBasalTest()
                                onDismiss()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.basal_test_start_button))
                        }
                    }
                } else {
                    Text(stringResource(R.string.basal_test_running), style = MaterialTheme.typography.bodyLarge)
                    Text(stringResource(R.string.basal_test_running_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                onResult(viewModel.stopBasalTest())
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(R.string.basal_test_stop_button))
                        }
                        OutlinedButton(
                            onClick = {
                                viewModel.cancelBasalTest()
                                onDismiss()
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(R.string.basal_test_cancel_button))
                        }
                    }
                }
            }
        },
        confirmButton = {},
    )
}
