package org.universalcgm.core.model

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BasalRateTestTest {
    private val t0 = Instant.parse("2026-11-27T08:00:00Z")
    private val t1 = Instant.parse("2026-11-27T12:00:00Z")

    private fun glucose(minutes: Long, mgDl: Double) = Measurement(
        id = java.util.UUID.randomUUID(),
        measuredAt = t0.plusSeconds(minutes * 60),
        measuredAtOffset = null,
        receivedAt = t0,
        valueMgDl = mgDl,
        sourceType = MeasurementSource.CGM,
        sourceDriverId = "test",
        sessionRef = null,
        qualityStatus = QualityStatus.UNVERIFIED,
        trend = null,
        note = null,
    )

    @Test
    fun `flat glucose is stable`() {
        val r = BasalRateTest.analyze(
            listOf(glucose(0, 120.0), glucose(60, 122.0), glucose(120, 118.0), glucose(180, 120.0), glucose(240, 121.0)),
            t0, t1,
        )
        assertEquals(BasalRateTest.Result.Verdict.STABLE, r.verdict)
        assertEquals(1.0, r.driftMgDl!!, 1e-9)
    }

    @Test
    fun `rising glucose means basal too low`() {
        val r = BasalRateTest.analyze(
            listOf(glucose(0, 120.0), glucose(60, 140.0), glucose(120, 160.0), glucose(180, 175.0), glucose(240, 190.0)),
            t0, t1,
        )
        assertEquals(BasalRateTest.Result.Verdict.RISING, r.verdict)
        assertEquals(70.0, r.driftMgDl!!, 1e-9)
    }

    @Test
    fun `falling glucose means basal too high`() {
        val r = BasalRateTest.analyze(
            listOf(glucose(0, 150.0), glucose(60, 130.0), glucose(120, 110.0), glucose(180, 95.0), glucose(240, 80.0)),
            t0, t1,
        )
        assertEquals(BasalRateTest.Result.Verdict.FALLING, r.verdict)
    }

    @Test
    fun `dip below 70 aborts the test`() {
        val r = BasalRateTest.analyze(
            listOf(glucose(0, 120.0), glucose(60, 100.0), glucose(120, 65.0), glucose(180, 90.0), glucose(240, 110.0)),
            t0, t1,
        )
        assertEquals(BasalRateTest.Result.Verdict.ABORTED_LOW, r.verdict)
    }

    @Test
    fun `preconditions catch recent bolus and meal`() {
        val problems = BasalRateTest.checkPreconditions(
            glucoseMgDl = 120.0,
            trendMgDlPerMin = 0.2,
            lastBolusMinutesAgo = 120, // 2h — too recent
            lastMealMinutesAgo = 300,  // 5h — OK
        )
        assertEquals(1, problems.size)
        assertTrue("болюс" in problems[0])
    }
}
