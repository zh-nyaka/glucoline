package org.universalcgm.core.model

import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FoodResponseAnalyzerTest {
    private val meal0 = Instant.parse("2026-11-20T12:00:00Z")
    private val aspart = InsulinCatalog.byId("aspart")!!
    private val coeffs = GlucoseCoefficients(carbRatio = 10.0, isfMgDl = 40.0)
    private val food = MyFood(name = "Овсянка", carbsGrams = 50.0, kind = CarbKind.MEDIUM)

    private fun cgm(at: Instant, mgDl: Double) = Measurement(
        id = UUID.randomUUID(), measuredAt = at, measuredAtOffset = null, receivedAt = at, valueMgDl = mgDl,
        sourceType = MeasurementSource.CGM, sourceDriverId = "test", sessionRef = null,
        qualityStatus = QualityStatus.UNVERIFIED, trend = null, note = null,
    )

    /** CGM for a meal that truly behaves like [trueGrams] fast carbs, with 4 U 15 min before. */
    private fun scenario(mealAt: Instant, trueGrams: Double): Pair<List<Measurement>, InsulinDose> {
        val injectAt = mealAt.minusSeconds(15 * 60)
        val curve = GlucosePredictor.predict(
            110.0, 0.0,
            listOf(InsulinEvent(0.0, 4.0, aspart)),
            listOf(CarbEvent(15.0, trueGrams, CarbCurve.of(CarbKind.FAST))),
            coeffs, 330,
        )
        val readings = curve.map { cgm(injectAt.plusSeconds(it.minute * 60L), it.mgDl) }
        return readings to InsulinDose(UUID.randomUUID(), injectAt, "aspart", 4.0)
    }

    @Test
    fun `recovers the dish's own rise behind the usual dose`() {
        // The dish is labelled 50 g but acts like 60 g of fast carbs: 60 × 40/10 = 240 mg/dL.
        val (g1, d1) = scenario(meal0, 60.0)
        val meal = food.toMeal(meal0)
        val r = FoodResponseAnalyzer.analyze(food, listOf(meal), listOf(d1), g1, coeffs::isfAt, meal0.plusSeconds(24 * 3600))
        assertEquals(1, r.usableCount)
        assertEquals(240.0 / 50.0, r.risePerGramMgDl!!, 0.25)
        // 50 g of this dish needs 6 U at ISF 40, not the label's 5.
        assertEquals(6.0, r.unitsFor(50.0, 40.0)!!, 0.3)
        // A fast curve: half absorbed well before an hour.
        assertTrue(r.minutesTo(0.5)!! < 60)
    }

    @Test
    fun `a running measurement and a mixed meal are not used`() {
        val (g1, d1) = scenario(meal0, 60.0)
        val running = FoodResponseAnalyzer.analyze(food, listOf(food.toMeal(meal0)), listOf(d1), g1, coeffs::isfAt, meal0.plusSeconds(3600))
        assertEquals(FoodResponseAnalyzer.Issue.RUNNING, running.tests.single().issue)
        assertNull(running.risePerGramMgDl)

        val other = CarbMeal(UUID.randomUUID(), meal0.plusSeconds(2 * 3600), 20.0, CarbKind.FAST, "Печенье")
        val mixed = FoodResponseAnalyzer.analyze(food, listOf(food.toMeal(meal0), other), listOf(d1), g1, coeffs::isfAt, meal0.plusSeconds(24 * 3600))
        assertEquals(FoodResponseAnalyzer.Issue.OTHER_MEAL, mixed.tests.single().issue)
    }

    @Test
    fun `meals match the dish by name`() {
        val m = CarbMeal(UUID.randomUUID(), meal0, 50.0, CarbKind.MEDIUM, "  овсянка ")
        assertTrue(food.matches(m))
    }
}
