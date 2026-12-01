package org.universalcgm.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GlucoseBandsTest {
    private data class E(val start: Double, val value: Double?)

    @Test
    fun `band factor is the band median over the overall median`() {
        // 3 events at ~8 mmol/L with ISF 40, 3 events at ~15 mmol/L with ISF 30.
        val events = listOf(E(140.0, 40.0), E(150.0, 40.0), E(160.0, 40.0), E(270.0, 30.0), E(280.0, 30.0), E(290.0, 30.0))
        val f = GlucoseBands.factors(events, { it.start }, { it.value })
        assertNull(f[0].factor) // no events below 7
        assertEquals(1.0, f[1].factor!!, 1e-9) // overall median = 40 (index 3 of sorted 30,30,30,40,40,40)
        assertEquals(0.75, f[3].factor!!, 1e-9)
        assertEquals(3, f[3].count)
    }

    @Test
    fun `fewer than three events leave the band at no factor`() {
        val f = GlucoseBands.factors(listOf(E(270.0, 30.0), E(280.0, 30.0), E(100.0, 40.0)), { it.start }, { it.value })
        assertNull(f[3].factor)
    }

    @Test
    fun `correction integrates ISF band by band`() {
        // ISF 40 everywhere except ≥14 mmol/L (252 mg/dL), where a unit drops only 20.
        val c = GlucoseCoefficients(10.0, 40.0, isfFactors = listOf(1.0, 1.0, 1.0, 0.5))
        // 292 → 126: 40 mg/dL in the resistant band (2 U) + 126 mg/dL at 40 (3.15 U).
        assertEquals(2.0 + 126.0 / 40.0, c.correctionUnits(292.0, 126.0), 1e-9)
        assertEquals(0.0, c.correctionUnits(100.0, 126.0), 1e-9)
    }
}
