package org.universalcgm.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class CorrectionAdvisorTest {
    private val aspart = InsulinCatalog.byId("aspart")!!
    private val coeffs = GlucoseCoefficients(carbRatio = 10.0, isfMgDl = 50.0)

    private fun input(
        start: Double,
        onBoard: List<InsulinEvent> = emptyList(),
        carbs: List<CarbEvent> = emptyList(),
        drift: BasalDriftRate = BasalDriftRate.NONE,
        doseStep: Double = 0.5,
    ) = CorrectionAdvisor.Input(
        startMgDl = start, trendMgDlPerMin = 0.0, onBoard = onBoard, recentCarbs = carbs,
        coefficients = coeffs, insulin = aspart, lowMgDl = 70.0, highMgDl = 180.0, targetMgDl = 110.0, drift = drift,
        doseStep = doseStep,
    )

    @Test
    fun `high with nothing on board - add the correction, rounded down`() {
        // (250 − 110) / 50 = 2.8 U → 2.5 U.
        val d = assertIs<CorrectionAdvisor.Decision.Add>(CorrectionAdvisor.decide(input(250.0)))
        assertEquals(2.5, d.units)
        assertEquals(250.0, d.settledMgDl, 0.5)
        assertTrue(d.settledWithMgDl in 110.0..130.0)
    }

    @Test
    fun `a 1 U pen step rounds the correction down to whole units`() {
        // (250 − 110) / 50 = 2.8 U → 2 U.
        assertEquals(2.0, assertIs<CorrectionAdvisor.Decision.Add>(CorrectionAdvisor.decide(input(250.0, doseStep = 1.0))).units)
    }

    @Test
    fun `enough insulin on board - wait`() {
        val d = CorrectionAdvisor.decide(input(250.0, onBoard = listOf(InsulinEvent(-30.0, 3.0, aspart))))
        assertIs<CorrectionAdvisor.Decision.Enough>(d)
        assertTrue(d.settledMgDl in 90.0..120.0)
    }

    @Test
    fun `too much on board - low ahead, carbs instead of insulin`() {
        val d = assertIs<CorrectionAdvisor.Decision.LowAhead>(
            CorrectionAdvisor.decide(input(120.0, onBoard = listOf(InsulinEvent(-20.0, 2.0, aspart)))),
        )
        assertTrue(d.minMgDl < 70.0)
        // Lifting ~20 mg/dL up to the 110 target at 5 mg/dL per gram.
        assertTrue(d.carbsGrams in 15..25, "carbs ${d.carbsGrams}")
    }

    @Test
    fun `a meal still absorbing counts against the insulin`() {
        val onBoard = listOf(InsulinEvent(-30.0, 3.0, aspart))
        val meal = listOf(CarbEvent(-30.0, 40.0, CarbCurve.of(CarbKind.MEDIUM)))
        // 3 U vs 40 g (= 4 U): the rest of the meal pushes it above the range.
        assertIs<CorrectionAdvisor.Decision.Add>(CorrectionAdvisor.decide(input(150.0, onBoard, meal)))
    }

    @Test
    fun `a weak basal turns "enough" into "add"`() {
        val onBoard = listOf(InsulinEvent(-60.0, 1.5, aspart))
        assertIs<CorrectionAdvisor.Decision.Enough>(CorrectionAdvisor.decide(input(200.0, onBoard)))
        val d = CorrectionAdvisor.decide(input(200.0, onBoard, drift = BasalDriftRate { 15.0 }))
        assertIs<CorrectionAdvisor.Decision.Add>(d)
    }

    private fun advise(g: Double, d: CorrectionAdvisor.Decision, bolusAgo: Long? = null) = GlucoseAdvice.advise(
        glucoseMgDl = g, trendMgDlPerMin = 0.0, minutesSinceGlucose = 1, bolusMinutesAgo = bolusAgo,
        iobUnits = 0.0, isfMgDl = 50.0, targetHighMgDl = 180.0, correction = d,
    )

    @Test
    fun `the advice speaks the prediction`() {
        val add = CorrectionAdvisor.decide(input(250.0))
        advise(250.0, add).let {
            assertEquals(GlucoseAdvice.Kind.CORRECT, it.kind)
            assertTrue("доколоть ≈2,5 ЕД" in it.text, it.text)
        }
        // Right after a bolus: wait for its peak first, but say what will be needed.
        advise(250.0, add, bolusAgo = 30).let {
            assertEquals(GlucoseAdvice.Kind.NO_STACKING, it.kind)
            assertTrue("дождись пика" in it.text && "≈2,5 ЕД" in it.text, it.text)
        }
        // In range and settling in range: nothing to say — the meal advice goes on.
        assertEquals(GlucoseAdvice.Kind.WAIT_TO_EAT, advise(120.0, CorrectionAdvisor.decide(input(120.0))).kind)
        // A low ahead beats everything below the low treatment.
        val low = CorrectionAdvisor.decide(input(120.0, onBoard = listOf(InsulinEvent(-20.0, 2.0, aspart))))
        assertEquals(GlucoseAdvice.Kind.TREAT_LOW, advise(120.0, low).kind)
    }

    @Test
    fun `after a bolus or a meal the hint is the forecast, not «inject now»`() {
        val forecast = mapOf(60 to 150.0, 120 to 140.0)
        val afterBolus = GlucoseAdvice.advise(
            glucoseMgDl = 130.0, trendMgDlPerMin = 0.0, minutesSinceGlucose = 1, bolusMinutesAgo = 40, forecastMgDl = forecast,
        )
        assertEquals(GlucoseAdvice.Kind.FORECAST, afterBolus.kind)
        assertTrue("через 1 ч ~8,3" in afterBolus.text && "через 2 ч ~7,8" in afterBolus.text, afterBolus.text)
        val afterMeal = GlucoseAdvice.advise(
            glucoseMgDl = 130.0, trendMgDlPerMin = 0.0, minutesSinceGlucose = 1, mealMinutesAgo = 30, forecastMgDl = forecast,
        )
        assertEquals(GlucoseAdvice.Kind.FORECAST, afterMeal.kind)
        // Nothing recent: the usual pre-bolus timing.
        val idle = GlucoseAdvice.advise(glucoseMgDl = 130.0, trendMgDlPerMin = 0.0, minutesSinceGlucose = 1, forecastMgDl = forecast)
        assertEquals(GlucoseAdvice.Kind.WAIT_TO_EAT, idle.kind)
    }

    @Test
    fun `a meal bolus without its food asks for the meal instead of treating a low`() {
        // 7 U just injected, the meal not recorded yet: the forecast sees «insulin without food».
        val d = CorrectionAdvisor.decide(input(160.0, onBoard = listOf(InsulinEvent(-5.0, 7.0, aspart))))
        val low = assertIs<CorrectionAdvisor.Decision.LowAhead>(d)
        val a = GlucoseAdvice.advise(
            glucoseMgDl = 160.0, trendMgDlPerMin = 0.0, minutesSinceGlucose = 1, bolusMinutesAgo = 5,
            iobUnits = 7.0, isfMgDl = 50.0, targetHighMgDl = 180.0, correction = low, bolusAwaitsMeal = true,
        )
        assertEquals(GlucoseAdvice.Kind.WAIT_TO_EAT, a.kind)
        assertTrue("запишите" in a.text && a.mealWaits != null, a.text)
        // Without the flag (a correction with no meal) the low warning stays.
        assertEquals(GlucoseAdvice.Kind.TREAT_LOW, advise(160.0, low, bolusAgo = 5).kind)
    }
}
