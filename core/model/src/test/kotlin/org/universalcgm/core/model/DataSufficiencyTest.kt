package org.universalcgm.core.model

import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DataSufficiencyTest {
    private val zone = ZoneOffset.UTC
    private val now = Instant.parse("2026-12-01T00:00:00Z")

    private fun cgm(at: Instant) = Measurement(
        id = UUID.randomUUID(), measuredAt = at, measuredAtOffset = null, receivedAt = at, valueMgDl = 110.0,
        sourceType = MeasurementSource.CGM, sourceDriverId = "test", sessionRef = null,
        qualityStatus = QualityStatus.UNVERIFIED, trend = null, note = null,
    )

    @Test
    fun `counts coverage, gaps and records without any glucose value`() {
        // 3 days of 5-min CGM, with a 1-hour hole on the middle day.
        val start = now.minus(Duration.ofDays(3))
        val hole = start.plus(Duration.ofHours(36))..start.plus(Duration.ofHours(37))
        val readings = generateSequence(start) { it.plusSeconds(300) }.takeWhile { it < now }
            .filter { it !in hole }.map(::cgm).toList()
        val doses = listOf(
            InsulinDose(UUID.randomUUID(), now.minus(Duration.ofHours(10)), "aspart", 4.0),
            InsulinDose(UUID.randomUUID(), now.minus(Duration.ofHours(30)), "lantus", 20.0),
            InsulinDose(UUID.randomUUID(), now.minus(Duration.ofHours(6)), "lantus", 20.0),
        )
        val meals = listOf(
            CarbMeal(UUID.randomUUID(), now.minus(Duration.ofHours(10)).plusSeconds(600), 40.0, CarbKind.MEDIUM),
            CarbMeal(UUID.randomUUID(), now.minus(Duration.ofHours(3)), 15.0, CarbKind.FAST),
        )
        val r = DataSufficiency.summarize(readings, meals, doses, emptyList(), zone, now)
        assertEquals(3, r.cgmFullDays)
        assertEquals(1, r.cgmGapsOver20Min)
        assertEquals(70, r.cgmLongestGapMinutes) // 35:55 → 37:05
        assertTrue(r.cgmCoveragePercent in 97..99, "coverage ${r.cgmCoveragePercent}")
        assertEquals(1, r.bolusDoses)
        assertEquals(2, r.basalDays)
        assertEquals(2, r.meals)
        assertEquals(1, r.mealsWithBolus)
        assertEquals(4, r.blocks.size)

        val lines = DataSufficiency.lines(r)
        assertTrue("data_cgm_gaps_over_20min: 1" in lines, lines.joinToString("\n"))
        assertTrue(lines.any { it.startsWith("data_basal_quiet_days[00–06]: ") && it.contains("/3 ") })
        // Counts only: no line carries a glucose number.
        assertTrue(lines.none { "110" in it })
    }
}
