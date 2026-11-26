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
    fun `double arrows down ladder`() {
        // TD1: ⇊ at 110–120 → 20 g; 95–109 → 25; 80–94 → 30; 65–79 → 35; 50–64 → 40; <50 → 45.
        assertTrue("20 г" in GlucoseAdvice.advise(115.0, -3.5, 1, null, false).text)
        assertTrue("25 г" in GlucoseAdvice.advise(100.0, -3.5, 1, null, false).text)
        assertTrue("30 г" in GlucoseAdvice.advise(85.0, -3.5, 1, null, false).text)
        assertTrue("35 г" in GlucoseAdvice.advise(70.0, -3.5, 1, null, false).text)
        assertTrue("40 г" in GlucoseAdvice.advise(55.0, -3.5, 1, null, false).text)
        assertTrue("45 г" in GlucoseAdvice.advise(45.0, -3.5, 1, null, false).text)
        assertTrue("глюкагон" in GlucoseAdvice.advise(45.0, -3.5, 1, null, false).text)
    }

    @Test
    fun `flat or slow fall keeps the classic 15`() {
        val a = GlucoseAdvice.advise(65.0, -1.5, 1, null, false)
        assertEquals(GlucoseAdvice.Kind.TREAT_LOW, a.kind)
        assertTrue("20 г" in a.text, a.text)
        assertTrue("15 мин" in a.text, a.text)
    }

    @Test
    fun `rage bolusing ladder`() {
        // TD1 system 06: <90 min since correction — don't redose; 90–180 — still working;
        // >180 — IOB near zero, correct again.
        val early = GlucoseAdvice.advise(220.0, 0.0, 1, bolusMinutesAgo = 45, bolusPeaked = false)
        assertEquals(GlucoseAdvice.Kind.NO_STACKING, early.kind)
        assertTrue("не дублируй" in early.text, early.text)
        val mid = GlucoseAdvice.advise(220.0, 0.0, 1, bolusMinutesAgo = 120, bolusPeaked = false)
        assertEquals(GlucoseAdvice.Kind.NO_STACKING, mid.kind)
        assertTrue("жди" in mid.text, mid.text)
        val late = GlucoseAdvice.advise(220.0, 0.0, 1, bolusMinutesAgo = 200, bolusPeaked = true)
        assertEquals(GlucoseAdvice.Kind.WAIT_TO_EAT, late.kind)
        assertTrue("корректировать" in late.text, late.text)
    }

    @Test
    fun `falling arrow shortens and rising extends the wait`() {
        // 132 falling 1.5/min: 13 → ~7 (×0.6); 132 rising 1.5/min: 13 → ~19 (×1.5).
        val shorter = GlucoseAdvice.advise(132.0, -1.5, 1, null, false)
        assertTrue("~7 мин" in shorter.text, shorter.text)
        assertTrue("короче" in shorter.text, shorter.text)
        val longer = GlucoseAdvice.advise(132.0, 1.5, 1, null, false)
        assertTrue("~19 мин" in longer.text, longer.text)
        assertTrue("дольше" in longer.text, longer.text)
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
