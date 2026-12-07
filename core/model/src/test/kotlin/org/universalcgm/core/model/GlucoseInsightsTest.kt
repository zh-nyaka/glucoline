package org.universalcgm.core.model

import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GlucoseInsightsTest {
    private val now = Instant.parse("2026-12-02T12:00:00Z")
    private val utc = ZoneOffset.UTC

    /** Every 5 min over [days] days, [value] at each moment. */
    private fun cgm(days: Long = 3, value: (Instant) -> Double): List<Measurement> {
        val start = now.minus(Duration.ofDays(days))
        return (0 until days * 288).map { i ->
            val at = start.plusSeconds(i * 300)
            Measurement(UUID.randomUUID(), at, null, at, value(at), MeasurementSource.CGM, "t", null, QualityStatus.UNVERIFIED, null, null)
        }
    }
    private fun bolus(at: Instant, u: Double) = InsulinDose(UUID.randomUUID(), at, "fiasp", u)
    private fun analyze(cgm: List<Measurement>, meals: List<CarbMeal> = emptyList(), doses: List<InsulinDose> = emptyList()) =
        GlucoseInsights.analyze(cgm, meals, doses, 70.0, 180.0, utc, now, english = false)

    @Test
    fun `flat in range - the consensus numbers`() {
        val r = analyze(cgm { 120.0 })
        val o = assertNotNull(r.overview)
        assertEquals(100.0, o.inRangePercent, 1e-9)
        assertEquals(0.0, o.cvPercent, 1e-9)
        assertEquals(3.31 + 0.02392 * 120, o.gmiPercent, 1e-9)
        assertEquals(GlucoseInsights.Level.GOOD, r.insights.first { it.title.contains("диапазоне") }.level)
        assertEquals(24, r.profile.size)
    }

    @Test
    fun `too little data says so`() {
        val r = analyze(cgm(days = 3) { 120.0 }.takeLast(100))
        assertNull(r.overview)
    }

    @Test
    fun `lows come first and evenings that run high are named`() {
        val r = analyze(cgm { at ->
            val h = at.atZone(utc).hour
            when { h in 18..23 -> 230.0; h == 3 -> 60.0; else -> 120.0 }
        })
        assertEquals(GlucoseInsights.Level.ALERT, r.insights.first().level)
        assertTrue(r.insights.any { it.title.contains("Вечер") }, r.insights.toString())
        assertTrue(r.insights.any { it.title.startsWith("Гипо") }, r.insights.toString())
    }

    @Test
    fun `stacked top-ups and late fast carbs are seen`() {
        val day = now.minus(Duration.ofDays(1))
        val doses = listOf(bolus(day, 1.0), bolus(day.plusSeconds(3600), 1.0), bolus(day.plusSeconds(7000), 1.0), bolus(day.plusSeconds(12 * 3600), 6.0))
        val meals = listOf(CarbMeal(UUID.randomUUID(), day.plusSeconds(12 * 3600 + 75 * 60), 20.0, CarbKind.FAST, "Хурма"))
        val r = analyze(cgm { 120.0 }, meals, doses)
        assertTrue(r.insights.any { it.title.startsWith("Доколы") }, r.insights.toString())
        assertTrue(r.insights.any { it.title.startsWith("Быстрые") }, r.insights.toString())
    }
}
