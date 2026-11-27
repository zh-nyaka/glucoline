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
        assertEquals(29, MenstrualCycle.dayOfCycle(start, start.plusDays(28)))
    }

    @Test
    fun `phase boundaries`() {
        assertEquals(MenstrualCycle.Phase.MENSTRUATION, MenstrualCycle.phase(1))
        assertEquals(MenstrualCycle.Phase.MENSTRUATION, MenstrualCycle.phase(5))
        assertEquals(MenstrualCycle.Phase.FOLLICULAR, MenstrualCycle.phase(6))
        assertEquals(MenstrualCycle.Phase.FOLLICULAR, MenstrualCycle.phase(13))
        assertEquals(MenstrualCycle.Phase.OVULATION, MenstrualCycle.phase(14))
        assertEquals(MenstrualCycle.Phase.OVULATION, MenstrualCycle.phase(15))
        assertEquals(MenstrualCycle.Phase.LUTEAL, MenstrualCycle.phase(16))
        assertEquals(MenstrualCycle.Phase.LUTEAL, MenstrualCycle.phase(28))
    }

    @Test
    fun `luteal reads more resistant follicular untouched`() {
        assertEquals(0.87, MenstrualCycle.isfFactor(20))
        assertEquals(0.90, MenstrualCycle.carbRatioFactor(20))
        assertEquals(1.0, MenstrualCycle.isfFactor(9))
        assertEquals(1.0, MenstrualCycle.carbRatioFactor(9))
        // Day past the default length keeps the luteal factors.
        assertEquals(0.87, MenstrualCycle.isfFactor(31))
    }
}
