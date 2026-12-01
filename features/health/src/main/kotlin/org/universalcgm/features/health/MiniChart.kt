package org.universalcgm.features.health

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.universalcgm.core.model.GlucoseUnit
import kotlin.math.ceil
import kotlin.math.floor

/** One series: minute → mg/dL (gaps are null). */
data class ChartLine(val points: List<Pair<Int, Double?>>, val color: Color, val width: Dp = 2.dp, val dashed: Boolean = false)

/** A vertical mark — an injection or the meal. */
data class ChartMarker(val minute: Int, val label: String, val color: Color)

/**
 * A small glucose chart for the calculator's prediction and the «Моя еда» curves: hours
 * on X, glucose in the display unit on Y, optional target band, markers for shots and
 * the meal. [relative] = Y is a change from the start (0 line, «+2»).
 */
@Composable
fun MiniChart(
    lines: List<ChartLine>,
    unit: GlucoseUnit,
    maxMinute: Int,
    modifier: Modifier = Modifier,
    band: ClosedFloatingPointRange<Double>? = null,
    markers: List<ChartMarker> = emptyList(),
    relative: Boolean = false,
    height: Dp = 180.dp,
    hourSuffix: String = "ч",
) {
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val grid = MaterialTheme.colorScheme.outlineVariant
    val bandColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
    val values = lines.flatMap { l -> l.points.mapNotNull { it.second } } + listOfNotNull(band?.start, band?.endInclusive) +
        (if (relative) listOf(0.0) else emptyList())
    if (values.isEmpty()) return
    val toUnit = { mg: Double -> unit.fromMgDl(mg) }
    val step = tickStep(toUnit(values.max()) - toUnit(values.min()), unit)
    val yMin = floor(toUnit(values.min()) / step) * step
    val yMax = (ceil(toUnit(values.max()) / step) * step).let { if (it <= yMin) yMin + step else it }

    Canvas(modifier.fillMaxWidth().height(height)) {
        val left = 32.dp.toPx()
        val bottom = 18.dp.toPx()
        // Marker labels take one row each when they would overlap (shot, meal, second shot).
        val markerLayouts = markers.sortedBy { it.minute }.map { it to measurer.measure(it.label, labelStyle.copy(color = it.color)) }
        val rowHeight = markerLayouts.maxOfOrNull { it.second.size.height }?.toFloat() ?: 0f
        val gap = 4.dp.toPx()
        val labelSpan = size.width - 32.dp.toPx() - 4.dp.toPx()
        val rowEnds = mutableListOf<Float>()
        val placed = markerLayouts.map { (mk, layout) ->
            val cx = 32.dp.toPx() + labelSpan * mk.minute / maxMinute.toFloat()
            val x0 = (cx - layout.size.width / 2).coerceIn(32.dp.toPx(), 32.dp.toPx() + labelSpan - layout.size.width)
            val row = rowEnds.indexOfFirst { it + gap <= x0 }.let { if (it < 0) rowEnds.size.also { rowEnds += 0f } else it }
            rowEnds[row] = x0 + layout.size.width
            Triple(mk, layout, Offset(x0, row * rowHeight))
        }
        val top = maxOf(14.dp.toPx(), rowEnds.size * rowHeight + 2.dp.toPx())
        val w = size.width - left - 4.dp.toPx()
        val h = size.height - bottom - top
        fun x(minute: Int) = left + w * minute / maxMinute.toFloat()
        fun y(mgDl: Double) = top + h * (1 - ((toUnit(mgDl) - yMin) / (yMax - yMin))).toFloat()
        fun yu(v: Double) = top + h * (1 - ((v - yMin) / (yMax - yMin))).toFloat()

        band?.let { drawRect(bandColor, Offset(left, y(it.endInclusive)), Size(w, y(it.start) - y(it.endInclusive))) }
        var v = yMin
        while (v <= yMax + 1e-9) {
            drawLine(grid, Offset(left, yu(v)), Offset(left + w, yu(v)), strokeWidth = if (relative && v == 0.0) 2f else 1f)
            val text = (if (relative && v > 0) "+" else "") + if (unit == GlucoseUnit.MMOL_L && step < 1) "%.1f".format(v) else "%.0f".format(v)
            val layout = measurer.measure(text, labelStyle)
            drawText(layout, topLeft = Offset(left - layout.size.width - 4.dp.toPx(), yu(v) - layout.size.height / 2))
            v += step
        }
        for (m in 0..maxMinute step 60) {
            val layout = measurer.measure(if (m == 0) "0" else "${m / 60} $hourSuffix", labelStyle)
            drawText(layout, topLeft = Offset(x(m) - layout.size.width / 2, top + h + 2.dp.toPx()))
        }
        for ((mk, layout, at) in placed) {
            drawLine(
                mk.color, Offset(x(mk.minute), top), Offset(x(mk.minute), top + h), strokeWidth = 1.5.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())),
            )
            drawText(layout, topLeft = at)
        }
        for (line in lines) {
            val path = Path()
            var pen = false
            for ((minute, mg) in line.points) {
                if (mg == null || minute > maxMinute) {
                    pen = false
                    continue
                }
                if (pen) path.lineTo(x(minute), y(mg)) else path.moveTo(x(minute), y(mg))
                pen = true
            }
            drawPath(
                path, line.color,
                style = Stroke(
                    width = line.width.toPx(),
                    pathEffect = if (line.dashed) PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())) else null,
                ),
            )
        }
    }
}

/** A tick step giving 3–6 lines: 1/2/5 × 10ⁿ in the display unit. */
private fun tickStep(span: Double, unit: GlucoseUnit): Double {
    val candidates = if (unit == GlucoseUnit.MMOL_L) listOf(0.5, 1.0, 2.0, 5.0, 10.0) else listOf(10.0, 20.0, 50.0, 100.0, 200.0)
    return candidates.firstOrNull { span / it <= 5 } ?: candidates.last()
}
