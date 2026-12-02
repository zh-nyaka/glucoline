package org.universalcgm.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class BolusStrategyTest {
    private val aspart = InsulinCatalog.byId("aspart")!!
    private val coeffs = GlucoseCoefficients(carbRatio = 10.0, isfMgDl = 40.0)

    private fun input(
        start: Double = 120.0,
        grams: Double = 50.0,
        total: Double = 5.0,
        kind: CarbKind = CarbKind.MEDIUM,
        onBoard: List<InsulinEvent> = emptyList(),
        low: Double = 70.0,
        doseStep: Double = 0.5,
    ) = BolusStrategy.Input(
        startMgDl = start, trendMgDlPerMin = 0.0, onBoard = onBoard, recentCarbs = emptyList(),
        mealGrams = grams, mealCurve = CarbCurve.of(kind), totalUnits = total, insulin = aspart,
        coefficients = coeffs, lowMgDl = low, highMgDl = 180.0, targetMgDl = 110.0, doseStep = doseStep,
    )

    @Test
    fun `flat glucose without food or insulin stays flat`() {
        val curve = GlucosePredictor.predict(120.0, 0.0, emptyList(), emptyList(), coeffs)
        assertTrue(curve.all { kotlin.math.abs(it.mgDl - 120.0) < 1e-9 })
    }

    @Test
    fun `matched dose ends near the start`() {
        // 50 g at CR 10 = 5 U: the carbs add 200 mg/dL, the insulin removes 200 by the end.
        val carbs = listOf(CarbEvent(15.0, 50.0, CarbCurve.of(CarbKind.MEDIUM)))
        val insulin = listOf(InsulinEvent(0.0, 5.0, aspart))
        val curve = GlucosePredictor.predict(120.0, 0.0, insulin, carbs, coeffs, 480)
        assertEquals(120.0, curve.last().mgDl, 3.0)
    }

    @Test
    fun `strategy keeps the total and waits at least the minimum`() {
        val r = BolusStrategy.plan(input())
        assertEquals(5.0, r.plan.totalUnits, 1e-9)
        assertTrue(r.plan.mealOffsetMinutes >= MealTiming.MIN_WAIT_MIN)
        assertTrue(r.plan.score.cost <= r.singleShot.score.cost)
    }

    @Test
    fun `large slow meal is split so the insulin does not outrun the carbs`() {
        // One 10 U shot runs far ahead of 100 g of slow carbs and dips below the range;
        // part now + the rest after the meal stays in range.
        val r = BolusStrategy.plan(input(grams = 100.0, total = 10.0, kind = CarbKind.SLOW))
        assertTrue(r.singleShot.score.minMgDl < 70.0)
        assertEquals(2, r.plan.shots.size)
        assertTrue(r.plan.shots[1].offsetMinutes > r.plan.mealOffsetMinutes)
        assertEquals(10.0, r.plan.totalUnits, 1e-9)
        assertTrue(r.plan.score.minMgDl >= 70.0)
    }

    @Test
    fun `a shorter wait is preferred to cutting the dose`() {
        // Starting at 85 a long wait dips below 70; a 15-min wait does not — keep 4 U.
        val r = BolusStrategy.plan(input(start = 85.0, grams = 40.0, total = 4.0, kind = CarbKind.FAST))
        assertEquals(null, r.reducedFromUnits)
        assertEquals(4.0, r.plan.totalUnits, 1e-9)
        assertTrue(r.plan.score.minMgDl >= 70.0)
    }

    @Test
    fun `dose is lowered when insulin on board would drive a low`() {
        val onBoard = listOf(InsulinEvent(-30.0, 4.0, aspart))
        val r = BolusStrategy.plan(input(start = 100.0, grams = 30.0, total = 3.0, onBoard = onBoard))
        assertNotNull(r.reducedFromUnits)
        assertTrue(r.plan.totalUnits < 3.0)
    }

    @Test
    fun `a start under a raised range bottom does not cut the meal dose to zero`() {
        // Range bottom 5.0 mmol/L (90 mg/dL), glucose 4.7 (85): the start itself used to fail
        // «≥ low» and the loop cut 4 U to 0.
        val r = BolusStrategy.plan(input(start = 85.0, grams = 40.0, total = 4.0, kind = CarbKind.FAST, low = 90.0))
        assertTrue(r.plan.totalUnits > 0.0, r.toString())
        assertTrue(r.plan.score.minMgDl >= BolusStrategy.HYPO_MG_DL)
    }

    @Test
    fun `whole-unit pen steps — the split and the cuts stay on whole units`() {
        val r = BolusStrategy.plan(input(grams = 60.0, total = 6.0, kind = CarbKind.SLOW, doseStep = 1.0))
        r.plan.shots.forEach { assertEquals(0.0, it.units % 1.0, 1e-9, r.plan.shots.toString()) }
        val onBoard = listOf(InsulinEvent(-30.0, 4.0, aspart))
        val cut = BolusStrategy.plan(input(start = 100.0, grams = 30.0, total = 3.0, onBoard = onBoard, doseStep = 1.0))
        assertEquals(0.0, cut.plan.totalUnits % 1.0, 1e-9)
    }

    @Test
    fun `three shots are offered when they clearly beat two`() {
        // A big slow meal with fat-like long absorption: every plan stays whole-unit and safe;
        // when three shots win they keep the total and each is at least a pen step.
        val slow = CarbCurve { m -> (m / 480.0).coerceIn(0.0, 1.0) }
        val r = BolusStrategy.plan(
            BolusStrategy.Input(
                startMgDl = 120.0, trendMgDlPerMin = 0.0, onBoard = emptyList(), recentCarbs = emptyList(),
                mealGrams = 90.0, mealCurve = slow, totalUnits = 9.0, insulin = aspart,
                coefficients = coeffs, lowMgDl = 70.0, highMgDl = 180.0, targetMgDl = 110.0, doseStep = 1.0,
            ),
        )
        assertEquals(3, r.plan.shots.size, r.plan.shots.toString())
        assertEquals(9.0, r.plan.totalUnits, 1e-9)
        r.plan.shots.forEach { assertTrue(it.units >= 1.0 && it.units % 1.0 == 0.0) }
    }
}
