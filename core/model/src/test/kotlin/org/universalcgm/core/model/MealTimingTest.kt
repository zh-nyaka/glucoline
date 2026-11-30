package org.universalcgm.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MealTimingTest {
    private val aspart = InsulinCatalog.byId("aspart")!!
    private val fiasp = InsulinCatalog.byId("fiasp")!!
    private val actrapid = InsulinCatalog.byId("actrapid")!!

    @Test
    fun mediumMealWithNovoRapidKeepsTheTd1Rule() {
        assertEquals(15, MealTiming.waitMinutes(150.0, 0.0, aspart, CarbKind.MEDIUM))
    }

    @Test
    fun fasterCarbsWaitLongerSlowerCarbsShorter() {
        val w = MealTiming.waitsByKind(150.0, 0.0, aspart)
        assertEquals(25, w[CarbKind.FAST])
        assertEquals(15, w[CarbKind.SLOW]) // computed −5, never under 15
    }

    @Test
    fun fasterInsulinWaitsLessHumanShortWaitsMore() {
        val fast = MealTiming.waitMinutes(150.0, 0.0, fiasp, CarbKind.MEDIUM)
        val slow = MealTiming.waitMinutes(150.0, 0.0, actrapid, CarbKind.MEDIUM)
        assertEquals(15, fast) // computed 5 → the 15-min minimum
        assertEquals(20, MealTiming.waitMinutes(300.0, 0.0, fiasp, CarbKind.MEDIUM))
        assertTrue(slow in 45..MealTiming.MAX_WAIT_MIN)
    }

    @Test
    fun injectionAndMealAreAlwaysAtLeast15MinApart() {
        listOf(80.0, 95.0, 300.0).forEach { g ->
            listOf(aspart, fiasp, actrapid).forEach { ins ->
                MealTiming.waitsByKind(g, -3.0, ins).values.forEach { assertTrue("$g ${ins.id} $it", it in 15..60) }
            }
        }
    }

    @Test
    fun trendShiftsTheWait() {
        val flat = MealTiming.waitMinutes(200.0, 0.0, aspart, CarbKind.MEDIUM)
        assertTrue(MealTiming.waitMinutes(200.0, -2.0, aspart, CarbKind.MEDIUM) < flat)
        assertTrue(MealTiming.waitMinutes(200.0, 2.0, aspart, CarbKind.MEDIUM) > flat)
    }
}
