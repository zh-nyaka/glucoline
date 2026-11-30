package org.universalcgm.core.model

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GlucoseTrendTest {
    private val t0 = Instant.parse("2026-11-30T10:00:00Z")
    private fun at(min: Long, mgDl: Double) = t0.plusSeconds(min * 60) to mgDl

    @Test
    fun `rate uses the latest point 3-15 min back`() {
        val rate = GlucoseTrend.rateMgDlPerMin(listOf(at(0, 100.0), at(10, 120.0), at(15, 130.0)))
        assertEquals(2.0, rate!!, 1e-9)
    }

    @Test
    fun `no point in the window gives null unless falling back to the oldest`() {
        val points = listOf(at(0, 100.0), at(20, 140.0), at(21, 142.0))
        assertNull(GlucoseTrend.rateMgDlPerMin(points))
        assertEquals(2.0, GlucoseTrend.rateMgDlPerMin(points, fallbackToOldest = true)!!, 1e-9)
    }

    @Test
    fun `a span under 3 minutes gives null`() {
        assertNull(GlucoseTrend.rateMgDlPerMin(listOf(at(0, 100.0), at(2, 104.0)), fallbackToOldest = true))
        assertNull(GlucoseTrend.rateMgDlPerMin(listOf(at(0, 100.0))))
    }
}
