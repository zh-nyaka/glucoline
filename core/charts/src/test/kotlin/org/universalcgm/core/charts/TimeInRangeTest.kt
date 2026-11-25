package org.universalcgm.core.charts

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TimeInRangeTest {
    @Test
    fun `empty input reports nothing`() {
        assertNull(TimeInRange.compute(emptyList()))
    }

    @Test
    fun `percentages add up and follow the standard band`() {
        // 70 exclusive, 180 inclusive edge semantics: below < 70, above > 180.
        val stats = TimeInRange.compute(
            listOf(
                60.0,          // below
                70.0,          // in range
                100.0, 150.0,  // in range
                180.0,         // in range
                200.0, 250.0,  // above
                39.0,          // below
            ),
        )!!
        assertEquals(8, stats.sampleCount)
        assertEquals(25, stats.belowPercent) // 2/8
        assertEquals(50, stats.inRangePercent) // 4/8
        assertEquals(25, stats.abovePercent) // 2/8
        assertEquals(100, stats.belowPercent + stats.inRangePercent + stats.abovePercent)
    }

    @Test
    fun `all in range`() {
        val stats = TimeInRange.compute(List(10) { 100.0 })!!
        assertEquals(100, stats.inRangePercent)
        assertEquals(0, stats.belowPercent)
        assertEquals(0, stats.abovePercent)
    }
}
