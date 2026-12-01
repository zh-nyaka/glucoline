package org.universalcgm.core.model

import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals

class MeterRecalibrationTest {
    private val t0 = Instant.parse("2026-11-30T00:00:00Z")

    private fun m(minute: Long, mgDl: Double, source: MeasurementSource = MeasurementSource.CGM) = Measurement(
        id = UUID.randomUUID(), measuredAt = t0.plus(Duration.ofMinutes(minute)), measuredAtOffset = null,
        receivedAt = t0, valueMgDl = mgDl, sourceType = source,
        sourceDriverId = if (source == MeasurementSource.CGM) "test" else Measurement.MANUAL_DRIVER_ID,
        sessionRef = null, qualityStatus = QualityStatus.UNVERIFIED, trend = null, note = null,
    )

    private fun valueAt(list: List<Measurement>, minute: Long) =
        list.single { it.sourceType == MeasurementSource.CGM && it.measuredAt == t0.plus(Duration.ofMinutes(minute)) }.valueMgDl

    @Test
    fun `the history passes through every meter value`() {
        // Calibrated at minute 0 (the sensor then reads the meter's 100), it drifts up to 200
        // by minute 600 while the meter says 150 there.
        val cgm = (5L..700L step 5).map { m(it, 100.0 + it / 6.0) }
        val meters = listOf(m(0, 100.0, MeasurementSource.MANUAL_METER), m(600, 150.0, MeasurementSource.MANUAL_METER))
        val fixed = MeterRecalibration.apply(cgm + meters)
        // Just after the first calibration: (almost) unchanged.
        assertEquals(cgm[0].valueMgDl, valueAt(fixed, 5), 2.5)
        // Right before the second meter value: onto it.
        assertEquals(150.0, valueAt(fixed, 600), 1.0)
        // Halfway: the drift is spread linearly (≈ 0.98 → 0.75).
        assertEquals(150.0 * 0.865, valueAt(fixed, 300), 3.0)
        // After the last meter value the driver's calibration rules: nothing moves.
        assertEquals(cgm.last().valueMgDl, valueAt(fixed, 700), 1e-9)
        // Meter rows themselves never move.
        assertEquals(listOf(100.0, 150.0), fixed.filter { it.sourceType == MeasurementSource.MANUAL_METER }.map { it.valueMgDl })
    }

    @Test
    fun `a first packet still on the old calibration does not bend the next hours`() {
        // Meter 100 at minute 0; the first packet after it still says 200, the rest 100.
        val cgm = listOf(m(-1, 200.0), m(1, 200.0)) + (2L..20L).map { m(it, 100.0) } + m(300, 100.0)
        val meters = listOf(m(0, 100.0, MeasurementSource.MANUAL_METER), m(600, 100.0, MeasurementSource.MANUAL_METER))
        val fixed = MeterRecalibration.apply(cgm + meters)
        assertEquals(100.0, valueAt(fixed, 300), 1.0)
    }

    @Test
    fun `without meter values nothing changes, far from them neither`() {
        val cgm = (0L..60L step 5).map { m(it, 180.0) }
        assertEquals(cgm, MeterRecalibration.apply(cgm))
        val far = listOf(m(0, 180.0), m(24 * 60, 180.0), m(24 * 60 + 2, 120.0, MeasurementSource.MANUAL_METER))
        assertEquals(180.0, valueAt(MeterRecalibration.apply(far), 0), 1e-6) // > 12 h before the only anchor
    }
}
