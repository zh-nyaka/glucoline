package org.universalcgm.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Pins the meal-timing advice (owner rules 2026-11-26): the first-two-digits pre-bolus
 * wait, trend-scaled lows, no stacking before the peak, and no advice for stale data.
 * All input thresholds are mg/dL (the rules come from an mg/dL-based source).
 */
class GlucoseAdviceTest {

    @Test
    fun `pre bolus wait is the first two digits of mg dl`() {
        // 132 mg/dL → 13 min wait
        val a = GlucoseAdvice.advise(132.0, trendMgDlPerMin = 0.0, minutesSinceGlucose = 1, bolusMinutesAgo = null, bolusPeaked = false)
        assertEquals(GlucoseAdvice.Kind.WAIT_TO_EAT, a.kind)
        assertTrue("~13 мин" in a.text, a.text)
        // 187 mg/dL → 18 min wait
        val b = GlucoseAdvice.advise(187.0, 0.0, 1, null, false)
        assertTrue("~18 мин" in b.text, b.text)
    }

    @Test
    fun `under 100 and flat means eat together`() {
        val a = GlucoseAdvice.advise(92.0, 0.1, 1, null, false)
        assertTrue("вместе с едой" in a.text, a.text)
    }

    @Test
    fun `fast fall scales the carbs`() {
        // 85 mg/dL falling 3/min → 15 g at that level? No: 85 ≥ 70, so this is the "fast
        // fall at ~85" branch — 15 g. 60 falling 3 → 20 g. 50 falling 3 → 30 g.
        val a = GlucoseAdvice.advise(85.0, -3.0, 1, null, false)
        assertEquals(GlucoseAdvice.Kind.TREAT_LOW, a.kind)
        assertTrue("15 г" in a.text, a.text)
        val b = GlucoseAdvice.advise(60.0, -3.0, 1, null, false)
        assertTrue("20 г" in b.text, b.text)
        val c = GlucoseAdvice.advise(50.0, -3.0, 1, null, false)
        assertTrue("30 г" in c.text, a.text)
    }

    @Test
    fun `high glucose with un peaked bolus says no stacking`() {
        val a = GlucoseAdvice.advise(220.0, 0.0, 1, bolusMinutesAgo = 60, bolusPeaked = false)
        assertEquals(GlucoseAdvice.Kind.NO_STACKING, a.kind)
        assertTrue("прогуляйся" in a.text, a.text)
    }

    @Test
    fun `peaked bolus allows the normal pre bolus advice`() {
        val a = GlucoseAdvice.advise(220.0, 0.0, 1, bolusMinutesAgo = 200, bolusPeaked = true)
        assertEquals(GlucoseAdvice.Kind.WAIT_TO_EAT, a.kind)
        assertTrue("~22 мин" in a.text, a.text)
    }

    @Test
    fun `stale or missing data gives no advice`() {
        assertEquals(GlucoseAdvice.Kind.NO_DATA, GlucoseAdvice.advise(null, 0.0, 1, null, false).kind)
        assertEquals(GlucoseAdvice.Kind.NO_DATA, GlucoseAdvice.advise(120.0, 0.0, null, null, false).kind)
        assertEquals(GlucoseAdvice.Kind.NO_DATA, GlucoseAdvice.advise(120.0, 0.0, 30, null, false).kind)
    }

    @Test
    fun `display unit is respected in the text`() {
        val mmol = GlucoseAdvice.advise(132.0, 0.0, 1, null, false, displayMmolL = true)
        assertTrue("7,3" in mmol.text || "7.3" in mmol.text, mmol.text)
        val mgdl = GlucoseAdvice.advise(132.0, 0.0, 1, null, false, displayMmolL = false)
        assertTrue("132" in mgdl.text, mgdl.text)
    }
}
