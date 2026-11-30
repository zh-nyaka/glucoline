package org.universalcgm.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pins the ketoacidosis banner (owner request 2026-11-28): no banner when ketones are
 * normal or the measurement is stale, escalating wording for 0.6 / 1.6 / 3.0 mmol/L,
 * and the euglycemic-DKA note when glucose is not high.
 */
class KetoneAdviceTest {

    @Test
    fun `normal or missing ketones give no banner`() {
        assertNull(KetoneAdvice.advise(null, null, null))
        assertNull(KetoneAdvice.advise(0.3, 5, 100.0))
        assertNull(KetoneAdvice.advise(0.5, 5, 300.0))
    }

    @Test
    fun `stale measurement gives no banner`() {
        // Older than 12 h — re-measure instead of showing advice.
        assertNull(KetoneAdvice.advise(2.5, KetoneAdvice.STALE_MINUTES + 1, 300.0))
        // Fresh enough still advises.
        assertTrue(KetoneAdvice.advise(2.5, KetoneAdvice.STALE_MINUTES, 300.0) != null)
    }

    @Test
    fun `slight elevation says water and recheck`() {
        val a = KetoneAdvice.advise(0.9, 10, 120.0)
        assertEquals(GlucoseAdvice.Kind.KETONES, a?.kind)
        assertTrue("слегка повышены" in (a?.text ?: ""), a.toString())
        assertTrue("0,9" in (a?.text ?: ""), a.toString())
        assertTrue("перепроверьте" in (a?.text ?: ""), a.toString())
    }

    @Test
    fun `moderate elevation mentions ketoacidosis and doctor`() {
        val a = KetoneAdvice.advise(2.0, 10, 300.0)
        assertEquals(GlucoseAdvice.Kind.KETONES, a?.kind)
        assertTrue("кетоацидоза" in (a?.text ?: ""), a.toString())
        assertTrue("звоните врачу" in (a?.text ?: ""), a.toString())
        // High glucose → the insulin-shortage note.
        assertTrue("нехватки инсулина" in (a?.text ?: ""), a.toString())
    }

    @Test
    fun `high ketones say urgent`() {
        val a = KetoneAdvice.advise(3.5, 10, 280.0)
        assertEquals(GlucoseAdvice.Kind.KETONES, a?.kind)
        assertTrue("Срочно" in (a?.text ?: ""), a.toString())
        assertTrue("скорую" in (a?.text ?: ""), a.toString())
        assertTrue("базальный" in (a?.text ?: ""), a.toString())
    }

    @Test
    fun `normal glucose with elevated ketones notes euglycemic dka`() {
        val a = KetoneAdvice.advise(2.5, 10, 110.0)
        assertTrue("эугликемический" in (a?.text ?: ""), a.toString())
    }

    @Test
    fun `english text follows the flag`() {
        val a = KetoneAdvice.advise(2.0, 10, 300.0, english = true)
        assertTrue("ketoacidosis" in (a?.text ?: ""), a.toString())
        assertTrue("call your doctor" in (a?.text ?: ""), a.toString())
    }
}
