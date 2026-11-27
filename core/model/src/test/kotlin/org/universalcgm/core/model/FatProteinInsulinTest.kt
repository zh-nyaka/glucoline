package org.universalcgm.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The protein & fat insulin formula (owner request 2026-11-27), per Evert AB,
 * Diabetes Spectr 2020;33:149–155 (PMC7228813), Table 1 — the Pankowska equation:
 * FPU = (p×4 + f×9)/100, 1 U per FPU (or personalized through the carb ratio),
 * durations 3/4/5/8 h at 1/2/3/>3 FPU.
 */
class FatProteinInsulinTest {

    @Test
    fun `fpu math and units through the carb ratio`() {
        // 40 g protein + 30 g fat → 160 + 270 = 430 kcal → 4.3 FPU.
        val d = FatProteinInsulin.compute(proteinGrams = 40.0, fatGrams = 30.0, carbRatioGPerUnit = 10.0)
        assertNotNull(d)
        assertEquals(4.3, d.fpu, 0.001)
        assertEquals(38.7, d.hiddenCarbsGrams, 0.001)
        assertEquals(3.87, d.units, 0.001)
        assertEquals(8.0, d.durationHours) // 4 whole FPUs → 8 h (Pankowska table)
        assertEquals(3, d.afterHours)
    }

    @Test
    fun `without a carb ratio the dose is the Pankowska 1 U per FPU`() {
        val d = FatProteinInsulin.compute(proteinGrams = 40.0, fatGrams = 30.0)
        assertNotNull(d)
        assertEquals(4.3, d.units, 0.001)
    }

    @Test
    fun `negligible protein fat gives no dosing`() {
        // 5×4 + 2×9 = 38 kcal → 0.38 FPU < 1.
        assertNull(FatProteinInsulin.compute(proteinGrams = 5.0, fatGrams = 2.0))
    }

    @Test
    fun `the article pizza example - 2 slices, 26 g protein 22 g fat`() {
        // Pankowska example from PMC7228813 Table 1: 302 kcal from fat+protein →
        // 3 FPU → 3 U over 5 h; through a 1:10 ratio 27.2 g late carbs → 2.72 U.
        val d = FatProteinInsulin.compute(proteinGrams = 26.0, fatGrams = 22.0, carbRatioGPerUnit = 10.0)
        assertNotNull(d)
        assertEquals(3.02, d.fpu, 0.001)
        assertEquals(5.0, d.durationHours) // exactly 3 FPU → 5 h (8 h only beyond 3)
        assertEquals(2.72, d.units, 0.01)
        assertEquals(3, d.afterHours)
    }

    @Test
    fun `duration ladder is 3 4 5 8 hours`() {
        fun dur(p: Double, f: Double) = FatProteinInsulin.compute(p, f)!!.durationHours
        assertEquals(3.0, dur(25.0, 0.0))   // 100 kcal → 1 FPU → 3 h
        assertEquals(4.0, dur(50.0, 0.0))   // 200 kcal → 2 FPU → 4 h
        assertEquals(5.0, dur(75.0, 0.0))   // 300 kcal → 3 FPU → 5 h
        assertEquals(5.0, dur(80.0, 0.0))   // 320 kcal → 3 whole FPU → 5 h (8 h from the 4th)
        assertEquals(8.0, dur(110.0, 0.0))  // 440 kcal → 4 FPU → 8 h
    }

    @Test
    fun `every catalog food has a composition and localized names`() {
        for (food in FoodCatalog.all) {
            assertTrue(food.carbsPer100g > 0, "carbs for ${food.name}")
            assertTrue(food.nameEn.isNotBlank(), "nameEn for ${food.name}")
            assertTrue(food.proteinPer100g >= 0 && food.fatPer100g >= 0, "protein/fat for ${food.name}")
        }
        // The БЖ marker separates real protein/fat foods from pure carbs.
        assertTrue(FoodCatalog.isFatProteinFood(FoodCatalog.byName("Nuts")!!))
        assertTrue(!FoodCatalog.isFatProteinFood(FoodCatalog.byName("Sugar")!!))
        // New catalog names resolve to a speed class.
        assertNotNull(FoodCatalog.kindFor("Пицца"))
    }
}
