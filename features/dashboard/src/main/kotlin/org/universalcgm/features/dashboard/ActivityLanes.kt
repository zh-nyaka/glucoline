package org.universalcgm.features.dashboard
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.universalcgm.core.charts.ChartModel
import org.universalcgm.core.charts.TimeWindow
import org.universalcgm.core.ui.sourceLabel
import org.universalcgm.core.ui.unitLabel
import java.time.Instant

/**
 * The activity lanes under the glucose plot (owner feature 2026-11-26): insulin and
 * carb curves, one colored curve per entry, sharing the glucose chart's time axis
 * exactly ("ось времени на всех графиках синхронизирована"); dots mark the entry time
 * and the peak.
 */
@Composable
internal fun ActivityLane(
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

internal fun DrawScope.drawGap(x0: Float, x1: Float, top: Float, height: Float, fill: Color, hatch: Color) {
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
internal fun chartDescription(model: ChartModel, window: TimeWindow, workouts: List<org.universalcgm.core.model.Workout>): String {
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
