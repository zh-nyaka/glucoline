package org.universalcgm.core.model

import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pins the insulin-sensitivity estimator (owner feature 2026-11-26): a lone correction
 * bolus reproduces drop/units, meals and overlapping boluses are excluded, outliers are
 * skipped, the median and the 1800-rule reference match the documented formulas.
 */
class InsulinSensitivityEstimatorTest {
    private val t0 = Instant.parse("2026-11-20T12:00:00Z")

    private fun bolus(minutes: Long, units: Double) =
        InsulinDose(UUID.randomUUID(), t0.plusSeconds(minutes * 60), "aspart", units)

    private fun meal(minutes: Long, carbs: Double) =
        CarbMeal(UUID.randomUUID(), t0.plusSeconds(minutes * 60), carbs, CarbKind.MEDIUM)

    private fun glucose(minutes: Long, mgDl: Double) = Measurement(
        id = UUID.randomUUID(),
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
    fun `lone correction gives drop over units`() {
        val now = t0.plusSeconds(30 * 3600)
        val r = InsulinSensitivityEstimator.estimate(
            doses = listOf(bolus(0, 2.0)),
            meals = emptyList(),
            glucose = listOf(glucose(0, 200.0), glucose(240, 120.0)),
            now = now,
        )
        assertEquals(1, r.events.size)
        // Only the insulin that has acted by 4 h counts.
        assertEquals((200.0 - 120.0) / (2.0 * ACTED_4H), r.events[0].isfMgDl!!, 1e-9)
        assertEquals(40.0 / ACTED_4H, r.rawMedianIsfMgDl!!, 1e-9)
        // One event is not enough to dose with.
        assertNull(r.medianIsfMgDl)
    }

    @Test
    fun `meal near the bolus excludes the event`() {
        val now = t0.plusSeconds(30 * 3600)
        val r = InsulinSensitivityEstimator.estimate(
            doses = listOf(bolus(0, 2.0)),
            meals = listOf(meal(90, 40.0)), // meal 1.5h after the "correction"
            glucose = listOf(glucose(0, 200.0), glucose(240, 120.0)),
            now = now,
        )
        assertTrue(r.events.isEmpty())
        assertNull(r.medianIsfMgDl)
    }

    @Test
    fun `overlapping bolus excludes the event`() {
        val now = t0.plusSeconds(30 * 3600)
        val r = InsulinSensitivityEstimator.estimate(
            doses = listOf(bolus(0, 2.0), bolus(200, 3.0)),
            meals = emptyList(),
            glucose = listOf(glucose(0, 200.0), glucose(240, 120.0), glucose(440, 110.0)),
            now = now,
        )
        assertTrue(r.events.isEmpty())
    }

    @Test
    fun `tiny drop is unusable and median works over several events`() {
        val now = t0.plusSeconds(40 * 3600)
        // Three usable corrections 10h apart: 60/2, 90/3, 70/2 = 30, 30, 35 → median 30.
        val doses = listOf(bolus(0, 2.0), bolus(600, 3.0), bolus(1200, 1.0), bolus(1800, 2.0))
        val glucose = listOf(
            glucose(0, 180.0), glucose(240, 120.0), // 60/2
            glucose(600, 190.0), glucose(840, 100.0), // 90/3
            glucose(1200, 150.0), glucose(1440, 145.0), // drop 5 → unusable
            glucose(1800, 200.0), glucose(2040, 130.0), // 70/2
        )
        val r = InsulinSensitivityEstimator.estimate(doses, emptyList(), glucose, t0.plusSeconds(50 * 3600))
        assertEquals(4, r.events.size)
        assertNull(r.events[2].isfMgDl)
        assertEquals(3, r.usableCount)
        assertEquals(30.0 / ACTED_4H, r.rawMedianIsfMgDl!!, 1e-9)
        // Only 8 U over these days: the 1800 rule says ~450 mg/dL/U, so 30 is lifted to half of it.
        assertEquals(r.reference1800!! * InsulinSensitivityEstimator.MIN_OF_1800, r.medianIsfMgDl!!, 1e-9)
    }

    @Test
    fun `1800 rule reference over tdd`() {
        val now = t0.plusSeconds(30 * 3600)
        val doses = listOf(bolus(0, 2.0), bolus(600, 6.0), InsulinDose(UUID.randomUUID(), t0, "tresiba", 12.0))
        val glucose = listOf(glucose(0, 200.0), glucose(240, 120.0))
        val r = InsulinSensitivityEstimator.estimate(doses, emptyList(), glucose, now)
        // 20 U over 30 h = 1.25 days → TDD 16 → 1800/16 = 112.5.
        assertEquals(112.5, r.reference1800!!, 1e-9)
        assertTrue(r.tdd > 0)
    }
}

/** Share of an aspart dose that has acted 4 h after the injection. */
internal val ACTED_4H = 1 - InsulinAction.iobRemaining(InsulinCatalog.byId("aspart")!!, 240.0)
