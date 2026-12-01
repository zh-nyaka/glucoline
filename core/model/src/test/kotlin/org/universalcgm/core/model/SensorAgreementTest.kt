package org.universalcgm.core.model

import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SensorAgreementTest {
    private val now = Instant.parse("2026-11-30T12:00:00Z")
    private val meterAt = now.minus(Duration.ofHours(1))

    private fun m(at: Instant, mgDl: Double, source: MeasurementSource) = Measurement(
        id = UUID.randomUUID(), measuredAt = at, measuredAtOffset = null, receivedAt = at, valueMgDl = mgDl,
        sourceType = source, sourceDriverId = if (source == MeasurementSource.CGM) "test" else Measurement.MANUAL_DRIVER_ID,
        sessionRef = null, qualityStatus = QualityStatus.UNVERIFIED, trend = null, note = null,
    )

    /** CGM every minute: [before] until the meter check, [after] from it on. */
    private fun cgm(before: Double, after: Double) = (-120..0).map { i ->
        val at = now.plus(Duration.ofMinutes(i.toLong()))
        m(at, if (at < meterAt) before else after, MeasurementSource.CGM)
    }

    private val meter = m(meterAt, 187.0, MeasurementSource.MANUAL_METER) // 10.4 mmol/L

    @Test
    fun `a sensor still reading high is flagged`() {
        // 30.11 07:49 in the owner's export: meter 10.4, sensor 14.1.
        val c = SensorAgreement.latest(cgm(254.0, 254.0) + meter, now)!!
        assertTrue(c.sensorReadsHigh)
        assertEquals(0.36, c.relative, 0.01)
    }

    @Test
    fun `a calibration that fixed it reads as agreement`() {
        val c = SensorAgreement.latest(cgm(254.0, 190.0) + meter, now)!!
        assertTrue(!c.disagrees)
    }

    @Test
    fun `small or old differences do not count`() {
        assertTrue(!SensorAgreement.latest(cgm(200.0, 200.0) + meter, now)!!.disagrees) // +7 %
        assertNull(SensorAgreement.latest(cgm(254.0, 254.0) + meter, now.plus(Duration.ofHours(7))))
    }

    @Test
    fun `the advice won't suggest a dose from a sensor reading high`() {
        val add = CorrectionAdvisor.Decision.Add(settledMgDl = 250.0, units = 2.5, settledWithMgDl = 125.0)
        val check = SensorAgreement.latest(cgm(254.0, 254.0) + meter, now)
        val a = GlucoseAdvice.advise(
            glucoseMgDl = 254.0, trendMgDlPerMin = 0.0, minutesSinceGlucose = 1, targetHighMgDl = 180.0,
            correction = add, sensorCheck = check,
        )
        assertEquals(GlucoseAdvice.Kind.NO_STACKING, a.kind)
        assertTrue("проверь пальцем" in a.text && "ЕД" !in a.text, a.text)
    }
}
