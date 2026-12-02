package org.universalcgm.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MealMixTest {
    private val fast = CarbCurve.of(CarbKind.FAST)
    private val slow = CarbCurve.of(CarbKind.SLOW)

    @Test
    fun `parts mix by weight`() {
        val (grams, curve) = MealMix.combine(listOf(MealMix.Part(20.0, fast), MealMix.Part(60.0, slow)))!!
        assertEquals(80.0, grams)
        val at = 45.0
        assertEquals((20 * fast.absorbedFraction(at) + 60 * slow.absorbedFraction(at)) / 80, curve.absorbedFraction(at), 1e-9)
        assertEquals(1.0, curve.absorbedFraction(1000.0), 1e-9)
        assertNull(MealMix.combine(listOf(MealMix.Part(0.0, fast))))
    }

    @Test
    fun `protein and fat rise late`() {
        val tail = MealMix.fatProteinCurve(slow)
        assertEquals(0.0, tail.absorbedFraction(60.0), 1e-9)
        assertEquals(slow.absorbedFraction(60.0), tail.absorbedFraction(150.0), 1e-9)
    }
}
