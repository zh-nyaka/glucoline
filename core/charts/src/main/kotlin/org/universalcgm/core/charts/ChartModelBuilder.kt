package org.universalcgm.core.charts

import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.QualityStatus
import java.time.Duration
import java.time.Instant
import kotlin.math.ceil
import kotlin.math.floor

object ChartModelBuilder {
    /** A continuous series is broken when consecutive samples are further apart than this. */
    val DEFAULT_MAX_GAP: Duration = Duration.ofMinutes(15)

    /** Bucket size used to thin continuous data in the 7-day view. */
    val WEEK_BUCKET: Duration = Duration.ofMinutes(30)
    internal val MONTH_BUCKET: Duration = Duration.ofHours(2)
    internal val QUARTER_BUCKET: Duration = Duration.ofHours(6)

    fun build(
        measurements: List<Measurement>,
        window: TimeWindow,
        now: Instant,
        unit: GlucoseUnit,
        sources: Set<MeasurementSource>,
        maxGap: Duration = DEFAULT_MAX_GAP,
        /** Chart right edge; defaults to [now]. Panning shifts it into the past. */
        end: Instant = now,
        /**
         * Chart left edge; defaults to [end] minus the window. The dashboard overrides it
         * so the insulin/food tail can extend the right edge WITHOUT sliding the window
         * into the future (owner 2026-11-26: the boundary sits at the action end, not at
         * the last glucose mark — the left edge stays anchored to the live window).
         */
        start: Instant = end.minus(window.duration),
        /** User-chosen Y-axis top, mg/dL (owner 2026-11-30); null = automatic. */
        topMgDl: Double? = null,
    ): ChartModel {
        val visible = measurements.filter {
            it.sourceType in sources &&
                it.qualityStatus != QualityStatus.INVALID &&
                it.measuredAt >= start &&
                it.measuredAt <= end
        }
        val bucket = when (window) {
        TimeWindow.D7 -> WEEK_BUCKET
        TimeWindow.D30 -> MONTH_BUCKET
        TimeWindow.M90 -> QUARTER_BUCKET
        else -> null
    }
        val series = ArrayList<ChartSeries>()
        val gaps = ArrayList<Gap>()
        for (source in MeasurementSource.entries) {
            if (source !in sources) continue
            val points = visible.filter { it.sourceType == source }.sortedBy { it.measuredAt }
            if (source.isContinuous) {
                val segments = splitAtGaps(points, maxGap)
                gaps += findGaps(source, segments, start, end, maxGap)
                val chartSegments = segments.map { seg ->
                    if (bucket != null) aggregate(seg, bucket) else seg.map { ChartPoint(it.measuredAt, it.valueMgDl) }
                }
                series += ChartSeries(source, chartSegments, aggregated = bucket != null)
            } else {
                series += ChartSeries(source, points.map { listOf(ChartPoint(it.measuredAt, it.valueMgDl)) }, aggregated = false)
            }
        }
        val allValues = series.flatMap { s -> s.segments.flatten().flatMap { listOf(it.minMgDl, it.maxMgDl) } }
        return ChartModel(start, end, unit, series, gaps, yAxis(allValues, unit, topMgDl))
    }

    internal fun splitAtGaps(points: List<Measurement>, maxGap: Duration): List<List<Measurement>> {
        if (points.isEmpty()) return emptyList()
        val segments = ArrayList<List<Measurement>>()
        var current = ArrayList<Measurement>()
        for (m in points) {
            val prev = current.lastOrNull()
            if (prev != null && Duration.between(prev.measuredAt, m.measuredAt) > maxGap) {
                segments += current
                current = ArrayList()
            }
            current += m
        }
        segments += current
        return segments
    }

    /**
     * Gaps between segments, plus a leading gap (window start to first sample) and a trailing
     * gap (last sample to now). The trailing gap is what makes stale data visibly stale.
     */
    internal fun findGaps(
        source: MeasurementSource,
        segments: List<List<Measurement>>,
        start: Instant,
        now: Instant,
        maxGap: Duration,
    ): List<Gap> {
        if (segments.isEmpty()) return emptyList()
        val gaps = ArrayList<Gap>()
        val first = segments.first().first().measuredAt
        if (Duration.between(start, first) > maxGap) gaps += Gap(source, start, first)
        segments.zipWithNext { a, b -> gaps += Gap(source, a.last().measuredAt, b.first().measuredAt) }
        val last = segments.last().last().measuredAt
        if (Duration.between(last, now) > maxGap) gaps += Gap(source, last, now)
        return gaps
    }

    internal fun aggregate(segment: List<Measurement>, bucket: Duration): List<ChartPoint> {
        val size = bucket.seconds
        return segment
            .groupBy { Math.floorDiv(it.measuredAt.epochSecond, size) }
            .toSortedMap()
            .values
            .map { group ->
                ChartPoint(
                    at = Instant.ofEpochSecond(group.sumOf { it.measuredAt.epochSecond } / group.size),
                    valueMgDl = group.sumOf { it.valueMgDl } / group.size,
                    minMgDl = group.minOf { it.valueMgDl },
                    maxMgDl = group.maxOf { it.valueMgDl },
                    sampleCount = group.size,
                )
            }
    }

    /**
     * The Y axis. A user [topMgDl] replaces the default top exactly (no rounding up to a
     * tick), but readings above it still extend the axis — a high is never cut off.
     */
    internal fun yAxis(valuesMgDl: List<Double>, unit: GlucoseUnit, topMgDl: Double? = null): AxisRange {
        val (defaultMin, defaultMax, step) = when (unit) {
            GlucoseUnit.MMOL_L -> Triple(2.0, 14.0, 2.0)
            GlucoseUnit.MG_DL -> Triple(50.0, 250.0, 50.0)
        }
        val display = valuesMgDl.map { unit.fromMgDl(it) }
        val lo = minOf(defaultMin, display.minOrNull() ?: defaultMin)
        val min = (floor(lo / step) * step).coerceAtLeast(0.0)
        val dataMax = display.maxOrNull()
        val max = if (topMgDl != null) {
            val top = unit.fromMgDl(topMgDl)
            if (dataMax != null && dataMax > top) ceil(dataMax / step) * step else top
        } else {
            ceil(maxOf(defaultMax, dataMax ?: defaultMax) / step) * step
        }
        val ticks = generateSequence(min) { it + step }.takeWhile { it <= max + 1e-9 }.toList()
        return AxisRange(min, max, ticks)
    }
}
