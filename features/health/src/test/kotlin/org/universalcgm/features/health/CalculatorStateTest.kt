package org.universalcgm.features.health

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.universalcgm.core.model.InsulinDose
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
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

    @Test
    fun correctionGoesToTargetMinusInsulinOnBoard() {
        // 200 → target 125 (70..180 midpoint) = 75 mg/dL ÷ 40 = 1.875 → 2.0 U; − 1 U on board → 1.0 U
        val now = CalculatorNow(glucoseMgDl = 200.0, glucoseAgeMinutes = 2, iobUnits = 1.0)
        val c = state.correction(now, est)!!
        assertTrue(c.automatic)
        assertEquals(2.0, c.rawUnits, 1e-9)
        assertEquals(1.0, c.units, 1e-9)
    }

    @Test
    fun enoughInsulinOnBoardMeansZero() {
        val c = state.correction(CalculatorNow(glucoseMgDl = 200.0, glucoseAgeMinutes = 2, iobUnits = 3.0), est)!!
        assertEquals(0.0, c.units, 1e-9)
    }

    @Test
    fun staleGlucoseIsNotUsed() {
        assertNull(state.correction(CalculatorNow(glucoseMgDl = 200.0, glucoseAgeMinutes = 40), est))
    }

    @Test
    fun foodDoseUsesTheSelectedSpeedAndNeverLessThan15Min() {
        state.carbsText = "50"
        val r = state.foodDose(CalculatorNow(glucoseMgDl = 110.0, glucoseAgeMinutes = 1), est, english = false)!!
        assertEquals(5.0, r.units, 1e-9)
        assertTrue(r.waitMinutes >= 15)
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
}
