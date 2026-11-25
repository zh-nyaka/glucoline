package org.universalcgm.drivers.demo

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.universalcgm.core.model.Capability
import org.universalcgm.core.model.ConnectionState
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.QualityStatus
import org.universalcgm.drivers.api.DriverRegistry
import org.universalcgm.drivers.api.DriverResult
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class DemoDriverTest {
    private val now = Instant.parse("2026-11-24T12:02:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    @Test
    fun generatorIsDeterministicAlignedAndLabelled() {
        val g = DemoGlucoseGenerator()
        val a = g.series(now.minus(Duration.ofHours(3)), now)
        val b = g.series(now.minus(Duration.ofHours(3)), now)
        assertEquals(a, b)
        assertTrue(a.isNotEmpty())
        assertTrue(a.all { it.measuredAt.epochSecond % 300 == 0L })
        assertTrue(a.all { it.sourceType == MeasurementSource.DEMO && it.qualityStatus == QualityStatus.UNVERIFIED })
        assertTrue(a.all { it.valueMgDl in 55.0..300.0 })
        assertTrue(a.last().measuredAt <= now)
    }

    @Test
    fun generatorLeavesDailySignalLossGap() {
        val g = DemoGlucoseGenerator()
        val day = g.series(Instant.parse("2026-11-24T00:00:00Z"), Instant.parse("2026-11-24T23:59:59Z"))
        assertTrue(day.none { it.measuredAt >= Instant.parse("2026-11-24T03:00:00Z") && it.measuredAt < Instant.parse("2026-11-24T03:40:00Z") })
        assertEquals(288 - 8, day.size)
    }

    @Test
    fun stateMachineStartStop() = runTest {
        val driver = DemoDriver(clock)
        DriverRegistry(listOf(driver))
        assertEquals(ConnectionState.Idle, driver.observeState().first())
        assertEquals(DriverResult.Success(emptyList()), driver.readHistory())
        driver.start()
        assertEquals(ConnectionState.GeneratingSynthetic, driver.observeState().first())
        val history = driver.readHistory()
        assertIs<DriverResult.Success<*>>(history)
        assertTrue((history.value as List<*>).size > 1900)
        driver.stop()
        assertEquals(ConnectionState.Idle, driver.observeState().first())
        assertEquals(DriverResult.Unsupported(Capability.ACTIVATION), driver.activate())
    }

    @Test
    fun readingsEmitNextAlignedSample() = runTest {
        val driver = DemoDriver(clock)
        driver.start()
        val m = driver.readings().first()
        assertEquals(Instant.parse("2026-11-24T12:05:00Z"), m.measuredAt)
        assertEquals(MeasurementSource.DEMO, m.sourceType)
    }
}
