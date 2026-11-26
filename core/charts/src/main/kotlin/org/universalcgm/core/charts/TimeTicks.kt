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

    /** Tick instants aligned to round local times (e.g. 00:00, 04:00 …) within `[start, end]`. */
    fun ticks(start: Instant, end: Instant, window: TimeWindow, zone: ZoneId): List<Instant> {
        val step = step(window)
        var t = start.atZone(zone).truncatedTo(ChronoUnit.DAYS)
        val out = ArrayList<Instant>()
        while (t.toInstant() <= end) {
            if (t.toInstant() >= start) out += t.toInstant()
            t = if (window == TimeWindow.D7) t.plusDays(1) else t.plus(step)
        }
        return out
    }
}
