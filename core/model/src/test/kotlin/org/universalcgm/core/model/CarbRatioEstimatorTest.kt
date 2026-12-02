package org.universalcgm.core.model

import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pins the carb-ratio estimator (owner feature 2026-11-26): flat-glucose events reproduce
 * carbs/units exactly, rising glucose lowers the ratio, outliers are excluded, the median
 * and the 500/1800-rule references match the documented formulas.
 */
class CarbRatioEstimatorTest {
    private val t0 = Instant.parse("2026-11-20T12:00:00Z")
    private val isf = 40.0 // mg/dL per unit

    private fun meal(minutes: Long, carbs: Double, kind: CarbKind = CarbKind.MEDIUM) =
        CarbMeal(UUID.randomUUID(), t0.plusSeconds(minutes * 60), carbs, kind)

    private fun bolus(minutes: Long, units: Double, kind: InsulinKind = InsulinKind.RAPID) =
        InsulinDose(UUID.randomUUID(), t0.plusSeconds(minutes * 60), if (kind == InsulinKind.RAPID) "aspart" else "actrapid", units)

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
    fun `flat glucose event gives carbs over units`() {
        val now = t0.plusSeconds(30 * 3600)
        val r = CarbRatioEstimator.estimate(
            meals = listOf(meal(0, 48.0)),
            doses = listOf(bolus(0, 6.0)),
            glucose = listOf(glucose(-5, 120.0), glucose(0, 122.0), glucose(240, 121.0), glucose(245, 120.0)),
            isfMgDl = isf,
            now = now,
        )
        assertEquals(1, r.events.size)
        // start = 122 (nearest to t0), end = 121 (nearest to t0+4h); only the insulin that has
        // acted by 4 h counts: CR = 48/(6·(1 − IOB(240)) + (121-122)/40)
        val acted = 6.0 * (1 - InsulinAction.iobRemaining(InsulinCatalog.byId("aspart")!!, 240.0))
        assertEquals(48.0 / (acted + (121.0 - 122.0) / 40.0), r.events[0].carbRatio!!, 1e-9)
        assertEquals(48.0 / (acted + (121.0 - 122.0) / 40.0), r.medianCarbRatio!!, 1e-9)
    }

    @Test
    fun `rising glucose lowers the ratio and falling raises it`() {
        val now = t0.plusSeconds(30 * 3600)
        val flat = CarbRatioEstimator.estimate(listOf(meal(0, 40.0)), listOf(bolus(0, 5.0)), listOf(glucose(0, 100.0), glucose(240, 100.0)), isf, now)
        val rose = CarbRatioEstimator.estimate(listOf(meal(0, 40.0)), listOf(bolus(0, 5.0)), listOf(glucose(0, 100.0), glucose(240, 140.0)), isf, now)
        val fell = CarbRatioEstimator.estimate(listOf(meal(0, 40.0)), listOf(bolus(0, 5.0)), listOf(glucose(0, 100.0), glucose(240, 60.0)), isf, now)
        assertTrue(rose.medianCarbRatio!! < flat.medianCarbRatio!!)
        assertTrue(fell.medianCarbRatio!! > flat.medianCarbRatio!!)
    }

    @Test
    fun `meal without bolus or without glucose is skipped`() {
        val now = t0.plusSeconds(30 * 3600)
        val r = CarbRatioEstimator.estimate(
            meals = listOf(meal(0, 40.0), meal(600, 30.0)),
            doses = listOf(bolus(0, 5.0)),
            glucose = listOf(glucose(0, 100.0), glucose(240, 100.0)), // nothing near meal 600
            isfMgDl = isf,
            now = now,
        )
        assertEquals(1, r.events.size)
        assertEquals(0, r.events[0].meal.carbsGrams.compareTo(40.0))
    }

    @Test
    fun `a pre-bolus 30 min ahead and a split second shot both count`() {
        val now = t0.plusSeconds(30 * 3600)
        val r = CarbRatioEstimator.estimate(
            meals = listOf(meal(0, 40.0)),
            doses = listOf(bolus(-30, 3.0), bolus(90, 1.0)),
            glucose = listOf(glucose(0, 100.0), glucose(240, 100.0)),
            isfMgDl = isf,
            now = now,
        )
        assertEquals(1, r.events.size)
        val aspart = InsulinCatalog.byId("aspart")!!
        val acted = 3.0 * (1 - InsulinAction.iobRemaining(aspart, 270.0)) + 1.0 * (1 - InsulinAction.iobRemaining(aspart, 150.0))
        assertEquals(40.0 / acted, r.medianCarbRatio!!, 1e-9)
    }

    @Test
    fun `parts of one meal recorded separately share one bolus`() {
        val now = t0.plusSeconds(30 * 3600)
        val r = CarbRatioEstimator.estimate(
            meals = listOf(meal(0, 10.0, CarbKind.FAST), meal(0, 30.0, CarbKind.SLOW)),
            doses = listOf(bolus(-20, 4.0)),
            glucose = listOf(glucose(0, 100.0), glucose(240, 100.0)),
            isfMgDl = isf,
            now = now,
        )
        assertEquals(1, r.events.size)
        assertEquals(40.0, r.events[0].meal.carbsGrams, 1e-9)
    }

    @Test
    fun `huge deviation is treated as an outlier`() {
        val now = t0.plusSeconds(30 * 3600)
        val r = CarbRatioEstimator.estimate(
            meals = listOf(meal(0, 40.0)),
            doses = listOf(bolus(0, 5.0)),
            glucose = listOf(glucose(0, 100.0), glucose(240, 260.0)),
            isfMgDl = isf,
            now = now,
        )
        assertTrue(r.events.isEmpty())
        assertNull(r.medianCarbRatio)
    }

    @Test
    fun `median over several events and rule references`() {
        val now = t0.plusSeconds(30 * 3600)
        // 8 U basal + 2×6 U bolus = 20 U recorded.
        val doses = listOf(
            bolus(0, 6.0), bolus(600, 6.0),
            InsulinDose(UUID.randomUUID(), t0, "tresiba", 8.0),
        )
        val glucose = listOf(glucose(0, 100.0), glucose(240, 100.0), glucose(600, 100.0), glucose(840, 100.0))
        val r = CarbRatioEstimator.estimate(
            meals = listOf(meal(0, 30.0), meal(600, 30.0)),
            doses = doses,
            glucose = glucose,
            isfMgDl = 90.0,
            now = now,
        )
        assertEquals(2, r.events.size)
        val acted = 6.0 * (1 - InsulinAction.iobRemaining(InsulinCatalog.byId("aspart")!!, 240.0))
        assertEquals(30.0 / acted, r.medianCarbRatio!!, 1e-9) // both 30 g on the acted part of 6 U
        // 20 U over 30 h of history = 1.25 days → 16 U/day.
        assertEquals(500.0 / 16.0, r.reference500!!, 1e-9)
        assertEquals(1800.0 / 16.0, r.defaultIsfMgDl!!, 1e-9)
        assertNotNull(r.tdd)
    }
}
