package org.universalcgm.core.charts

import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.QualityStatus
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ChartModelBuilderTest {
    private val now = Instant.parse("2026-11-24T12:00:00Z")

    private fun m(minutesAgo: Long, mgDl: Double, source: MeasurementSource, quality: QualityStatus = QualityStatus.UNVERIFIED) =
        Measurement(
            id = UUID.randomUUID(),
            measuredAt = now.minus(Duration.ofMinutes(minutesAgo)),
            measuredAtOffset = null,
            receivedAt = now,
            valueMgDl = mgDl,
            sourceType = source,
            sourceDriverId = "t",
            qualityStatus = quality,
        )

    private val all = MeasurementSource.entries.toSet()

    @Test
    fun windowFiltersByTimeAndExcludesInvalid() {
        val data = listOf(
            m(10, 100.0, MeasurementSource.MANUAL_METER),
            m(200, 110.0, MeasurementSource.MANUAL_METER),
            m(20, 400.0, MeasurementSource.MANUAL_METER, QualityStatus.INVALID),
            m(-5, 120.0, MeasurementSource.MANUAL_METER),
        )
        val model = ChartModelBuilder.build(data, TimeWindow.H3, now, GlucoseUnit.MMOL_L, all)
        assertEquals(1, model.series(MeasurementSource.MANUAL_METER)!!.pointCount)
        assertEquals(now.minus(Duration.ofHours(3)), model.start)
    }

    @Test
    fun manualPointsAreNeverConnected() {
        val data = (0L..5L).map { m(it * 5, 100.0 + it, MeasurementSource.MANUAL_METER) }
        val s = ChartModelBuilder.build(data, TimeWindow.H3, now, GlucoseUnit.MMOL_L, all).series(MeasurementSource.MANUAL_METER)!!
        assertEquals(6, s.segments.size)
        assertTrue(s.segments.all { it.size == 1 })
    }

    @Test
    fun sourcesStaySeparateAndCanBeHidden() {
        val data = listOf(m(5, 100.0, MeasurementSource.MANUAL_METER), m(5, 150.0, MeasurementSource.DEMO))
        val both = ChartModelBuilder.build(data, TimeWindow.H3, now, GlucoseUnit.MMOL_L, all)
        assertEquals(1, both.series(MeasurementSource.MANUAL_METER)!!.pointCount)
        assertEquals(1, both.series(MeasurementSource.DEMO)!!.pointCount)
        val manualOnly = ChartModelBuilder.build(data, TimeWindow.H3, now, GlucoseUnit.MMOL_L, setOf(MeasurementSource.MANUAL_METER))
        assertEquals(null, manualOnly.series(MeasurementSource.DEMO))
    }

    @Test
    fun continuousSeriesSplitsAtGapsAndReportsThem() {
        // samples every 5 min from 120..60 min ago, then nothing until 30 min ago, then 30..20
        val data = (120L downTo 60L step 5).map { m(it, 100.0, MeasurementSource.DEMO) } +
            (30L downTo 20L step 5).map { m(it, 120.0, MeasurementSource.DEMO) }
        val model = ChartModelBuilder.build(data, TimeWindow.H3, now, GlucoseUnit.MMOL_L, all)
        val s = model.series(MeasurementSource.DEMO)!!
        assertEquals(2, s.segments.size)
        assertEquals(
            listOf(
                Gap(MeasurementSource.DEMO, now.minus(Duration.ofHours(3)), now.minus(Duration.ofMinutes(120))),
                Gap(MeasurementSource.DEMO, now.minus(Duration.ofMinutes(60)), now.minus(Duration.ofMinutes(30))),
                Gap(MeasurementSource.DEMO, now.minus(Duration.ofMinutes(20)), now),
            ),
            model.gaps,
        )
    }

    @Test
    fun noTrailingGapWhenDataIsFresh() {
        val data = (60L downTo 0L step 5).map { m(it, 100.0, MeasurementSource.DEMO) }
        val model = ChartModelBuilder.build(data, TimeWindow.H3, now, GlucoseUnit.MMOL_L, all)
        assertEquals(1, model.gaps.size) // leading only
        assertTrue(model.gaps.single().end == now.minus(Duration.ofMinutes(60)))
    }

    @Test
    fun weekViewAggregatesWithinSegmentsOnly() {
        val data = (0L until 12L).map { m(600 - it * 5, 90.0 + it, MeasurementSource.DEMO) } // 1h of 5-min data
        val s = ChartModelBuilder.build(data, TimeWindow.D7, now, GlucoseUnit.MMOL_L, all).series(MeasurementSource.DEMO)!!
        assertTrue(s.aggregated)
        assertEquals(12, s.pointCount)
        val pts = s.segments.single()
        assertEquals(2, pts.size)
        assertEquals(90.0, pts[0].minMgDl)
        assertEquals(95.0, pts[0].maxMgDl)
        assertEquals(92.5, pts[0].valueMgDl, 1e-9)
    }

    @Test
    fun manualPointsAreNotAggregatedInWeekView() {
        val data = listOf(m(10, 100.0, MeasurementSource.MANUAL_METER), m(12, 110.0, MeasurementSource.MANUAL_METER))
        val s = ChartModelBuilder.build(data, TimeWindow.D7, now, GlucoseUnit.MMOL_L, all).series(MeasurementSource.MANUAL_METER)!!
        assertEquals(2, s.segments.size)
    }

    @Test
    fun yAxisHasDefaultsAndExpandsToData() {
        val empty = ChartModelBuilder.build(emptyList(), TimeWindow.H3, now, GlucoseUnit.MMOL_L, all)
        assertTrue(empty.isEmpty)
        assertEquals(2.0, empty.yAxis.min)
        assertEquals(14.0, empty.yAxis.max)
        assertEquals(listOf(2.0, 4.0, 6.0, 8.0, 10.0, 12.0, 14.0), empty.yAxis.ticks)
        val high = ChartModelBuilder.build(listOf(m(5, 360.0, MeasurementSource.MANUAL_METER)), TimeWindow.H3, now, GlucoseUnit.MMOL_L, all)
        assertEquals(20.0, high.yAxis.max) // 360 mg/dL ≈ 19.98 mmol/L
        val mg = ChartModelBuilder.build(emptyList(), TimeWindow.H3, now, GlucoseUnit.MG_DL, all)
        assertEquals(50.0, mg.yAxis.min)
        assertEquals(250.0, mg.yAxis.max)
    }

    @Test
    fun userTopReplacesDefaultButNeverHidesHighs() {
        val top12 = ChartModelBuilder.build(emptyList(), TimeWindow.H3, now, GlucoseUnit.MMOL_L, all, topMgDl = GlucoseUnit.MMOL_L.toMgDl(12.0))
        assertEquals(12.0, top12.yAxis.max, 1e-9)
        val top15 = ChartModelBuilder.build(emptyList(), TimeWindow.H3, now, GlucoseUnit.MMOL_L, all, topMgDl = GlucoseUnit.MMOL_L.toMgDl(15.0))
        assertEquals(15.0, top15.yAxis.max, 1e-9)
        assertEquals(14.0, top15.yAxis.ticks.last(), 1e-9)
        val high = ChartModelBuilder.build(listOf(m(5, 360.0, MeasurementSource.MANUAL_METER)), TimeWindow.H3, now, GlucoseUnit.MMOL_L, all, topMgDl = GlucoseUnit.MMOL_L.toMgDl(12.0))
        assertEquals(20.0, high.yAxis.max)
        val mg = ChartModelBuilder.build(emptyList(), TimeWindow.H3, now, GlucoseUnit.MG_DL, all, topMgDl = 300.0)
        assertEquals(300.0, mg.yAxis.max)
    }
}
