package org.universalcgm.features.dashboard

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.universalcgm.core.charts.ActivityOverlay
import org.universalcgm.core.charts.ChartModel
import org.universalcgm.core.charts.CurveFamily
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.Workout
import org.universalcgm.core.model.WorkoutType
import org.universalcgm.core.ui.drawDiamond
import java.time.Instant

/** The plot rectangle inside the canvas and the time/glucose → pixel mapping. */
internal class PlotFrame(private val model: ChartModel, val left: Float, val top: Float, val size: Size) {
    val right: Float get() = left + size.width
    val bottom: Float get() = top + size.height
    private val span = (model.end.toEpochMilli() - model.start.toEpochMilli()).toFloat()

    fun x(t: Instant): Float = left + (t.toEpochMilli() - model.start.toEpochMilli()) / span * size.width

    /** Y for a value already in the display unit (the axis ticks). */
    fun yDisplay(v: Double): Float =
        top + ((1 - (v - model.yAxis.min) / (model.yAxis.max - model.yAxis.min)) * size.height).toFloat()

    fun y(mgDl: Double): Float = yDisplay(model.unit.fromMgDl(mgDl))
}

/** Theme colours resolved in composition (a Canvas can't read MaterialTheme). */
internal class ChartColors(
    val grid: Color,
    val gapFill: Color,
    val gapHatch: Color,
    val watermark: Color,
    val targetBand: Color,
    val surface: Color,
    val workoutCardio: Pair<Color, Color>,
    val workoutLifting: Pair<Color, Color>,
    val series: Map<MeasurementSource, Color>,
)

internal fun DrawScope.drawAxes(
    frame: PlotFrame,
    model: ChartModel,
    timeTicks: List<Instant>,
    timeLabel: (Instant) -> String,
    measurer: TextMeasurer,
    labelStyle: TextStyle,
    grid: Color,
) {
    for (tick in model.yAxis.ticks) {
        val yy = frame.yDisplay(tick)
        drawLine(grid, Offset(frame.left, yy), Offset(frame.right, yy), strokeWidth = 1f)
        val layout = measurer.measure(tick.toInt().toString(), labelStyle) // ticks are whole numbers
        drawText(layout, topLeft = Offset(frame.left - layout.size.width - 4.dp.toPx(), yy - layout.size.height / 2))
    }
    var lastRight = Float.NEGATIVE_INFINITY
    for (t in timeTicks) {
        val xx = frame.x(t)
        drawLine(grid, Offset(xx, frame.top), Offset(xx, frame.bottom), strokeWidth = 1f)
        val layout = measurer.measure(timeLabel(t), labelStyle)
        val lx = (xx - layout.size.width / 2).coerceIn(0f, size.width - layout.size.width)
        // Never draw a label over the previous one — the grid line stays, the text is skipped.
        if (lx < lastRight + 4.dp.toPx()) continue
        drawText(layout, topLeft = Offset(lx, frame.bottom + 4.dp.toPx()))
        lastRight = lx + layout.size.width
    }
}

/**
 * Owner request 2026-11-28: workout bands BEHIND everything else — the tint marks the
 * span (duration), the start line + label mark the character (type).
 */
internal fun DrawScope.drawWorkoutBands(
    frame: PlotFrame,
    workouts: List<Workout>,
    labels: Map<Workout, String>,
    colors: ChartColors,
    measurer: TextMeasurer,
    labelStyle: TextStyle,
) {
    for (w in workouts) {
        val x0 = frame.x(w.at)
        val x1 = frame.x(w.at.plusSeconds(w.durationMinutes * 60L))
        if (x1 <= frame.left || x0 >= frame.right) continue
        val (band, line) = if (w.type == WorkoutType.CARDIO) colors.workoutCardio else colors.workoutLifting
        val cx0 = x0.coerceAtLeast(frame.left)
        val cx1 = x1.coerceAtMost(frame.right)
        if (cx1 > cx0) drawRect(band, Offset(cx0, frame.top), Size(cx1 - cx0, frame.size.height))
        if (x0 in frame.left..frame.right) {
            drawLine(line, Offset(x0, frame.top), Offset(x0, frame.bottom), strokeWidth = 2.dp.toPx())
        }
        labels[w]?.let { text ->
            val layout = measurer.measure(text, labelStyle)
            val lx = (cx0 + 4.dp.toPx())
                .coerceAtMost(frame.right - layout.size.width - 2.dp.toPx())
                .coerceAtLeast(frame.left + 2.dp.toPx())
            drawText(layout, topLeft = Offset(lx, frame.top + 2.dp.toPx()))
        }
    }
}

internal fun DrawScope.drawTargetBand(frame: PlotFrame, lowMgDl: Double?, highMgDl: Double?, color: Color) {
    if (lowMgDl == null || highMgDl == null || highMgDl <= lowMgDl) return
    val bandTop = frame.y(highMgDl)
    val bandBottom = frame.y(lowMgDl)
    if (bandBottom > bandTop) drawRect(color, Offset(frame.left, bandTop), Size(frame.size.width, bandBottom - bandTop))
}

internal fun DrawScope.drawDemoWatermark(frame: PlotFrame, text: String, color: Color, measurer: TextMeasurer) {
    val layout = measurer.measure(text, TextStyle(fontSize = 56.sp, color = color))
    drawText(
        layout,
        topLeft = Offset(frame.left + (frame.size.width - layout.size.width) / 2, frame.top + (frame.size.height - layout.size.height) / 2),
    )
}

/** CGM/demo lines (demo dashed); aggregated windows add a pale min–max whisker. */
internal fun DrawScope.drawContinuousSeries(frame: PlotFrame, model: ChartModel, colors: Map<MeasurementSource, Color>) {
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
                        Offset(frame.x(p.at), frame.y(p.minMgDl)),
                        Offset(frame.x(p.at), frame.y(p.maxMgDl)),
                        strokeWidth = 4.dp.toPx(),
                    )
                }
            }
            if (seg.size == 1) {
                drawCircle(color, 2.5.dp.toPx(), Offset(frame.x(seg[0].at), frame.y(seg[0].valueMgDl)))
            } else {
                val path = Path()
                seg.forEachIndexed { i, p ->
                    if (i == 0) path.moveTo(frame.x(p.at), frame.y(p.valueMgDl)) else path.lineTo(frame.x(p.at), frame.y(p.valueMgDl))
                }
                drawPath(path, color, style = Stroke(width = 2.5.dp.toPx(), pathEffect = dash, cap = StrokeCap.Round))
            }
        }
    }
}

/** The forecast: a thinner dashed line in the CGM colour, so it reads as «not measured yet». */
internal fun DrawScope.drawForecast(frame: PlotFrame, forecast: List<Pair<Instant, Double>>, color: Color) {
    if (forecast.size < 2) return
    val path = Path()
    forecast.forEachIndexed { i, (at, mgDl) ->
        if (i == 0) path.moveTo(frame.x(at), frame.y(mgDl)) else path.lineTo(frame.x(at), frame.y(mgDl))
    }
    drawPath(
        path,
        color.copy(alpha = 0.6f),
        style = Stroke(width = 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())), cap = StrokeCap.Round),
    )
}

/** Finger-stick readings as unconnected diamonds with a surface-coloured halo. */
internal fun DrawScope.drawPointMarkers(frame: PlotFrame, model: ChartModel, colors: Map<MeasurementSource, Color>, halo: Color) {
    for (series in model.series.filterNot { it.source.isContinuous }) {
        val color = colors.getValue(series.source)
        for (p in series.segments.flatten()) {
            val c = Offset(frame.x(p.at), frame.y(p.valueMgDl))
            drawDiamond(c, 7.dp.toPx(), halo)
            drawDiamond(c, 5.5.dp.toPx(), color)
        }
    }
}

/**
 * Merged mode (owner checkbox 2026-11-26): action curves drawn right on the glucose
 * plot, in its lower 55 %, semi-transparent so glucose stays legible. Each family
 * scales to its own max (owner 2026-11-27).
 */
internal fun DrawScope.drawMergedCurves(
    frame: PlotFrame,
    overlay: ActivityOverlay,
    insulinColors: List<Color>,
    carbColors: List<Color>,
) {
    val maxInsulin = overlay.insulin.maxOfOrNull { c -> c.points.maxOf { it.second } } ?: 0.0
    val maxCarbs = overlay.carbs.maxOfOrNull { c -> c.points.maxOf { it.second } } ?: 0.0
    val h = frame.size.height
    overlay.curves.forEach { curve ->
        val carbs = curve.family == CurveFamily.CARBS
        val palette = if (carbs) carbColors else insulinColors
        val color = palette[curve.colorIndex % palette.size]
        val maxY = if (carbs) maxCarbs else maxInsulin
        if (maxY <= 0) return@forEach
        val path = Path()
        var started = false
        for ((at, value) in curve.points) {
            val px = frame.x(at)
            if (px < frame.left - 20) continue
            val py = frame.top + h * (1 - (value / maxY).toFloat()) * 0.55f + h * 0.45f
            if (started) path.lineTo(px, py) else path.moveTo(px, py).also { started = true }
        }
        drawPath(path, color.copy(alpha = 0.55f), style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
        drawCircle(color, 3.dp.toPx(), Offset(frame.x(curve.at), frame.bottom))
    }
}
