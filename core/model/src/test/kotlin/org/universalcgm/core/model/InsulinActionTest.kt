package org.universalcgm.core.model

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Pins the dm61 exponential insulin curves (owner feature 2026-11-26): the analytic
 * activity must equal the numeric derivative of IOB, IOB must start at 1 and end at 0,
 * the activity peak must sit at the declared peak, and the catalog must stay consistent.
 */
class InsulinActionTest {
    private val aspart = InsulinCatalog.byId("aspart")!!

    @Test
    fun `iob starts full and ends empty`() {
        assertEquals(1.0, InsulinAction.iobRemaining(aspart, 0.0), 1e-9)
        assertEquals(1.0, InsulinAction.iobRemaining(aspart, aspart.delayMinutes - 1.0), 1e-9)
        assertEquals(0.0, InsulinAction.iobRemaining(aspart, (aspart.delayMinutes + aspart.durationMinutes + 1.0)), 1e-9)
        // Monotone decay in between.
        var prev = 1.0
        var t = aspart.delayMinutes.toDouble()
        while (t < aspart.durationMinutes) {
            val now = InsulinAction.iobRemaining(aspart, t)
            assertTrue(now <= prev + 1e-12, "IOB must not grow: $t")
            prev = now
            t += 5.0
        }
    }

    @Test
    fun `analytic activity equals the numeric derivative of iob`() {
        val h = 0.25 // minutes
        var t = aspart.delayMinutes + h
        while (t < aspart.durationMinutes - h) {
            val numeric = -(InsulinAction.iobRemaining(aspart, t + h) - InsulinAction.iobRemaining(aspart, t - h)) / (2 * h)
            val analytic = InsulinAction.activityPerHour(aspart, t) / 60.0
            assertTrue(abs(numeric - analytic) < 1e-6, "t=$t numeric=$numeric analytic=$analytic")
            t += 7.0
        }
    }

    @Test
    fun `activity peaks at the declared peak and is zero outside`() {
        assertEquals(0.0, InsulinAction.activityPerHour(aspart, 0.0), 1e-12)
        assertEquals(0.0, InsulinAction.activityPerHour(aspart, (aspart.delayMinutes + aspart.durationMinutes + 1.0)), 1e-12)
        val peakT = (aspart.delayMinutes + aspart.peakMinutes).toDouble()
        val atPeak = InsulinAction.activityPerHour(aspart, peakT)
        var max = 0.0
        var t = aspart.delayMinutes.toDouble()
        while (t <= aspart.durationMinutes) {
            max = maxOf(max, InsulinAction.activityPerHour(aspart, t))
            t += 1.0
        }
        assertTrue(abs(max - atPeak) / atPeak < 0.02, "max=$max atPeak=$atPeak")
    }

    @Test
    fun `basal curves are flat long and never negative`() {
        val tresiba = InsulinCatalog.byId("tresiba")!!
        assertTrue(InsulinAction.iobRemaining(tresiba, 20.0 * 60) > 0.1, "42h basal still active at 20h")
        assertEquals(0.0, InsulinAction.iobRemaining(tresiba, (tresiba.delayMinutes + tresiba.durationMinutes + 1.0)), 1e-9)
        var t = 0.0
        while (t < tresiba.delayMinutes + tresiba.durationMinutes) {
            assertTrue(InsulinAction.iobRemaining(tresiba, t) >= 0.0)
            assertTrue(InsulinAction.activityPerHour(tresiba, t) >= 0.0)
            t += 30.0
        }
    }

    @Test
    fun `catalog is consistent`() {
        val ids = InsulinCatalog.all.map { it.id }
        assertEquals(ids.size, ids.toSet().size, "ids must be unique")
        InsulinCatalog.all.forEach { p ->
            assertTrue(p.peakMinutes in 1 until p.durationMinutes, "peak within duration: ${p.id}")
            assertTrue(p.durationMinutes > 0 && p.delayMinutes >= 0)
            assertEquals(p, InsulinCatalog.byId(p.id))
        }
        // The requested insulins are present.
        for (id in listOf("fiasp", "aspart", "humalog", "actrapid", "rinfast", "rosinsulin-r", "tresiba", "lantus", "levemir", "toujeo")) {
            assertTrue(InsulinCatalog.byId(id) != null, "missing $id")
        }
    }
}
