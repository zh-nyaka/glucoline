package org.universalcgm.core.model

import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class RecentCarbsTest {
    private val now = Instant.parse("2026-12-01T12:00:00Z")
    private val coeffs = GlucoseCoefficients(carbRatio = 10.0, isfMgDl = 40.0)
    private val porridge = MyFood(name = "Овсянка", carbsGrams = 50.0, kind = CarbKind.MEDIUM)
    private val ownCurve = SampledCarbCurve(5, List(61) { (it / 60.0).coerceAtMost(1.0) })

    /** The dish raises 4.8 mg/dL per labelled gram — like 1.2 g of plain carbs at CR 10 / ISF 40. */
    private val measured = FoodResponseAnalyzer.Response(porridge, emptyList(), 4.8, ownCurve, emptyList(), emptyList())

    @Test
    fun `a measured dish runs on its own curve and strength`() {
        val meal = porridge.toMeal(now.minusSeconds(30 * 60))
        val e = RecentCarbs.events(listOf(meal), now, listOf(measured), coeffs, 120.0).single()
        assertEquals(-30.0, e.offsetMinutes)
        assertEquals(60.0, e.grams, 1e-9) // 4.8 × 50 × 10 / 40
        assertSame(ownCurve, e.curve)
    }

    @Test
    fun `other meals stay on the generic curve, old ones drop out`() {
        val cookie = CarbMeal(UUID.randomUUID(), now.minusSeconds(3600), 20.0, CarbKind.FAST, "Печенье")
        val old = porridge.toMeal(now.minusSeconds(7 * 3600))
        val e = RecentCarbs.events(listOf(cookie, old), now, listOf(measured), coeffs, 120.0).single()
        assertEquals(20.0, e.grams)
        assertEquals(CarbCurve.of(CarbKind.FAST).absorbedFraction(60.0), e.curve.absorbedFraction(60.0), 1e-9)
    }

    @Test
    fun `a planned meal shortly ahead is already in the forecast`() {
        val planned = CarbMeal(UUID.randomUUID(), now.plusSeconds(20 * 60), 50.0, CarbKind.MEDIUM)
        val far = CarbMeal(UUID.randomUUID(), now.plusSeconds(3 * 3600), 50.0, CarbKind.MEDIUM)
        val e = RecentCarbs.events(listOf(planned, far), now).single()
        assertEquals(20.0, e.offsetMinutes)
    }

    @Test
    fun `protein and fat add the late slow tail to the forecast`() {
        val at = Instant.parse("2026-12-01T18:00:00Z")
        val meal = CarbMeal(java.util.UUID.randomUUID(), at.minusSeconds(30 * 60), 10.0, CarbKind.FAST, proteinGrams = 32.0, fatGrams = 10.0)
        val events = RecentCarbs.events(listOf(meal), at)
        assertEquals(2, events.size)
        // (32×4 + 10×9)/100 = 2.18 FPU × 9 g.
        assertEquals(2.18 * 9.0, events[1].grams, 1e-9)
        // The tail has not started 30 min after the meal (it begins at +90 min).
        assertEquals(0.0, events[1].curve.absorbedFraction(-events[1].offsetMinutes), 1e-9)
        // Below 1 FPU nothing is added.
        assertEquals(1, RecentCarbs.events(listOf(meal.copy(proteinGrams = 10.0, fatGrams = 0.0)), at).size)
    }
}
