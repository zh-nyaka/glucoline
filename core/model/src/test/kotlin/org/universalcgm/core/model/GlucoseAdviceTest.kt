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
        // 132 mg/dL → 13 min by TD1 → the 15-min minimum
        val a = GlucoseAdvice.advise(132.0, trendMgDlPerMin = 0.0, minutesSinceGlucose = 1, bolusMinutesAgo = null, bolusPeaked = false)
        assertEquals(GlucoseAdvice.Kind.WAIT_TO_EAT, a.kind)
        assertTrue("~15 мин" in a.text, a.text)
        // 187 mg/dL → 18 min wait
        val b = GlucoseAdvice.advise(187.0, 0.0, 1, null, false)
        assertTrue("~18 мин" in b.text, b.text)
    }

    @Test
    fun `injection and meal are never together`() {
        val a = GlucoseAdvice.advise(92.0, 0.1, 1, null, false)
        assertTrue("вместе" !in a.text, a.text)
        assertTrue(a.mealWaits!!.values.all { it >= 15 }, a.text)
    }

    @Test
    fun `a low means treat it with glucose, no meal timing`() {
        val a = GlucoseAdvice.advise(62.0, 0.0, 1, null, false)
        assertEquals(GlucoseAdvice.Kind.TREAT_LOW, a.kind)
        assertTrue("купируй" in a.text, a.text)
        assertTrue("падает" !in a.text, a.text) // flat — no «falling 0.0»
        assertEquals(null, a.mealWaits)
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
    fun `carb advice lists sugar, skittles and caramel equivalents`() {
        // Owner request 2026-11-28: «в скобках — сколько это ложек сахара и конфет».
        // 20 g ≈ 5 tsp sugar, 22 Skittles, 4 caramels.
        val ru = GlucoseAdvice.advise(65.0, -2.5, 1, null, false).text
        assertTrue("ч. л. сахара" in ru, ru)
        assertTrue("скитлс" in ru, ru)
        assertTrue("карамельк" in ru, ru)
        val en = GlucoseAdvice.advise(65.0, -2.5, 1, null, false, english = true).text
        assertTrue("tsp sugar" in en, en)
        assertTrue("Skittles" in en, en)
        assertTrue("caramel" in en, en)
        // The plural forms are Russian-correct: 20 g → 4 «карамельки», 25 g → 5 «карамелек».
        assertTrue("4 карамельки" in GlucoseAdvice.advise(65.0, -2.5, 1, null, false).text)
        assertTrue("5 карамелек" in GlucoseAdvice.advise(100.0, -3.5, 1, null, false).text)
    }

    @Test
    fun `enough iob to reach target means wait, do not add`() {
        // Owner request 2026-11-28: 220 mg/dL, 2 U on board, ISF 60 → drop 120 ≥ excess
        // 40 (above the 180 target) → «подожди, не добавляй».
        val a = GlucoseAdvice.advise(
            220.0, 0.0, 1, bolusMinutesAgo = 40, bolusPeaked = false,
            iobUnits = 2.0, isfMgDl = 60.0, targetHighMgDl = 180.0, insulinEndsInMinutes = 320,
        )
        assertEquals(GlucoseAdvice.Kind.NO_STACKING, a.kind)
        assertTrue("2 ЕД" in a.text, a.text)
        assertTrue("Подожди" in a.text, a.text)
        assertTrue("не добавляй" in a.text, a.text)
        // The parenthetical shows the drop TO the norm — the excess above target, the
        // SAME number the calculator's «Коррекция» shows as «чтобы снизить на …» — not
        // the full IOB drop (owner report 2026-11-30: «в советах миллимоли неправильно
        // считает»). 220 − 180 = 40 mg/dL = 2,2 mmol/L, comma-separated.
        assertTrue("(−2,2 ммоль/л)" in a.text, a.text)
        val en = GlucoseAdvice.advise(
            220.0, 0.0, 1, bolusMinutesAgo = 40, bolusPeaked = false,
            iobUnits = 2.0, isfMgDl = 60.0, targetHighMgDl = 180.0, insulinEndsInMinutes = 320,
            english = true,
        )
        assertTrue("don't add more insulin" in en.text, en.text)
        assertTrue("(−2.2 mmol/L)" in en.text, en.text)
    }

    @Test
    fun `iob wait text follows the display unit`() {
        // mg/dL display: the drop to the norm is printed in mg/dL, 220 − 180 = 40.
        val a = GlucoseAdvice.advise(
            220.0, 0.0, 1, bolusMinutesAgo = 40, bolusPeaked = false,
            iobUnits = 2.0, isfMgDl = 60.0, targetHighMgDl = 180.0,
            displayMmolL = false,
        )
        assertTrue("(−40 мг/дл)" in a.text, a.text)
        assertTrue("220" in a.text, a.text)
    }

    @Test
    fun `insufficient iob falls through to the usual advice`() {
        // 1 U × ISF 30 = 30 mg/dL drop vs 220−180 = 40 excess → not enough: the classic
        // rage-bolusing ladder still applies.
        val a = GlucoseAdvice.advise(
            220.0, 0.0, 1, bolusMinutesAgo = 45, bolusPeaked = false,
            iobUnits = 1.0, isfMgDl = 30.0, targetHighMgDl = 180.0,
        )
        assertEquals(GlucoseAdvice.Kind.NO_STACKING, a.kind)
        assertTrue("не дублируй" in a.text, a.text)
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
        // 132 falling 1.5/min: 13 → ~7 (×0.6) → 15 minimum; 132 rising 1.5/min: 13 → ~19 (×1.5).
        val shorter = GlucoseAdvice.advise(132.0, -1.5, 1, null, false)
        assertTrue("~15 мин" in shorter.text, shorter.text)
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
