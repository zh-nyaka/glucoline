package org.universalcgm.core.model

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

/** Cycle-day math and the phase factors (owner request 2026-11-27). */
class MenstrualCycleTest {

    private val start = LocalDate.of(2026, 11, 1)

    @Test
    fun `day of cycle counts from one`() {
        assertEquals(1, MenstrualCycle.dayOfCycle(start, start))
        assertEquals(5, MenstrualCycle.dayOfCycle(start, start.plusDays(4)))
        // Owner 2026-12-15: wrapping at the cycle length (28+1 → day 1 of the next cycle).
        assertEquals(1, MenstrualCycle.dayOfCycle(start, start.plusDays(28)))
        assertEquals(1, MenstrualCycle.dayOfCycle(start, start.plusDays(56)))
        assertEquals(2, MenstrualCycle.dayOfCycle(start, start.plusDays(29)))
    }

    @Test
    fun `personal length changes the wrap`() {
        // A 32-day cycle: day 30 is still inside (not wrapped).
        assertEquals(30, MenstrualCycle.dayOfCycle(start, start.plusDays(29), 32))
        // A 26-day cycle: day 29 wraps to day 3.
        assertEquals(3, MenstrualCycle.dayOfCycle(start, start.plusDays(28), 26))
    }

    @Test
    fun `phase boundaries`() {
        assertEquals(MenstrualCycle.Phase.MENSTRUATION, MenstrualCycle.phase(1))
        assertEquals(MenstrualCycle.Phase.MENSTRUATION, MenstrualCycle.phase(5))
        assertEquals(MenstrualCycle.Phase.FOLLICULAR, MenstrualCycle.phase(6))
        assertEquals(MenstrualCycle.Phase.FOLLICULAR, MenstrualCycle.phase(13))
        assertEquals(MenstrualCycle.Phase.OVULATION, MenstrualCycle.phase(14))
        assertEquals(MenstrualCycle.Phase.LUTEAL, MenstrualCycle.phase(16))
        assertEquals(MenstrualCycle.Phase.LUTEAL, MenstrualCycle.phase(28))
    }

    @Test
    fun `phase boundaries for a 32-day cycle`() {
        // Length 32: ovulation ~day 18, luteal starts ~day 20.
        assertEquals(MenstrualCycle.Phase.FOLLICULAR, MenstrualCycle.phase(15, 32))
        assertEquals(MenstrualCycle.Phase.OVULATION, MenstrualCycle.phase(18, 32))
        assertEquals(MenstrualCycle.Phase.LUTEAL, MenstrualCycle.phase(21, 32))
        assertEquals(MenstrualCycle.Phase.LUTEAL, MenstrualCycle.phase(32, 32))
    }

    @Test
    fun `luteal reads more resistant follicular untouched`() {
        assertEquals(0.87, MenstrualCycle.isfFactor(20))
        assertEquals(0.90, MenstrualCycle.carbRatioFactor(20))
        assertEquals(1.0, MenstrualCycle.isfFactor(9))
        assertEquals(1.0, MenstrualCycle.carbRatioFactor(9))
        // Day 31 is past the 28-day length → the else branch keeps luteal factors.
        assertEquals(0.87, MenstrualCycle.isfFactor(31))
    }
}
