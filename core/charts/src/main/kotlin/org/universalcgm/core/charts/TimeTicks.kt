package org.universalcgm.core.charts

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

object TimeTicks {
    fun step(window: TimeWindow): Duration = when (window) {
        TimeWindow.H3 -> Duration.ofMinutes(30)
        TimeWindow.H6 -> Duration.ofHours(1)
        TimeWindow.H12 -> Duration.ofHours(2)
        TimeWindow.H24 -> Duration.ofHours(4)
        TimeWindow.D7 -> Duration.ofDays(1)
        TimeWindow.D30 -> Duration.ofDays(7)
        TimeWindow.M90 -> Duration.ofDays(14)
    }

    /** Steps to widen to when the window's own step gives too many labels. */
    private val LADDER: List<Duration> = listOf(15L, 30, 60, 120, 180, 240, 360, 720, 1440, 2880, 10080, 20160)
        .map { Duration.ofMinutes(it) }

    /**
     * Tick instants aligned to round local times (e.g. 00:00, 04:00 …) within `[start, end]`.
     * At most [maxTicks]: the chart runs past its window into the future (active insulin,
     * the forecast), so the window's own step can crowd the axis — the labels overlapped
     * (owner report 2026-12-01). The step then widens along [LADDER].
     */
    fun ticks(start: Instant, end: Instant, window: TimeWindow, zone: ZoneId, maxTicks: Int = Int.MAX_VALUE): List<Instant> {
        var step = step(window)
        while (Duration.between(start, end).toMillis() / step.toMillis() + 1 > maxTicks) {
            step = LADDER.firstOrNull { it > step } ?: break
        }
        var t = start.atZone(zone).truncatedTo(ChronoUnit.DAYS)
        val out = ArrayList<Instant>()
        while (t.toInstant() <= end) {
            if (t.toInstant() >= start) out += t.toInstant()
            // Whole days step by calendar days, so ticks stay at local midnight across DST.
            t = if (step.toMinutes() % 1440 == 0L) t.plusDays(step.toDays()) else t.plus(step)
        }
        return out
    }
}
