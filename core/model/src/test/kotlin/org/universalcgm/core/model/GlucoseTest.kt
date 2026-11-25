package org.universalcgm.core.model

import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class GlucoseTest {
    @Test
    fun conversionUsesDocumentedFactor() {
        assertEquals(18.0182, GlucoseConversion.mmolToMgDl(1.0), 1e-9)
        assertEquals(100.0 / 18.0182, GlucoseConversion.mgDlToMmol(100.0), 1e-9)
    }

    @Test
    fun mmolRoundTripsThroughCanonicalMgDl() {
        for (tenths in 10..350) {
            val mmol = tenths / 10.0
            val mgDl = GlucoseUnit.MMOL_L.toMgDl(mmol)
            assertEquals(BigDecimal.valueOf(mmol).setScale(1), GlucoseUnit.MMOL_L.displayValue(mgDl))
        }
    }

    @Test
    fun mgDlDisplayIsRoundedHalfUp() {
        assertEquals(BigDecimal("101"), GlucoseUnit.MG_DL.displayValue(100.5))
        assertEquals(BigDecimal("5.6"), GlucoseUnit.MMOL_L.displayValue(100.90192))
    }

    @Test
    fun parsesCommaAndDot() {
        val a = parseGlucoseInput("5,6", GlucoseUnit.MMOL_L)
        val b = parseGlucoseInput(" 5.6 ", GlucoseUnit.MMOL_L)
        assertIs<GlucoseParseResult.Valid>(a)
        assertEquals(a, b)
        assertEquals(5.6 * 18.0182, a.mgDl, 1e-9)
    }

    @Test
    fun rejectsGarbageAndOutOfRange() {
        assertEquals(GlucoseParseResult.Empty, parseGlucoseInput("  ", GlucoseUnit.MMOL_L))
        assertEquals(GlucoseParseResult.NotANumber, parseGlucoseInput("5.6.1", GlucoseUnit.MMOL_L))
        assertEquals(GlucoseParseResult.NotANumber, parseGlucoseInput("-5", GlucoseUnit.MMOL_L))
        assertEquals(GlucoseParseResult.NotANumber, parseGlucoseInput("1e3", GlucoseUnit.MMOL_L))
        assertEquals(GlucoseParseResult.OutOfRange, parseGlucoseInput("0.5", GlucoseUnit.MMOL_L))
        assertEquals(GlucoseParseResult.OutOfRange, parseGlucoseInput("56", GlucoseUnit.MMOL_L))
        assertEquals(GlucoseParseResult.OutOfRange, parseGlucoseInput("700", GlucoseUnit.MG_DL))
    }

    @Test
    fun boundsAreInclusiveInBothUnits() {
        assertIs<GlucoseParseResult.Valid>(parseGlucoseInput("1.0", GlucoseUnit.MMOL_L))
        assertIs<GlucoseParseResult.Valid>(parseGlucoseInput("35.0", GlucoseUnit.MMOL_L))
        assertIs<GlucoseParseResult.Valid>(parseGlucoseInput("18", GlucoseUnit.MG_DL))
        assertIs<GlucoseParseResult.Valid>(parseGlucoseInput("630", GlucoseUnit.MG_DL))
    }
}
