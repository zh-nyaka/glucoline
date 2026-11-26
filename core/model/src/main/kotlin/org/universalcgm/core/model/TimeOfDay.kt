package org.universalcgm.core.model

import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs

/**
 * Circadian breakdown for the carb-ratio and sensitivity estimates (owner request
 * 2026-11-26: "УК и ФЧИ могут меняться в разное время суток… учёл бы это, расчёт
 * автоматический на основе данных").
 *
 * Events are bucketed by the LOCAL clock hour into four 6-hour segments (the standard
 * pump-profile granularity); each bucket gets its own median + count, so sparse hours
 * are visible and never silently mixed. A separate helper keeps a RECENT median over
 * the last N days — drift from stress, illness or cycle shows as a difference between
 * the recent and the overall numbers, no manual labels needed.
 */
object TimeOfDaySegments {

    data class Segment(val label: String, val startHour: Int, val endHour: Int)

    data class SegmentMedian(
        val segment: Segment,
        /** Median of the usable values in the segment; null when the segment is empty. */
        val median: Double?,
        /** How many events fell into the segment (including unusable ones). */
        val count: Int,
    )

    /** 00–06 ночь · 06–12 утро · 12–18 день · 18–24 вечер. */
    val SEGMENTS = listOf(
        Segment("00–06", 0, 6),
        Segment("06–12", 6, 12),
        Segment("12–18", 12, 18),
        Segment("18–24", 18, 24),
    )

    /**
     * @param items the estimator's events
     * @param at the event's timestamp
     * @param value the event's estimate (null = unusable event)
     * @param zone the zone whose local hours define the segments
     */
    fun <T> medianBySegment(
        items: List<T>,
        at: (T) -> Instant,
        value: (T) -> Double?,
        zone: ZoneId,
    ): List<SegmentMedian> = SEGMENTS.map { seg ->
        val inSeg = items.filter {
            val hour = at(it).atZone(zone).hour
            hour >= seg.startHour && hour < seg.endHour
        }
        val values = inSeg.mapNotNull(value).sorted()
        SegmentMedian(
            segment = seg,
            median = values.getOrNull(values.size / 2),
            count = inSeg.size,
        )
    }

    /**
     * Median of the usable values whose events fall within [days] before [now] — the
     * "recent drift" view. Null when nothing recent is usable.
     */
    fun <T> medianRecent(
        items: List<T>,
        at: (T) -> Instant,
        value: (T) -> Double?,
        now: Instant,
        days: Long = 7,
    ): Double? {
        val from = now.minusSeconds(days * 86_400)
        val values = items.filter { at(it) >= from && at(it) <= now }.mapNotNull(value).sorted()
        return values.getOrNull(values.size / 2)
    }

    /** Absolute day gap between two instants in [zone] — used for cycle-style grouping. */
    fun localDay(a: Instant, b: Instant, zone: ZoneId): Int {
        val da = a.atZone(zone).toLocalDate().toEpochDay()
        val db = b.atZone(zone).toLocalDate().toEpochDay()
        return abs((db - da).toInt())
    }
}
