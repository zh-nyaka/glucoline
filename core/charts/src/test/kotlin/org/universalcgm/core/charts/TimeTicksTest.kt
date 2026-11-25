package org.universalcgm.core.charts

import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals

class TimeTicksTest {
    private val msk = ZoneId.of("Europe/Moscow")

    @Test
    fun alignsToLocalRoundTimes() {
        val end = Instant.parse("2026-11-24T09:40:00Z") // 12:40 MSK
        val ticks = TimeTicks.ticks(end.minus(TimeWindow.H3.duration), end, TimeWindow.H3, msk)
        assertEquals(
            listOf("10:00", "10:30", "11:00", "11:30", "12:00", "12:30"),
            ticks.map { it.atZone(msk).toLocalTime().toString() },
        )
    }

    @Test
    fun weekTicksAreLocalMidnights() {
        val end = Instant.parse("2026-11-24T09:40:00Z")
        val ticks = TimeTicks.ticks(end.minus(TimeWindow.D7.duration), end, TimeWindow.D7, msk)
        assertEquals(7, ticks.size)
        ticks.forEach { assertEquals("00:00", it.atZone(msk).toLocalTime().toString()) }
    }
}
