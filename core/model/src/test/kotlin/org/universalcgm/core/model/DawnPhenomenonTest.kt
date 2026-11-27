package org.universalcgm.core.model

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Dawn-phenomenon detection (owner request 2026-11-27): the 03→08 rise on FASTED
 * nights; nights with a late meal or bolus are excluded.
 */
class DawnPhenomenonTest {

    private val zone = ZoneId.of("Europe/Moscow")
    private val day = LocalDate.of(2026, 11, 20)
    private val now = day.plusDays(1).atTime(12, 0).atZone(zone).toInstant()

    private fun cgmAt(date: LocalDate, time: LocalTime, mgDl: Double) = Measurement(
        id = java.util.UUID.randomUUID(),
        measuredAt = date.atTime(time).atZone(zone).toInstant(),
        measuredAtOffset = null,
        receivedAt = date.atTime(time).atZone(zone).toInstant(),
        valueMgDl = mgDl,
        sourceType = MeasurementSource.CGM,
        sourceDriverId = "",
        sessionRef = null,
        qualityStatus = QualityStatus.UNVERIFIED,
        trend = null,
        note = null,
    )

    @Test
    fun `fasted rising night is detected`() {
        val cgm = listOf(
            cgmAt(day, LocalTime.of(3, 0), 108.0),
            cgmAt(day, LocalTime.of(8, 0), 140.0),
        )
        val r = DawnPhenomenon.detect(cgm, emptyList(), emptyList(), zone, now)
        assertEquals(1, r.nights.size)
        assertEquals(32.0, r.medianRiseMgDl!!)
        assertTrue(r.present) // +32 mg/dL ≥ 20
    }

    @Test
    fun `a night with a late meal is excluded`() {
        val cgm = listOf(
            cgmAt(day, LocalTime.of(3, 0), 100.0),
            cgmAt(day, LocalTime.of(8, 0), 180.0),
        )
        val meal = CarbMeal(
            id = java.util.UUID.randomUUID(),
            eatenAt = day.minusDays(1).atTime(23, 0).atZone(zone).toInstant(),
            carbsGrams = 40.0,
            kind = CarbKind.MEDIUM,
        )
        val r = DawnPhenomenon.detect(cgm, listOf(meal), emptyList(), zone, now)
        assertTrue(r.nights.isEmpty())
        assertNull(r.medianRiseMgDl)
        assertFalse(r.present)
    }

    @Test
    fun `a night with a nocturnal bolus is excluded`() {
        val cgm = listOf(
            cgmAt(day, LocalTime.of(3, 0), 100.0),
            cgmAt(day, LocalTime.of(8, 0), 150.0),
        )
        val bolus = InsulinDose(
            id = java.util.UUID.randomUUID(),
            injectedAt = day.atTime(5, 0).atZone(zone).toInstant(),
            units = 1.0,
            profileId = InsulinCatalog.all.first { it.kind == InsulinKind.RAPID }.id,
        )
        val r = DawnPhenomenon.detect(cgm, emptyList(), listOf(bolus), zone, now)
        assertTrue(r.nights.isEmpty())
    }

    @Test
    fun `flat night is not dawn`() {
        val cgm = listOf(
            cgmAt(day, LocalTime.of(3, 0), 110.0),
            cgmAt(day, LocalTime.of(8, 0), 112.0),
        )
        val r = DawnPhenomenon.detect(cgm, emptyList(), emptyList(), zone, now)
        assertNotNull(r.medianRiseMgDl)
        assertFalse(r.present) // +2 mg/dL < 20
    }

    @Test
    fun `empty data gives nothing`() {
        val r = DawnPhenomenon.detect(emptyList(), emptyList(), emptyList(), zone, now)
        assertNull(r.medianRiseMgDl)
        assertFalse(r.present)
    }

    @Test
    fun `dawn window is 4 to 9`() {
        assertTrue(DawnPhenomenon.inDawnWindow(6))
        assertFalse(DawnPhenomenon.inDawnWindow(12))
        assertFalse(DawnPhenomenon.inDawnWindow(2))
    }
}
