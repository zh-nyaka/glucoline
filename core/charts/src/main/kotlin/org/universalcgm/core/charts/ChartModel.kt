package org.universalcgm.core.charts

import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.MeasurementSource
import java.time.Duration
import java.time.Instant

enum class TimeWindow(val duration: Duration) {
    H3(Duration.ofHours(3)),
    H6(Duration.ofHours(6)),
    H12(Duration.ofHours(12)),
    H24(Duration.ofHours(24)),
    D7(Duration.ofDays(7)),
    D30(Duration.ofDays(30)),
    M90(Duration.ofDays(90)),
}

/**
 * A plotted point. For aggregated buckets [at] is the mean timestamp of the bucket's real
 * samples (never an invented time), and [minMgDl]/[maxMgDl] keep the bucket's spread.
 */
data class ChartPoint(
    val at: Instant,
    val valueMgDl: Double,
    val minMgDl: Double = valueMgDl,
    val maxMgDl: Double = valueMgDl,
    val sampleCount: Int = 1,
)

/**
 * One source's data. Continuous sources are split into [segments] at gaps and drawn as lines
 * within a segment only; point sources (finger-stick) have one point per segment and are drawn
 * as unconnected markers.
 */
data class ChartSeries(
    val source: MeasurementSource,
    val segments: List<List<ChartPoint>>,
    val aggregated: Boolean,
) {
    val pointCount: Int get() = segments.sumOf { seg -> seg.sumOf { it.sampleCount } }
}

/** A period without data for a continuous [source]; rendered explicitly, never interpolated. */
data class Gap(val source: MeasurementSource, val start: Instant, val end: Instant)

data class AxisRange(val min: Double, val max: Double, val ticks: List<Double>)

data class ChartModel(
    val start: Instant,
    val end: Instant,
    val unit: GlucoseUnit,
    val series: List<ChartSeries>,
    val gaps: List<Gap>,
    val yAxis: AxisRange,
) {
    val isEmpty: Boolean get() = series.all { it.pointCount == 0 }

    fun series(source: MeasurementSource): ChartSeries? = series.firstOrNull { it.source == source }
}
