package org.universalcgm.core.model

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The dawn drift rate (owner request 2026-12-10: the dose must see the morning rise). */
class DawnRateTest {
    private val zone = ZoneId.of("Europe/Moscow")

    private fun at(date: String, hour: Int): Instant =
        LocalDate.parse(date).atTime(hour, 30).atZone(zone).toInstant()

    private fun result(rise: Double?, present: Boolean) = DawnPhenomenon.Result(emptyList(), rise, present)

    @Test
    fun `dawn rate spreads the median rise over the 3 to 8 window`() {
        val rate = result(60.0, true).dawnRate(zone)!!
        assertEquals(12.0, rate.mgDlPerHourAt(at("2026-12-10", 4)), 1e-9)   // inside: 60/5
        assertEquals(12.0, rate.mgDlPerHourAt(at("2026-12-10", 7)), 1e-9)   // 07:30 still inside
        assertEquals(0.0, rate.mgDlPerHourAt(at("2026-12-10", 2)), 1e-9)   // before
        assertEquals(0.0, rate.mgDlPerHourAt(at("2026-12-10", 9)), 1e-9)   // after
        // The whole window accumulates ~the full rise.
        val from = LocalDate.parse("2026-12-10").atTime(2, 0).atZone(zone).toInstant()
        val to = LocalDate.parse("2026-12-10").atTime(9, 0).atZone(zone).toInstant()
        assertEquals(60.0, rate.accumulated(from, to), 1.0)
    }

    @Test
    fun `no rate without a rise or below the threshold`() {
        assertNull(result(null, false).dawnRate(zone))
        assertNull(result(15.0, false).dawnRate(zone))
    }
}
