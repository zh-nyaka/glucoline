package org.universalcgm.core.model

import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The owner's own suspects (export 2026-12-01), as rules. */
class SuspiciousRecordsTest {
    private val t0 = Instant.parse("2026-11-29T22:00:00Z")
    private val now = t0.plus(Duration.ofDays(1))
    private val isf = 43.0 // ≈ 2.4 mmol/L per unit
    private val target = 120.0

    private fun cgm(minute: Long, mgDl: Double, source: MeasurementSource = MeasurementSource.CGM) = Measurement(
        UUID.randomUUID(), t0.plus(Duration.ofMinutes(minute)), null, t0, mgDl, source,
        if (source == MeasurementSource.CGM) "test" else Measurement.MANUAL_DRIVER_ID, null, QualityStatus.UNVERIFIED, null, null,
    )
    private fun flat(mgDl: (Long) -> Double) = (0L..600L step 5).map { cgm(it, mgDl(it)) }
    private fun dose(minute: Long, units: Double, id: String = "fiasp") = InsulinDose(UUID.randomUUID(), t0.plus(Duration.ofMinutes(minute)), id, units)
    private fun find(m: List<Measurement>, d: List<InsulinDose>, meals: List<CarbMeal> = emptyList()) =
        SuspiciousRecords.find(m, meals, d, isf, target, "fiasp", "tresiba", now, english = false)

    @Test
    fun `ten units at night that moved nothing`() {
        val d = dose(60, 10.0)
        val flags = find(flat { 190.0 }, listOf(d))[d.id].orEmpty().map { it.kind }
        assertTrue(SuspiciousRecords.Kind.NO_EFFECT in flags, flags.toString())
    }

    @Test
    fun `a working correction is not flagged`() {
        val d = dose(60, 2.0)
        // 2 U × 43 = 86 mg/dL expected; glucose falls 200 → 115.
        val m = flat { if (it < 60) 200.0 else maxOf(115.0, 200.0 - (it - 60) * 0.6) }
        assertEquals(emptyMap(), find(m, listOf(d)))
    }

    @Test
    fun `seven units with no breakfast at normal glucose`() {
        val d = dose(60, 7.0)
        val flags = find(flat { 130.0 }, listOf(d))[d.id].orEmpty().map { it.kind }
        assertTrue(SuspiciousRecords.Kind.BOLUS_WITHOUT_MEAL in flags, flags.toString())
        // With the meal recorded it is an ordinary meal bolus.
        val meal = CarbMeal(UUID.randomUUID(), t0.plus(Duration.ofMinutes(75)), 40.0, CarbKind.MEDIUM)
        assertTrue(find(flat { 130.0 }, listOf(d), listOf(meal))[d.id].isNullOrEmpty())
    }

    @Test
    fun `one unit and a drop of eight mmol`() {
        val d = dose(60, 1.0)
        val m = flat { if (it < 60) 238.0 else maxOf(92.0, 238.0 - (it - 60) * 1.5) }
        val flags = find(m, listOf(d))[d.id].orEmpty().map { it.kind }
        assertTrue(SuspiciousRecords.Kind.DROP_TOO_BIG in flags, flags.toString())
    }

    @Test
    fun `another insulin and an impossible value`() {
        val aspart = dose(60, 1.0, "aspart")
        val basal = dose(0, 18.0, "tresiba")
        val bad = cgm(30, -9.0)
        val r = find(flat { 150.0 } + bad, listOf(aspart, basal))
        assertTrue(r[aspart.id].orEmpty().any { it.kind == SuspiciousRecords.Kind.OTHER_INSULIN && "Фиасп" in it.text })
        assertTrue(r[basal.id].isNullOrEmpty())
        assertEquals(SuspiciousRecords.Kind.IMPOSSIBLE_VALUE, r[bad.id]!!.single().kind)
    }
}
