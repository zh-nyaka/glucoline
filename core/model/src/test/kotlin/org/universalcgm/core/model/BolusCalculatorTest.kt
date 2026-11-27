package org.universalcgm.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BolusCalculatorTest {

    @Test
    fun `carbs only with normal glucose`() {
        val r = BolusCalculator.calculate(
            carbsGrams = 40.0,
            glucoseMgDl = 120.0,
            carbRatioGPerUnit = 8.0,
            isfMgDlPerUnit = 40.0,
        )
        assertEquals(5.0, r.units, 1e-9)
        assertEquals(5.0, r.foodUnits, 1e-9)
        assertEquals(0.0, r.correctionUnits, 1e-9)
        assertEquals(12, r.waitMinutes) // 120 → 12 min
        assertTrue("Колю 5" in r.adviceText, r.adviceText)
        assertTrue("12 мин" in r.adviceText, r.adviceText)
    }

    @Test
    fun `high glucose adds correction`() {
        val r = BolusCalculator.calculate(
            carbsGrams = 40.0,
            glucoseMgDl = 180.0,
            carbRatioGPerUnit = 8.0,
            isfMgDlPerUnit = 40.0,
        )
        // 40/8 = 5U food + (180-120)/40 = 1.5U correction = 6.5U
        assertEquals(6.5, r.units, 1e-9)
        assertEquals(5.0, r.foodUnits, 1e-9)
        assertEquals(1.5, r.correctionUnits, 1e-9)
        assertTrue("коррекции" in r.adviceText, r.adviceText)
    }

    @Test
    fun `low glucose says eat together`() {
        val r = BolusCalculator.calculate(
            carbsGrams = 40.0,
            glucoseMgDl = 65.0,
            carbRatioGPerUnit = 8.0,
            isfMgDlPerUnit = 40.0,
        )
        assertEquals(5.0, r.units, 1e-9) // no correction below target
        assertTrue("сразу" in r.adviceText, r.adviceText)
    }

    @Test
    fun `falling trend shortens the wait`() {
        val r = BolusCalculator.calculate(
            carbsGrams = 40.0,
            glucoseMgDl = 140.0,
            carbRatioGPerUnit = 8.0,
            isfMgDlPerUnit = 40.0,
            trendMgDlPerMin = -2.0,
        )
        // 140 → 14 min, falling → ×0.6 = 8 min
        assertEquals(8, r.waitMinutes)
        assertTrue("короче" in r.adviceText, r.adviceText)
    }

    @Test
    fun `english text`() {
        val r = BolusCalculator.calculate(
            carbsGrams = 40.0,
            glucoseMgDl = 120.0,
            carbRatioGPerUnit = 8.0,
            isfMgDlPerUnit = 40.0,
            english = true,
        )
        assertTrue("Inject 5U" in r.adviceText, r.adviceText)
        assertTrue("12 min" in r.adviceText, r.adviceText)
    }

    @Test
    fun `correction units from mmol drop`() {
        // Drop 3 mmol/L = 54 mg/dL; ISF 40 mg/dL/U → 1.35U → rounded to 1.5U
        assertEquals(1.5, BolusCalculator.correctionUnits(3.0, 40.0), 1e-9)
        // Drop 5 mmol/L = 90 mg/dL; ISF 40 → 2.25U → rounded to 2.0U
        assertEquals(2.5, BolusCalculator.correctionUnits(5.0, 40.0), 1e-9)
        // Drop 2 mmol/L = 36 mg/dL; ISF 45 → 0.8U → rounded to 1.0U
        assertEquals(1.0, BolusCalculator.correctionUnits(2.0, 45.0), 1e-9)
    }
}
