package org.universalcgm.drivers.libre2ble

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.universalcgm.core.model.ConnectionState
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.QualityStatus
import org.universalcgm.core.model.TrendDirection
import org.universalcgm.drivers.api.DriverResult
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The factory-calibration estimator contract (owner decision 2026-12-02, «путь 1»):
 * while the external estimator answers, ITS value replaces the finger-stick estimate;
 * when it answers null (or throws), the finger-stick path runs unchanged — the bridge
 * failing must never stop the stream.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FactoryEstimatorTest {

    @Test
    fun `estimator value replaces the finger-stick estimate`() = runTest {
        val store = InMemorySensorProvisioningStore()
        store.save(provisionedSensor)
        val source = FakeSource()
        source.events = flowOf(
            driverFrameEvent(sensorMinute = 100, currentAdc = 0x04B0), // placeholder would say 120
        )
        val driver = Libre2BleDriver(source, store, this, FixedClock())
        var seenPacket: ByteArray? = null
        var seenMinute: Int? = null
        driver.setPacketEstimator { packet, minute, receivedAt ->
            seenPacket = packet
            seenMinute = minute
            assertEquals(Instant.parse("2026-11-25T12:00:00Z"), receivedAt)
            PacketEstimate(mgDl = 96.0, rateMgDlPerMin = 1.4, source = "abbott")
        }
        driver.start()
        advanceUntilIdle()

        // The estimator saw the decrypted 46-byte packet and the frame's minute.
        assertEquals(46, seenPacket!!.size)
        assertEquals(100, seenMinute)

        assertEquals(ConnectionState.Streaming(), driver.observeState().first())
        assertEquals(96.0, driver.streamStatus.value.currentEstimateMgDl!!)
        assertEquals("abbott", driver.streamStatus.value.estimateSource)
        assertEquals(1200, driver.streamStatus.value.currentRawAdc)
        // The raw estimate stays provisional-free and the arrow comes from the algorithm rate.
        assertTrue(!driver.streamStatus.value.estimateProvisional)
        assertEquals(TrendDirection.RISING, driver.streamStatus.value.trend)

        val history = assertIs<DriverResult.Success<List<Measurement>>>(driver.readHistory())
        val measurement = history.value.single()
        assertEquals(QualityStatus.FACTORY, measurement.qualityStatus)
        assertEquals(96.0, measurement.valueMgDl)
        assertEquals(TrendDirection.RISING, measurement.trend)
        driver.stop()
    }

    @Test
    fun `null estimate falls back to the finger-stick path`() = runTest {
        val store = InMemorySensorProvisioningStore()
        store.save(provisionedSensor)
        val source = FakeSource()
        source.events = flowOf(
            driverFrameEvent(sensorMinute = 100, currentAdc = 0x04B0),
        )
        val driver = Libre2BleDriver(source, store, this, FixedClock())
        driver.setPacketEstimator { _, _, _ -> null }
        driver.start()
        advanceUntilIdle()

        // Placeholder scale as before: no source tag, UNCALIBRATED quality.
        assertEquals(120.0, driver.streamStatus.value.currentEstimateMgDl!!)
        assertNull(driver.streamStatus.value.estimateSource)
        val history = assertIs<DriverResult.Success<List<Measurement>>>(driver.readHistory())
        assertEquals(QualityStatus.UNCALIBRATED, history.value.single().qualityStatus)
        driver.stop()
    }

    @Test
    fun `throwing estimator costs one minute of finger-stick values, not the stream`() = runTest {
        val store = InMemorySensorProvisioningStore()
        store.save(provisionedSensor)
        val source = FakeSource()
        source.events = flowOf(
            driverFrameEvent(sensorMinute = 100, currentAdc = 0x04B0),
            driverFrameEvent(sensorMinute = 101, currentAdc = 0x04B0),
        )
        val driver = Libre2BleDriver(source, store, this, FixedClock())
        var calls = 0
        driver.setPacketEstimator { _, _, _ ->
            calls++
            if (calls == 1) throw IllegalStateException("bridge crashed") else null
        }
        driver.start()
        advanceUntilIdle()

        // Both frames decoded, both produced finger-stick measurements: the exception
        // was contained to the estimator call.
        assertEquals(2, driver.streamStatus.value.framesDecoded)
        assertEquals(2, calls)
        assertEquals(120.0, driver.streamStatus.value.currentEstimateMgDl!!)
        val history = assertIs<DriverResult.Success<List<Measurement>>>(driver.readHistory())
        assertEquals(2, history.value.size)
        assertTrue(history.value.all { it.qualityStatus == QualityStatus.UNCALIBRATED })
        assertEquals(ConnectionState.Streaming(), driver.observeState().first())
        driver.stop()
    }

    @Test
    fun `implausible factory estimate is refused like an implausible finger-stick one`() = runTest {
        val store = InMemorySensorProvisioningStore()
        store.save(provisionedSensor)
        val source = FakeSource()
        source.events = flowOf(
            driverFrameEvent(sensorMinute = 100, currentAdc = 0x04B0),
        )
        val driver = Libre2BleDriver(source, store, this, FixedClock())
        driver.setPacketEstimator { _, _, _ -> PacketEstimate(mgDl = 9999.0, rateMgDlPerMin = null, source = "abbott") }
        driver.start()
        advanceUntilIdle()

        // Outside 20..600 mg/dL: never displayed, stored or alarmed on.
        assertNull(driver.streamStatus.value.currentEstimateMgDl)
        val history = assertIs<DriverResult.Success<List<Measurement>>>(driver.readHistory())
        assertTrue(history.value.isEmpty())
        driver.stop()
    }
}
