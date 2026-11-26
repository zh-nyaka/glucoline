package org.universalcgm.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Pins the meal-timing advice (owner feature 2026-11-26): the rule of 15 for lows, the
 * pre-bolus wait ladder (15/30/45/for-the-fall), the fresh-bolus hint, and no advice for
 * stale or missing data.
 */
class GlucoseAdviceTest {

    @Test
    fun `low glucose gets the rule of 15`() {
        val a = GlucoseAdvice.advise(3.2, minutesSinceGlucose = 2, bolusMinutesAgo = null)
        assertEquals(GlucoseAdvice.Kind.TREAT_LOW, a.kind)
        assertTrue("15 г" in a.text && "15 мин" in a.text)
    }

    @Test
    fun `in range with a fresh bolus means a 15 minute gap`() {
        val a = GlucoseAdvice.advise(6.0, minutesSinceGlucose = 1, bolusMinutesAgo = 5)
        assertEquals(GlucoseAdvice.Kind.WAIT_TO_EAT, a.kind)
        assertTrue("~15 мин" in a.text)
    }

    @Test
    fun `elevated glucose extends the wait`() {
        assertTrue("30 мин" in GlucoseAdvice.advise(8.5, 1, null).text)
        assertTrue("45 мин" in GlucoseAdvice.advise(11.0, 1, null).text)
    }

    @Test
    fun `high glucose waits for the fall first`() {
        val a = GlucoseAdvice.advise(15.0, 1, null)
        assertEquals(GlucoseAdvice.Kind.WAIT_FOR_FALL, a.kind)
        assertTrue("дождись снижения" in a.text)
    }

    @Test
    fun `stale or missing data gives no advice`() {
        assertEquals(GlucoseAdvice.Kind.NO_DATA, GlucoseAdvice.advise(null, 1, null).kind)
        assertEquals(GlucoseAdvice.Kind.NO_DATA, GlucoseAdvice.advise(6.0, null, null).kind)
        assertEquals(GlucoseAdvice.Kind.NO_DATA, GlucoseAdvice.advise(6.0, 30, null).kind)
    }
}
