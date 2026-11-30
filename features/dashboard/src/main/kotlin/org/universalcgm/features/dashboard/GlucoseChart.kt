package org.universalcgm.features.dashboard
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.universalcgm.core.charts.ChartModel
import org.universalcgm.core.charts.TimeTicks
import org.universalcgm.core.charts.TimeWindow
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.ui.seriesColor
import java.time.ZoneId
import java.time.format.DateTimeFormatter
/**
 * Canvas chart. Encodes source by shape as well as colour: finger-stick = unconnected
 * diamonds, demo = dashed line + "ДЕМО" watermark, CGM = solid line. Gaps are hatched
 * regions; lines never bridge them.
 *
 * Drag horizontally to pan back through history (owner request 2026-11-26): the gesture
 * reports the time delta to [onPanMillis], positive = further into the past.
 */
@Composable
fun GlucoseChart(
    model: ChartModel,
    window: TimeWindow,
    modifier: Modifier = Modifier,
    onPanMillis: (Long) -> Unit = {},
    /** Insulin/carb action curves (owner feature 2026-11-26). */
    overlay: org.universalcgm.core.charts.ActivityOverlay? = null,
    /** True = curves drawn ON the glucose plot; false = lanes under it (owner checkbox). */
    curvesOnGlucoseChart: Boolean = false,
    /** Target range band (owner request 2026-11-27): pale green behind the curve, mg/dL. */
    targetLowMgDl: Double? = null,
    targetHighMgDl: Double? = null,
    /** Plot height in dp (owner request 2026-11-28: «высота графика» in Настройки). */
    chartHeightDp: Int = 220,
    /** Workouts drawn as tinted bands over their span (owner request 2026-11-28). */
    workouts: List<org.universalcgm.core.model.Workout> = emptyList(),
) {
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val scheme = MaterialTheme.colorScheme
    val colors = ChartColors(
        grid = scheme.outlineVariant,
        gapFill = scheme.surfaceVariant,
        gapHatch = scheme.outline,
        watermark = scheme.tertiary.copy(alpha = 0.12f),
        // Owner request 2026-11-27: the target range in the APP's green, semi-transparent —
        // visible exactly when the curve leaves it.
        targetBand = scheme.primary.copy(alpha = 0.12f),
        surface = scheme.surface,
        // Owner request 2026-11-28: workout bands — character by COLOR (cardio = tertiary,
        // lifting = secondary), duration by width. (band tint, start line)
        workoutCardio = scheme.tertiary.copy(alpha = 0.15f) to scheme.tertiary.copy(alpha = 0.6f),
        workoutLifting = scheme.secondary.copy(alpha = 0.15f) to scheme.secondary.copy(alpha = 0.6f),
        series = MeasurementSource.entries.associateWith { seriesColor(it) },
    )
    val zone = ZoneId.systemDefault()
    val timeFmt = DateTimeFormatter.ofPattern(
        if (window == TimeWindow.D7 || window == TimeWindow.D30 || window == TimeWindow.M90) "dd.MM" else "HH:mm",
    )
    val demoText = stringResource(R.string.chart_watermark_demo)
    val description = chartDescription(model, window, workouts)
    val showDemoWatermark = (model.series(MeasurementSource.DEMO)?.pointCount ?: 0) > 0
    val insulinColors = remember { InsulinCurveColors }
    val carbColors = remember { CarbCurveColors }
    val plotHeight = chartHeightDp.coerceIn(120, 400).dp
    // Workout band labels, resolved once (a Canvas can't call stringResource).
    val cardioName = stringResource(R.string.workout_cardio)
    val liftingName = stringResource(R.string.workout_lifting)
    val workoutLabels = workouts.associateWith { w ->
        stringResource(
            R.string.workout_band_label,
            if (w.type == org.universalcgm.core.model.WorkoutType.CARDIO) cardioName else liftingName,
            w.durationMinutes,
        )
    }

    Box(
        modifier
            .fillMaxWidth()
            .height(plotHeight + if (overlay != null && !curvesOnGlucoseChart) 64.dp else 0.dp)
            .pointerInput(model.start, model.end) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    if (dragAmount.x != 0f) {
                        val spanMs = (model.end.toEpochMilli() - model.start.toEpochMilli())
                        if (spanMs > 0) {
                            val plotWidth = (size.width - (36 + 8) * density).coerceAtLeast(1f)
                            onPanMillis((dragAmount.x * spanMs / plotWidth).toLong())
                        }
                    }
                }
            }
            .clearAndSetSemantics { contentDescription = description },
    ) {
        Canvas(Modifier.fillMaxWidth().height(plotHeight)) {
            // Symmetric horizontal margins (owner request 2026-11-26: "график не по
            // центру" — the y-axis labels made the plot sit off-center).
            val left = 36.dp.toPx()
            val top = 8.dp.toPx()
            val frame = PlotFrame(model, left, top, Size(size.width - 2 * left, size.height - top - 22.dp.toPx()))
            val ticks = TimeTicks.ticks(model.start, model.end, window, zone)
            drawAxes(frame, model, ticks, { timeFmt.format(it.atZone(zone)) }, measurer, labelStyle, colors.grid)

            clipRect(frame.left, frame.top, frame.right, frame.bottom) {
                drawWorkoutBands(frame, workouts, workoutLabels, colors, measurer, labelStyle)
                drawTargetBand(frame, targetLowMgDl, targetHighMgDl, colors.targetBand)
                for (gap in model.gaps) drawGap(frame.x(gap.start), frame.x(gap.end), frame.top, frame.size.height, colors.gapFill, colors.gapHatch)
                if (showDemoWatermark) drawDemoWatermark(frame, demoText, colors.watermark, measurer)
                drawContinuousSeries(frame, model, colors.series)
            }
            // Point markers are drawn outside the clip so a reading taken "now" (right edge)
            // is not cut in half; their timestamps are always inside the window.
            drawPointMarkers(frame, model, colors.series, colors.surface)
            if (curvesOnGlucoseChart && overlay != null) {
                clipRect(frame.left, frame.top, frame.right, frame.bottom) {
                    drawMergedCurves(frame, overlay, insulinColors, carbColors)
                }
            }
        }
        if (model.isEmpty) {
            Text(stringResource(R.string.chart_empty), Modifier.align(Alignment.Center), style = MaterialTheme.typography.bodyMedium)
        }
        if (overlay != null && !curvesOnGlucoseChart) {
            ActivityLane(
                overlay = overlay,
                chartStart = model.start,
                chartEnd = model.end,
                insulinColors = insulinColors,
                carbColors = carbColors,
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(64.dp),
            )
        }
    }
}
