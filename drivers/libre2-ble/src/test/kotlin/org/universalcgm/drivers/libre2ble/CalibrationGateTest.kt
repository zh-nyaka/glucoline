package org.universalcgm.drivers.libre2ble

import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.QualityStatus
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class CalibrationGateTest {
    private val now = Instant.parse("2026-12-01T10:30:00Z")

    /** One CGM value per minute for the last [minutes] minutes, starting at [start], moving [rate]/min. */
    private fun series(minutes: Int, start: Double, rate: Double, noise: (Int) -> Double = { 0.0 }) =
        (minutes downTo 0).map { ago ->
            val t = now.minusSeconds(ago * 60L)
            Measurement(
                id = UUID.randomUUID(), measuredAt = t, measuredAtOffset = null, receivedAt = t,
                valueMgDl = start + rate * (minutes - ago) + noise(ago),
                sourceType = MeasurementSource.CGM, sourceDriverId = "libre2-ble-research",
                qualityStatus = QualityStatus.UNVERIFIED,
            )
        }

    private fun check(
        history: List<Measurement>,
        lastFrameAt: Instant? = now,
        pairs: List<RawCalibration.CalibrationPair> = emptyList(),
        meter: Double = 150.0,
    ) = CalibrationGate.check(meter, now, lastFrameAt, sensorMinute = 5000, history = history, pairs = pairs)

    @Test
    fun `stable level with a fresh frame is accepted`() {
        // ±2 mg/dL minute-to-minute noise must not flip a flat level to "unstable".
        assertEquals(CalibrationGate.Verdict.Accept, check(series(20, 150.0, 0.1) { if (it % 2 == 0) 2.0 else -2.0 }))
    }

    @Test
    fun `fast rise is rejected with its rate (owner export 2026-12-01 13-30)`() {
        val verdict = check(series(20, 190.0, 3.0))
        assertIs<CalibrationGate.Verdict.Reject>(verdict)
        assertEquals(CalibrationGate.UNSTABLE, verdict.reason)
        assertEquals(3.0, verdict.rateMgDlPerMin!!, 0.01)
    }

    @Test
    fun `fall is rejected too`() {
        val verdict = check(series(20, 200.0, -1.5))
        assertEquals(CalibrationGate.UNSTABLE, (verdict as CalibrationGate.Verdict.Reject).reason)
    }

    @Test
    fun `stale frame is rejected`() {
        val verdict = check(series(20, 150.0, 0.0), lastFrameAt = now.minusSeconds(4 * 60))
        assertEquals(CalibrationGate.STALE_FRAME, (verdict as CalibrationGate.Verdict.Reject).reason)
    }

    @Test
    fun `too little history right after a drop-out is rejected`() {
        val verdict = check(series(4, 150.0, 0.0))
        assertEquals(CalibrationGate.NOT_ENOUGH_DATA, (verdict as CalibrationGate.Verdict.Reject).reason)
    }

    @Test
    fun `the same meter value entered again is a duplicate`() {
        val previous = RawCalibration.CalibrationPair(rawAdc = 600, meterMgDl = 57.66, sensorMinute = 4999)
        val verdict = check(series(20, 58.0, 0.0), pairs = listOf(previous), meter = 57.66)
        assertEquals(CalibrationGate.DUPLICATE, (verdict as CalibrationGate.Verdict.Reject).reason)
    }

    @Test
    fun `a different value soon after is not a duplicate`() {
        val previous = RawCalibration.CalibrationPair(rawAdc = 600, meterMgDl = 57.66, sensorMinute = 4999)
        assertTrue(check(series(20, 70.0, 0.0), pairs = listOf(previous), meter = 70.0) is CalibrationGate.Verdict.Accept)
    }
}
