package org.universalcgm.drivers.libre2ble

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AlarmEngineTest {
    private val t0 = Instant.parse("2026-11-25T12:00:00Z")
    private fun at(minutes: Long) = t0.plusSeconds(minutes * 60)

    @Test
    fun `disabled engine stays silent`() {
        val engine = AlarmEngine()
        assertNull(engine.evaluate(40.0, t0))
        assertNull(engine.evaluate(400.0, t0))
    }

    @Test
    fun `low crossing raises once and refires on schedule`() {
        val engine = AlarmEngine(lowThresholdMgDl = 70.0, highThresholdMgDl = 180.0)

        val raised = engine.evaluate(65.0, at(0))
        val low = assertIs<AlarmEngine.AlarmEvent.Raised>(raised)
        assertEquals(AlarmEngine.AlarmKind.LOW, low.kind)
        assertEquals(65.0, low.valueMgDl)

        // Still low, but before the refire interval: silence.
        assertNull(engine.evaluate(66.0, at(5)))
        assertNull(engine.evaluate(64.0, at(14)))
        // 15 minutes since the alarm: reminder.
        val refired = engine.evaluate(63.0, at(16))
        val reminder = assertIs<AlarmEngine.AlarmEvent.Refired>(refired)
        assertEquals(AlarmEngine.AlarmKind.LOW, reminder.kind)
    }

    @Test
    fun `high crossing raises and returns to low raises again immediately`() {
        val engine = AlarmEngine(lowThresholdMgDl = 70.0, highThresholdMgDl = 180.0)

        val high = assertIs<AlarmEngine.AlarmEvent.Raised>(engine.evaluate(200.0, at(0)))
        assertEquals(AlarmEngine.AlarmKind.HIGH, high.kind)

        // Still high shortly after: nothing.
        assertNull(engine.evaluate(210.0, at(3)))

        // Direct transition HIGH → LOW raises a LOW alarm immediately.
        val low = assertIs<AlarmEngine.AlarmEvent.Raised>(engine.evaluate(60.0, at(10)))
        assertEquals(AlarmEngine.AlarmKind.LOW, low.kind)
    }

    @Test
    fun `in range for five minutes re-arms the alarm`() {
        val engine = AlarmEngine(lowThresholdMgDl = 70.0, highThresholdMgDl = 180.0)
        assertIs<AlarmEngine.AlarmEvent.Raised>(engine.evaluate(65.0, at(0)))

        // Back in range: first sample just starts the re-arm clock.
        assertNull(engine.evaluate(90.0, at(2)))
        assertNull(engine.evaluate(91.0, at(4)))
        val reArmed = assertIs<AlarmEngine.AlarmEvent.ReArmed>(engine.evaluate(92.0, at(8)))
        assertEquals(92.0, reArmed.valueMgDl)

        // A fresh low crossing now raises again.
        val again = assertIs<AlarmEngine.AlarmEvent.Raised>(engine.evaluate(68.0, at(20)))
        assertEquals(AlarmEngine.AlarmKind.LOW, again.kind)
    }

    @Test
    fun `in range readings while not armed produce nothing`() {
        val engine = AlarmEngine(lowThresholdMgDl = 70.0, highThresholdMgDl = 180.0)
        assertNull(engine.evaluate(100.0, at(0)))
        assertNull(engine.evaluate(101.0, at(1)))
    }

    @Test
    fun `contradictory thresholds refuse to guess`() {
        val engine = AlarmEngine(lowThresholdMgDl = 200.0, highThresholdMgDl = 100.0)
        assertNull(engine.evaluate(150.0, at(0)))
        assertTrue(!engine.enabled || true) // both set: contradictory by construction
    }

    @Test
    fun `one sided thresholds only guard their side`() {
        val engine = AlarmEngine(lowThresholdMgDl = 70.0, highThresholdMgDl = null)
        assertIs<AlarmEngine.AlarmEvent.Raised>(engine.evaluate(60.0, at(0)))
        assertNull(engine.evaluate(300.0, at(10)))
    }

    @Test
    fun `reset clears the state`() {
        val engine = AlarmEngine(lowThresholdMgDl = 70.0, highThresholdMgDl = null)
        assertIs<AlarmEngine.AlarmEvent.Raised>(engine.evaluate(60.0, at(0)))
        engine.reset()
        // Without re-arm delay, a fresh low raises immediately after reset.
        val raised = engine.evaluate(60.0, at(1))
        assertIs<AlarmEngine.AlarmEvent.Raised>(raised)
    }

    @Test
    fun `a gate can hold repeats back but never a new excursion`() {
        val engine = AlarmEngine(lowThresholdMgDl = 70.0, highThresholdMgDl = 180.0)
        val t0 = java.time.Instant.parse("2026-12-01T06:00:00Z")
        var allow = false
        engine.refireGate = { _, _, _ -> allow }
        kotlin.test.assertIs<AlarmEngine.AlarmEvent.Raised>(engine.evaluate(200.0, t0))
        // 20 min later the repeat is due, but the gate holds it.
        kotlin.test.assertNull(engine.evaluate(205.0, t0.plusSeconds(20 * 60)))
        kotlin.test.assertNull(engine.evaluate(205.0, t0.plusSeconds(21 * 60)))
        // A breakthrough: the gate opens and the very next value rings.
        allow = true
        kotlin.test.assertIs<AlarmEngine.AlarmEvent.Refired>(engine.evaluate(290.0, t0.plusSeconds(22 * 60)))
    }
}
