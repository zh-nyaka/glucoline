package org.universalcgm.features.health

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.universalcgm.core.model.CarbCurve
import org.universalcgm.core.model.CarbEvent
import org.universalcgm.core.model.CarbKind
import org.universalcgm.core.model.CorrectionAdvisor
import org.universalcgm.core.model.InsulinCatalog
import org.universalcgm.core.model.InsulinDose
import org.universalcgm.core.model.InsulinEvent
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class CalculatorStateTest {
    private val t0 = Instant.parse("2026-11-30T12:00:00Z")
    private lateinit var state: CalculatorState

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val vm = CalculatorViewModel(null, null, null, null, Clock.fixed(t0, ZoneOffset.UTC))
        state = CalculatorState(vm, 0)
    }

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private val est = CalculatorEstimates(isfMgDl = 40.0, carbRatio = 10.0)

    private val aspart = InsulinCatalog.byId("aspart")!!

    @Test
    fun correctionGoesToTargetByTheForecast() {
        // 200 → target 125 (70..180 midpoint) = 75 mg/dL ÷ 40 = 1.875: the formula rounds to
        // 2.0 U, the forecast rounds DOWN to a safe 1 U (whole pen steps by default).
        val c = state.correction(CalculatorNow(glucoseMgDl = 200.0, glucoseAgeMinutes = 2), est)!!
        assertTrue(c.automatic)
        assertEquals(2.0, c.rawUnits, 1e-9)
        assertIs<CorrectionAdvisor.Decision.Add>(c.forecast)
        assertEquals(1.0, c.units, 1e-9)
    }

    @Test
    fun enoughInsulinOnBoardMeansZero() {
        val now = CalculatorNow(
            glucoseMgDl = 200.0, glucoseAgeMinutes = 2, iobUnits = 2.0,
            recentInsulin = listOf(InsulinEvent(-30.0, 2.0, aspart)),
        )
        val c = state.correction(now, est)!!
        assertIs<CorrectionAdvisor.Decision.Enough>(c.forecast)
        assertEquals(0.0, c.units, 1e-9)
    }

    @Test
    fun aMealStillAbsorbingRaisesTheCorrection() {
        val now = CalculatorNow(
            glucoseMgDl = 150.0, glucoseAgeMinutes = 2,
            recentCarbs = listOf(CarbEvent(-30.0, 30.0, CarbCurve.of(CarbKind.MEDIUM))),
        )
        // In range now, but 30 g with no bolus will push it far above the target.
        val c = state.correction(now, est)!!
        assertTrue(c.units >= 2.5, "units=${c.units}")
    }

    @Test
    fun aTypedDropKeepsThePlainFormula() {
        state.dropText = "2"
        val c = state.correction(CalculatorNow(glucoseMgDl = 200.0, glucoseAgeMinutes = 2, iobUnits = 0.5), est)!!
        assertNull(c.forecast)
        // 2 mmol/L = 36 mg/dL ÷ 40 = 0.9 → 1 U; − 0.5 on board = 0.4 → 0 whole pen steps.
        assertEquals(0.0, c.units, 1e-9)
    }

    @Test
    fun staleGlucoseIsNotUsed() {
        assertNull(state.correction(CalculatorNow(glucoseMgDl = 200.0, glucoseAgeMinutes = 40), est))
    }

    @Test
    fun mealPlanKeepsTheTotalAndNeverEatsSoonerThan15Min() {
        state.carbsText = "50"
        val plan = state.mealPlan(CalculatorNow(glucoseMgDl = 110.0, glucoseAgeMinutes = 1, targetMgDl = 110.0), est)!!
        assertEquals(5.0, plan.totalUnits, 1e-9)
        val strategy = plan.strategy!!
        assertEquals(5.0, strategy.plan.totalUnits, 1e-9)
        assertTrue(strategy.plan.mealOffsetMinutes >= 15)
    }

    @Test
    fun theWaitStaysWithTheDashboardRule() {
        // Owner report 2026-12-01: at 5.4 mmol/L with fast carbs the calculator said 45 min
        // while the dashboard rule said 15. Now it starts from the rule and adds ≤ 10 min.
        state.carbsText = "30"
        state.carbKind = CarbKind.FAST
        val now = CalculatorNow(glucoseMgDl = 97.0, glucoseAgeMinutes = 1, trendMgDlPerMin = 0.0)
        val plan = state.mealPlan(now, est)!!
        val rule = org.universalcgm.core.model.MealTiming.waitMinutes(97.0, 0.0, null, CarbKind.FAST)
        assertEquals(rule, plan.fallbackWaitMinutes)
        val wait = plan.strategy!!.plan.mealOffsetMinutes
        assertTrue(wait in rule..rule + MealPlanning.WAIT_REFINE_MIN, "wait=$wait rule=$rule")
    }

    @Test
    fun withoutFreshGlucoseThereIsNoStrategyButStillADose() {
        state.carbsText = "50"
        val plan = state.mealPlan(CalculatorNow(glucoseMgDl = 110.0, glucoseAgeMinutes = 40), est)!!
        assertNull(plan.strategy)
        assertEquals(5.0, plan.totalUnits, 1e-9)
        assertTrue(plan.fallbackWaitMinutes >= 15)
    }

    @Test
    fun highGlucoseBandFactorStrengthensTheCorrection() {
        // 300 → 125 at ISF 40 = 4.4 U; with ×0.5 above 14 mmol/L (252) the top 48 mg/dL cost double.
        val plain = state.correction(CalculatorNow(glucoseMgDl = 300.0, glucoseAgeMinutes = 1), est)!!
        state.editBand(3, "0,5")
        val banded = state.correction(CalculatorNow(glucoseMgDl = 300.0, glucoseAgeMinutes = 1), est)!!
        assertEquals(4.0, plain.units, 1e-9) // 4.375 → down to 4.0
        assertEquals(5.0, banded.units, 1e-9) // 48/20 + 127/40 = 2.4 + 3.175 = 5.575 → down to 5
    }

    @Test
    fun onlyBolusInsulinCountsOnBoard() {
        val doses = listOf(
            InsulinDose(UUID.randomUUID(), t0.minusSeconds(30 * 60), "aspart", 4.0),
            InsulinDose(UUID.randomUUID(), t0.minusSeconds(30 * 60), "lantus", 20.0),
        )
        val iob = CalculatorViewModel.bolusOnBoard(doses, t0)
        assertTrue(iob in 2.0..4.0, "iob=$iob")
    }

    @Test
    fun aMixedMealCountsEveryPartAndTheProteinAndFat() {
        // 20 g fast + 40 g slow at CR 10 = 6 U; protein 30 g + fat 20 g = 3 FPU → 27 g late carbs → 2.7 U.
        state.carbsText = "20"
        state.carbKind = CarbKind.FAST
        state.addPart()
        state.parts[1].carbsText = "40"
        state.parts[1].kind = CarbKind.SLOW
        state.proteinText = "30"
        state.fatText = "20"
        val now = CalculatorNow(glucoseMgDl = 120.0, glucoseAgeMinutes = 1, targetMgDl = 120.0, trendMgDlPerMin = 0.0)
        val plan = state.mealPlan(now, est)!!
        assertEquals(6.0, plan.foodUnits, 1e-9)
        assertEquals(2.7, plan.fatProteinUnits, 0.01)
        assertEquals(9.0, plan.totalUnits, 1e-9) // 8.7 → 9 (whole pen steps)
        assertEquals(CarbKind.SLOW, plan.mainKind)
        // The wait sits between the fast and the slow rule — weighted by the carbs.
        val fast = org.universalcgm.core.model.MealTiming.waitMinutes(120.0, 0.0, null, CarbKind.FAST)
        val slow = org.universalcgm.core.model.MealTiming.waitMinutes(120.0, 0.0, null, CarbKind.SLOW)
        assertTrue(plan.fallbackWaitMinutes in minOf(fast, slow)..maxOf(fast, slow))
        assertTrue(plan.strategy != null)
    }

    @Test
    fun carbsFromTheLabelPer100GramsTimesWeight() {
        val part = state.parts.first()
        part.switchToLabel(true)
        part.per100Text = "60"
        part.weightText = "50"
        // 60 g per 100 g × 50 g = 30 g at CR 10 → 3 U.
        val now = CalculatorNow(glucoseMgDl = 120.0, glucoseAgeMinutes = 1, targetMgDl = 120.0, trendMgDlPerMin = 0.0)
        assertEquals(3.0, state.mealPlan(now, est)!!.foodUnits, 1e-9)
        // Back to grams keeps the counted carbs; a new part opens the same way as the last one.
        state.addPart()
        assertTrue(state.parts[1].byLabel)
        part.switchToLabel(false)
        assertEquals("30", part.carbsText)
    }

    @Test
    fun aLabelOver100GramsPer100IsNotCounted() {
        val part = state.parts.first()
        part.switchToLabel(true)
        part.per100Text = "120"
        part.weightText = "50"
        assertTrue(part.per100Invalid)
        assertEquals(null, part.carbsGrams())
    }

    @Test
    fun proteinAndFatFromTheLabelShareTheWeightAndAddToTheMealFields() {
        val part = state.parts.first()
        state.switchPart(part, true)
        part.per100Text = "10"
        part.proteinPer100Text = "20"
        part.fatPer100Text = "10"
        part.weightText = "200"
        state.proteinText = "5"
        // 200 g: 20 g carbs, 40 + 5 g protein, 20 g fat.
        assertEquals(20.0, part.carbsGrams()!!, 1e-9)
        assertEquals(45.0, state.proteinGrams(), 1e-9)
        assertEquals(20.0, state.fatGrams(), 1e-9)
        // Back to grams: the label's protein & fat move into the meal's fields.
        state.switchPart(part, false)
        assertEquals("20", part.carbsText)
        assertEquals(45.0, state.proteinGrams(), 1e-9)
        assertEquals(20.0, state.fatGrams(), 1e-9)
    }

    @Test
    fun aLabelOver100GramsInTotalIsNotCounted() {
        val part = state.parts.first()
        state.switchPart(part, true)
        part.per100Text = "60"
        part.proteinPer100Text = "30"
        part.fatPer100Text = "20"
        part.weightText = "100"
        assertTrue(part.per100Invalid)
        assertEquals(null, part.carbsGrams())
        assertEquals(0.0, state.proteinGrams(), 1e-9)
    }

    @Test
    fun recordingTheMealMarksItUntilTheInputsChange() {
        state.carbsText = "30"
        val now = CalculatorNow(glucoseMgDl = 120.0, glucoseAgeMinutes = 1, targetMgDl = 120.0, trendMgDlPerMin = 0.0)
        val plan = state.mealPlan(now, est)!!
        assertFalse(state.mealRecorded)
        state.recordMeal(plan)
        assertTrue(state.mealRecorded)
        // A different meal is a new one — the button is offered again.
        state.carbsText = "40"
        assertFalse(state.mealRecorded)
    }
}
