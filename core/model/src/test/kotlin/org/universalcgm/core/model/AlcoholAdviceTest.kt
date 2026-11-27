package org.universalcgm.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The drink recommendation engine (owner request 2026-11-27): proof + carbs →
 * the two effects. Vodka must read as "no rise now, drop later"; beer as
 * "meal-like rise"; the memo's bed-check line only appears with real alcohol.
 */
class AlcoholAdviceTest {

    private val vodka = AlcoholCatalog.byId("vodka")!!
    private val beer = AlcoholCatalog.byId("beer_light")!!
    private val liqueur = AlcoholCatalog.byId("liqueur")!!
    private val dryWine = AlcoholCatalog.byId("wine_dry")!!

    @Test
    fun `vodka has no carbs and lands in the risky mix`() {
        // One 50 ml shot is only LOW risk; a realistic 100 ml lands in MODERATE → risky mix.
        val shot = AlcoholAdvice.assess(vodka, volumeMl = 50.0)
        assertEquals(AlcoholAdvice.HypoRisk.LOW, shot.hypoRisk)
        val a = AlcoholAdvice.assess(vodka, volumeMl = 100.0, carbRatioGPerUnit = 10.0)
        assertEquals(AlcoholAdvice.Rise.NONE, a.rise)
        assertEquals(0.0, a.carbsGrams)
        assertEquals(31.56, a.alcoholGrams, 0.01)
        assertEquals(null, a.insulinUnits) // 0 carbs → nothing to cover
        val lines = AlcoholAdvice.recommendation(a, english = true)
        assertTrue(lines.any { it.contains("will not raise") })
        assertTrue(lines.any { it.contains("riskiest mix") })
    }

    @Test
    fun `beer rises like a small meal and estimates insulin`() {
        val a = AlcoholAdvice.assess(beer, volumeMl = 500.0, carbRatioGPerUnit = 10.0)
        assertEquals(17.5, a.carbsGrams, 0.01)
        assertEquals(AlcoholAdvice.Rise.MODERATE, a.rise)
        assertNotNull(a.insulinUnits)
        assertEquals(1.75, a.insulinUnits!!, 0.01)
        // 500 ml of 4.5% ≈ 17.7 g alcohol → LOW risk, no bedtime line.
        assertEquals(AlcoholAdvice.HypoRisk.LOW, a.hypoRisk)
        val lines = AlcoholAdvice.recommendation(a, english = false)
        assertTrue(lines.none { it.contains("Перед сном") })
    }

    @Test
    fun `liqueur is a large rise with high-alcohol warning when doubled`() {
        val a = AlcoholAdvice.assess(liqueur, volumeMl = 100.0)
        assertEquals(35.0, a.carbsGrams, 0.01)
        assertEquals(AlcoholAdvice.Rise.LARGE, a.rise)
        // 100 ml × 25% × 0.789 ≈ 19.7 g → LOW risk; 3× portion → HIGH.
        val heavy = AlcoholAdvice.assess(liqueur, volumeMl = 300.0)
        assertEquals(AlcoholAdvice.HypoRisk.HIGH, heavy.hypoRisk)
        val lines = AlcoholAdvice.recommendation(heavy, english = false)
        assertTrue(lines.any { it.contains("Перед сном") })
    }

    @Test
    fun `dry wine standard glass is a mild drink`() {
        val a = AlcoholAdvice.assess(dryWine, volumeMl = 150.0)
        assertEquals(0.45, a.carbsGrams, 0.01)
        assertEquals(AlcoholAdvice.Rise.NONE, a.rise)
        assertEquals(14.79, a.alcoholGrams, 0.01)
        assertEquals(AlcoholAdvice.HypoRisk.LOW, a.hypoRisk)
        assertEquals(2, a.suppressionHours) // 14.79 / 8 → ceil 2
    }

    @Test
    fun `bilingual recommendation lines exist for every drink`() {
        for (drink in AlcoholCatalog.all) {
            val a = AlcoholAdvice.assess(drink, drink.defaultVolumeMl.toDouble())
            val ru = AlcoholAdvice.recommendation(a, english = false)
            val en = AlcoholAdvice.recommendation(a, english = true)
            assertTrue(ru.size >= 3, "ru lines for ${drink.id}")
            assertTrue(en.size >= 3, "en lines for ${drink.id}")
        }
    }
}
