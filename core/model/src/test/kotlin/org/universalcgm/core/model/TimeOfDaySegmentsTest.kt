package org.universalcgm.core.model

import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pins the circadian breakdown (owner feature 2026-11-26): events land in the right
 * local-hour segments, per-segment medians are independent, empty segments are null,
 * and the recent-window median only sees the last days.
 */
class TimeOfDaySegmentsTest {
    private val zone = ZoneOffset.UTC

    private data class Ev(val minutes: Long, val v: Double?)

    private fun at(e: Ev) = Instant.parse("2026-11-20T00:00:00Z").plusSeconds(e.minutes * 60)

    @Test
    fun `events land in their local-hour segments with per-segment medians`() {
        // 01:00 → ночь, 08:00 → утро, 09:00 → утро, 14:00 → день, 21:00 → вечер.
        val events = listOf(Ev(60, 10.0), Ev(480, 8.0), Ev(540, 12.0), Ev(840, 9.0), Ev(1260, null))
        val medians = TimeOfDaySegments.medianBySegment(events, ::at, { it.v }, zone)
        assertEquals(4, medians.size)
        assertEquals("00–06", medians[0].segment.label)
        assertEquals(10.0, medians[0].median!!)
        assertEquals(1, medians[0].count)
        // Median of 8 and 12 = 12.0 (upper of two — the list-median convention).
        assertEquals(12.0, medians[1].median!!)
        assertEquals(2, medians[1].count)
        assertEquals(9.0, medians[2].median!!)
        // 21:00 unusable event: counted, but no median.
        assertNull(medians[3].median)
        assertEquals(1, medians[3].count)
    }

    @Test
    fun `empty segments are null with zero count`() {
        val medians = TimeOfDaySegments.medianBySegment(listOf(Ev(300, 5.0)), ::at, { it.v }, zone)
        assertNull(medians[1].median)
        assertEquals(0, medians[1].count)
        assertEquals(5.0, medians[0].median!!)
    }

    @Test
    fun `recent median only sees the window`() {
        val now = Instant.parse("2026-11-27T00:00:00Z")
        val events = listOf(
            Ev(0, 100.0), // 2026-11-20 — outside 7 days
            Ev(6 * 1440, 50.0), // 2026-11-26 — inside
            Ev(6 * 1440 + 60, 70.0), // inside
        )
        val recent = TimeOfDaySegments.medianRecent(events, ::at, { it.v }, now, days = 7)
        assertEquals(70.0, recent!!)
        val all = TimeOfDaySegments.medianRecent(events, ::at, { it.v }, now, days = 30)
        assertEquals(70.0, all!!) // sorted [50, 70, 100] → middle
    }

    @Test
    fun `local day distance works across midnight`() {
        val a = Instant.parse("2026-11-20T23:00:00Z")
        val b = Instant.parse("2026-11-21T01:00:00Z")
        assertEquals(1, TimeOfDaySegments.localDay(a, b, zone))
    }
}
