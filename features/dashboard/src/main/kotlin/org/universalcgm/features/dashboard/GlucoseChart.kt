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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.universalcgm.core.charts.ChartModel
import org.universalcgm.core.charts.TimeTicks
import org.universalcgm.core.charts.TimeWindow
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.ui.drawDiamond
import org.universalcgm.core.ui.seriesColor
import org.universalcgm.core.ui.sourceLabel
import org.universalcgm.core.ui.unitLabel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Insulin curve palette (shared with the legend lines under the chart). */
internal val InsulinCurveColors = listOf(
    Color(0xFF7C4DFF), // violet
    Color(0xFF00897B), // teal
    Color(0xFFFF7043), // orange
    Color(0xFF3949AB), // indigo
    Color(0xFFD81B60), // pink
    Color(0xFF43A047), // green
    Color(0xFF00ACC1), // cyan
    Color(0xFF8D6E63), // brown
    Color(0xFF5C6BC0),
    Color(0xFFF06292),
    Color(0xFF26A69A),
    Color(0xFF7CB342),
    Color(0xFFFFB300),
    Color(0xFF9575CD),
)

/** Carb curve palette (fast/medium/slow), shared with the legend. */
internal val CarbCurveColors = listOf(
    Color(0xFFEF6C00), // orange — fast
    Color(0xFFF9A825), // amber — medium
    Color(0xFF558B2F), // olive — slow
)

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
    val grid = MaterialTheme.colorScheme.outlineVariant
    val gapFill = MaterialTheme.colorScheme.surfaceVariant
    val gapHatch = MaterialTheme.colorScheme.outline
    val watermark = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.12f)
    // Owner request 2026-11-27: the target range in the APP's green, semi-transparent —
    // visible exactly when the curve leaves it.
    val targetBand = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
    // Owner request 2026-11-28: workout bands — character by COLOR (cardio = tertiary,
    // lifting = secondary), duration by width.
    val workoutCardio = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.15f)
    val workoutCardioLine = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.6f)
    val workoutLifting = MaterialTheme.colorScheme.secondary.copy(alpha = 0.15f)
    val workoutLiftingLine = MaterialTheme.colorScheme.secondary.copy(alpha = 0.6f)
    val surface = MaterialTheme.colorScheme.surface
    val colors = MeasurementSource.entries.associateWith { seriesColor(it) }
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
            val right = 36.dp.toPx()
            val bottom = 22.dp.toPx()
            val top = 8.dp.toPx()
            val plot = Size(size.width - left - right, size.height - top - bottom)
            val span = (model.end.toEpochMilli() - model.start.toEpochMilli()).toFloat()
            val yMin = model.yAxis.min
            val yMax = model.yAxis.max
            fun x(t: Instant) = left + (t.toEpochMilli() - model.start.toEpochMilli()) / span * plot.width
            fun y(mgDl: Double) = top + ((1 - (model.unit.fromMgDl(mgDl) - yMin) / (yMax - yMin)) * plot.height).toFloat()

            // Y grid + labels
            for (tick in model.yAxis.ticks) {
                val yy = top + ((1 - (tick - yMin) / (yMax - yMin)) * plot.height).toFloat()
                drawLine(grid, Offset(left, yy), Offset(left + plot.width, yy), strokeWidth = 1f)
                val label = tick.toInt().toString() // ticks are whole numbers (step 2 mmol/L or 50 mg/dL)
                val layout = measurer.measure(label, labelStyle)
                drawText(layout, topLeft = Offset(left - layout.size.width - 4.dp.toPx(), yy - layout.size.height / 2))
            }
            // X ticks + labels
            for (t in TimeTicks.ticks(model.start, model.end, window, zone)) {
                val xx = x(t)
                drawLine(grid, Offset(xx, top), Offset(xx, top + plot.height), strokeWidth = 1f)
                val layout = measurer.measure(timeFmt.format(t.atZone(zone)), labelStyle)
                val lx = (xx - layout.size.width / 2).coerceIn(0f, size.width - layout.size.width)
                drawText(layout, topLeft = Offset(lx, top + plot.height + 4.dp.toPx()))
            }

            clipRect(left, top, left + plot.width, top + plot.height) {
                // Owner request 2026-11-28: workout bands BEHIND everything else — the
                // tint marks the span (duration), the start line + label mark the
                // character (type). Color: cardio = tertiary, lifting = secondary.
                for (w in workouts) {
                    val x0 = x(w.at)
                    val x1 = x(w.at.plusSeconds(w.durationMinutes * 60L))
                    if (x1 <= left || x0 >= left + plot.width) continue
                    val (band, line) = if (w.type == org.universalcgm.core.model.WorkoutType.CARDIO) {
                        workoutCardio to workoutCardioLine
                    } else {
                        workoutLifting to workoutLiftingLine
                    }
                    val cx0 = x0.coerceAtLeast(left)
                    val cx1 = x1.coerceAtMost(left + plot.width)
                    if (cx1 > cx0) {
                        drawRect(band, Offset(cx0, top), Size(cx1 - cx0, plot.height))
                    }
                    if (x0 in left..(left + plot.width)) {
                        drawLine(line, Offset(x0, top), Offset(x0, top + plot.height), strokeWidth = 2.dp.toPx())
                    }
                    workoutLabels[w]?.let { text ->
                        val layout = measurer.measure(text, labelStyle)
                        val lx = (cx0 + 4.dp.toPx())
                            .coerceAtMost(left + plot.width - layout.size.width - 2.dp.toPx())
                            .coerceAtLeast(left + 2.dp.toPx())
                        drawText(layout, topLeft = Offset(lx, top + 2.dp.toPx()))
                    }
                }
                // The target band, behind everything else in the plot.
                if (targetLowMgDl != null && targetHighMgDl != null && targetHighMgDl > targetLowMgDl) {
                    val bandTop = y(targetHighMgDl)
                    val bandBottom = y(targetLowMgDl)
                    if (bandBottom > bandTop) {
                        drawRect(
                            color = targetBand,
                            topLeft = Offset(left, bandTop),
                            size = Size(plot.width, bandBottom - bandTop),
                        )
                    }
                }
                for (gap in model.gaps) drawGap(x(gap.start), x(gap.end), top, plot.height, gapFill, gapHatch)

                if (showDemoWatermark) {
                    val layout = measurer.measure(demoText, TextStyle(fontSize = 56.sp, color = watermark))
                    drawText(
                        layout,
                        topLeft = Offset(left + (plot.width - layout.size.width) / 2, top + (plot.height - layout.size.height) / 2),
                    )
                }

                for (series in model.series.filter { it.source.isContinuous }) {
                    val color = colors.getValue(series.source)
                    val dash = if (series.source == MeasurementSource.DEMO) {
                        PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 5.dp.toPx()))
                    } else {
                        null
                    }
                    for (seg in series.segments) {
                        if (series.aggregated) {
                            for (p in seg) {
                                drawLine(
                                    color.copy(alpha = 0.25f),
                                    Offset(x(p.at), y(p.minMgDl)),
                                    Offset(x(p.at), y(p.maxMgDl)),
                                    strokeWidth = 4.dp.toPx(),
                                )
                            }
                        }
                        if (seg.size == 1) {
                            drawCircle(color, 2.5.dp.toPx(), Offset(x(seg[0].at), y(seg[0].valueMgDl)))
                        } else {
                            val path = Path()
                            seg.forEachIndexed { i, p ->
                                if (i == 0) path.moveTo(x(p.at), y(p.valueMgDl)) else path.lineTo(x(p.at), y(p.valueMgDl))
                            }
                            drawPath(path, color, style = Stroke(width = 2.5.dp.toPx(), pathEffect = dash, cap = StrokeCap.Round))
                        }
                    }
                }
            }
            // Point markers are drawn outside the clip so a reading taken "now" (right edge)
            // is not cut in half; their timestamps are always inside the window.
            for (series in model.series.filterNot { it.source.isContinuous }) {
                val color = colors.getValue(series.source)
                for (p in series.segments.flatten()) {
                    val c = Offset(x(p.at), y(p.valueMgDl))
                    drawDiamond(c, 7.dp.toPx(), surface)
                    drawDiamond(c, 5.5.dp.toPx(), color)
                }
            }
            // Merged mode (owner checkbox 2026-11-26): action curves drawn right on the
            // glucose plot, scaled to its height, semi-transparent so glucose stays legible.
            if (curvesOnGlucoseChart && overlay != null) {
                // Same fix as the lane: each family scales to its own max (owner 2026-11-27).
                val maxInsulin = overlay.insulin.maxOfOrNull { c -> c.points.maxOf { it.second } } ?: 0.0
                val maxCarbs = overlay.carbs.maxOfOrNull { c -> c.points.maxOf { it.second } } ?: 0.0
                if (maxInsulin > 0 || maxCarbs > 0) {
                    clipRect(left, top, left + plot.width, top + plot.height) {
                        overlay.curves.forEach { curve ->
                            val palette = if (curve.family == org.universalcgm.core.charts.CurveFamily.CARBS) carbColors else insulinColors
                            val color = palette[curve.colorIndex % palette.size]
                            val maxY = if (curve.family == org.universalcgm.core.charts.CurveFamily.CARBS) maxCarbs else maxInsulin
                            if (maxY <= 0) return@forEach
                            val path = Path()
                            var started = false
                            for ((at, value) in curve.points) {
                                val px = x(at)
                                val py = top + plot.height * (1 - (value / maxY).toFloat()) * 0.55f + plot.height * 0.45f
                                if (px < left - 20) continue
                                if (!started) {
                                    path.moveTo(px, py)
                                    started = true
                                } else {
                                    path.lineTo(px, py)
                                }
                            }
                            drawPath(path, color.copy(alpha = 0.55f), style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
                            drawCircle(color, 3.dp.toPx(), Offset(x(curve.at), top + plot.height))
                        }
                    }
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

/**
 * The activity lane under the glucose plot (owner feature 2026-11-26): insulin and carb
 * curves, one colored curve per entry — bolus and basal never merged. The lane shares the
 * glucose chart's time axis EXACTLY (owner: "ось времени на всех графиках
 * синхронизирована"); dots mark the entry time and the peak.
 */
@Composable
private fun ActivityLane(
    overlay: org.universalcgm.core.charts.ActivityOverlay,
    chartStart: java.time.Instant,
    chartEnd: java.time.Instant,
    insulinColors: List<Color>,
    carbColors: List<Color>,
    modifier: Modifier = Modifier,
) {
    val grid = MaterialTheme.colorScheme.outlineVariant
    Canvas(modifier) {
        val left = 36.dp.toPx()
        val right = 36.dp.toPx()
        val top = 6.dp.toPx()
        val bottom = 6.dp.toPx()
        val plot = Size(size.width - left - right, size.height - top - bottom)
        // Synchronized with the glucose plot's domain.
        val domainStart = chartStart.toEpochMilli()
        val domainEnd = chartEnd.toEpochMilli()
        val spanMs = (domainEnd - domainStart).toFloat().coerceAtLeast(1f)
        fun x(at: java.time.Instant) = left + (at.toEpochMilli() - domainStart) / spanMs * plot.width
        // Owner request 2026-11-27: insulin (units/hour) and carbs (g/hour) have very
        // different magnitudes — a shared Y-axis squashed insulin into a line. Each
        // FAMILY now scales to its own max, so both fill the lane height and the
        // timing overlap is clearly visible.
        val maxInsulin = overlay.insulin.maxOfOrNull { c -> c.points.maxOf { it.second } }?.coerceAtLeast(0.01) ?: 0.01
        val maxCarbs = overlay.carbs.maxOfOrNull { c -> c.points.maxOf { it.second } }?.coerceAtLeast(0.01) ?: 0.01
        fun yFor(curve: org.universalcgm.core.charts.ActivityCurve, value: Double): Float {
            val maxY = if (curve.family == org.universalcgm.core.charts.CurveFamily.CARBS) maxCarbs else maxInsulin
            return (top + plot.height * (1 - value / maxY).toFloat())
        }

        // Baseline
        drawLine(grid, Offset(left, top + plot.height), Offset(left + plot.width, top + plot.height), 1f)

        overlay.curves.forEach { curve ->
            val palette = if (curve.family == org.universalcgm.core.charts.CurveFamily.CARBS) carbColors else insulinColors
            val color = palette[curve.colorIndex % palette.size]
            val path = Path()
            var started = false
            for ((at, value) in curve.points) {
                val px = x(at)
                val py = yFor(curve, value)
                if (!started) {
                    path.moveTo(px, py)
                    started = true
                } else {
                    path.lineTo(px, py)
                }
            }
            clipRect(left, 0f, left + plot.width, size.height) {
                drawPath(path, color, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
                // Entry marker at the curve's start (baseline).
                drawCircle(color, 3.5.dp.toPx(), Offset(x(curve.at), top + plot.height))
                // Peak marker: the sampled point nearest to the declared peak time.
                val peakPoint = curve.points.minByOrNull {
                    kotlin.math.abs(it.first.toEpochMilli() - curve.peakAt.toEpochMilli())
                }
                peakPoint?.let { drawCircle(color, 3.5.dp.toPx(), Offset(x(it.first), yFor(curve, it.second))) }
            }
        }
    }
}

private fun DrawScope.drawGap(x0: Float, x1: Float, top: Float, height: Float, fill: Color, hatch: Color) {
    if (x1 <= x0) return
    drawRect(fill.copy(alpha = 0.6f), Offset(x0, top), Size(x1 - x0, height))
    val stepPx = 8.dp.toPx()
    clipRect(x0, top, x1, top + height) {
        var s = x0 - height
        while (s < x1) {
            drawLine(hatch.copy(alpha = 0.35f), Offset(s, top + height), Offset(s + height, top), strokeWidth = 1f)
            s += stepPx
        }
    }
}

@Composable
private fun chartDescription(model: ChartModel, window: TimeWindow, workouts: List<org.universalcgm.core.model.Workout>): String {
    val parts = model.series.filter { it.pointCount > 0 }.map {
        stringResource(R.string.chart_series_description, sourceLabel(it.source, long = true), it.pointCount)
    }
    val base = stringResource(
        R.string.chart_description,
        windowLabel(window),
        unitLabel(model.unit),
        parts.joinToString("; ").ifEmpty { stringResource(R.string.chart_no_series) },
        model.gaps.size,
    )
    // Owner request 2026-11-28: the workout bands are announced too (TalkBack).
    return if (workouts.isEmpty()) {
        base
    } else {
        base + " " + stringResource(R.string.chart_workouts_note, workouts.size)
    }
}

@Composable
internal fun windowLabel(w: TimeWindow): String = stringResource(
    when (w) {
        TimeWindow.H3 -> R.string.window_3h
        TimeWindow.H6 -> R.string.window_6h
        TimeWindow.H12 -> R.string.window_12h
        TimeWindow.H24 -> R.string.window_24h
        TimeWindow.D7 -> R.string.window_7d
        TimeWindow.D30 -> R.string.window_30d
        TimeWindow.M90 -> R.string.window_90d
    },
)
