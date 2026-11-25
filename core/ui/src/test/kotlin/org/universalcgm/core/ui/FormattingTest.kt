package org.universalcgm.core.ui

import org.universalcgm.core.model.GlucoseConversion
import org.universalcgm.core.model.GlucoseUnit
import java.time.Duration
import java.time.Instant
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals

class FormattingTest {
    private val ru = Locale.forLanguageTag("ru-RU")

    @Test
    fun valueUsesLocaleDecimalSeparator() {
        val mg = GlucoseConversion.mmolToMgDl(5.6)
        assertEquals("5,6", GlucoseFormat.value(mg, GlucoseUnit.MMOL_L, ru))
        assertEquals("5.6", GlucoseFormat.value(mg, GlucoseUnit.MMOL_L, Locale.US))
        assertEquals("101", GlucoseFormat.value(mg, GlucoseUnit.MG_DL, ru))
    }

    @Test
    fun ageBuckets() {
        val now = Instant.parse("2026-11-24T12:00:00Z")
        fun ago(min: Long) = now.minus(Duration.ofMinutes(min))
        assertEquals(Age.JustNow, Age.of(now, now))
        assertEquals(Age.Minutes(5), Age.of(ago(5), now))
        assertEquals(Age.HoursMinutes(2, 5), Age.of(ago(125), now))
        assertEquals(Age.Days(3), Age.of(ago(3 * 1440 + 10), now))
        assertEquals(Age.Future, Age.of(now.plus(Duration.ofMinutes(10)), now))
    }
}
