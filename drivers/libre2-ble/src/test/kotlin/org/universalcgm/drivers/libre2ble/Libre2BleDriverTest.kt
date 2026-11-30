package org.universalcgm.drivers.libre2ble

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.universalcgm.core.model.ConnectionState
import org.universalcgm.core.model.DriverError
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.QualityStatus
import org.universalcgm.drivers.libre2ble.AlarmEngine
import org.universalcgm.drivers.api.DriverResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class Libre2BleDriverTest {
    @Test
    fun `start without provisioning fails`() = runTest {
        val driver = Libre2BleDriver(FakeSource(), InMemorySensorProvisioningStore(), this, FixedClock())

        val result = driver.start()

        val failure = assertIs<DriverResult.Failure>(result)
        assertEquals("not_provisioned", assertIs<DriverError.Unexpected>(failure.error).kind)
    }

    @Test
    fun `uncalibrated stream emits provisional UNCALIBRATED measurements`() = runTest {
        val store = InMemorySensorProvisioningStore()
        store.save(provisionedSensor)
        val source = FakeSource()
        source.events = flowOf(
            Libre2StreamEvent.Frame(driverFrame(sensorMinute = 100, currentAdc = 0x04B0)), // 1200
        )
        val driver = Libre2BleDriver(source, store, this, FixedClock())
        driver.start()
        advanceUntilIdle()

        assertEquals(ConnectionState.Streaming(), driver.observeState().first())
        assertEquals(1200, driver.streamStatus.value.currentRawAdc)
        // Placeholder scale: 1200 * 0.1 = 120 mg/dL, flagged provisional.
        assertEquals(120.0, driver.streamStatus.value.currentEstimateMgDl!!)
        assertTrue(driver.streamStatus.value.estimateProvisional)
        assertEquals(1, driver.streamStatus.value.framesDecoded)
        val history = assertIs<DriverResult.Success<List<Measurement>>>(driver.readHistory())
        assertEquals(1, history.value.size)
        assertEquals(QualityStatus.UNCALIBRATED, history.value.single().qualityStatus)
        assertEquals(120.0, history.value.single().valueMgDl)
        driver.stop()
    }

    @Test
    fun `calibrated stream emits one measurement per valid current record`() = runTest {
        val store = InMemorySensorProvisioningStore()
        store.save(provisionedSensor)
        val source = FakeSource()
        val clock = FixedClock()
        val driver = Libre2BleDriver(source, store, this, clock)
        driver.addCalibrationPair(rawAdc = 8000, meterMgDl = 160.0, sensorMinute = 99)

        val received = ArrayList<Measurement>()
        val collector = launch { driver.readings().collect { received.add(it) } }

        source.events = flowOf(
            Libre2StreamEvent.Frame(driverFrame(sensorMinute = 100, currentAdc = 0x1F40)),
        )
        driver.start()
        advanceUntilIdle()
        collector.cancel()

        assertEquals(1, received.size)
        val m = received[0]
        assertEquals(MeasurementSource.CGM, m.sourceType)
        assertEquals(QualityStatus.UNVERIFIED, m.qualityStatus)
        assertEquals(Libre2BleDriver.DRIVER_ID, m.sourceDriverId)
        assertNull(m.trend)
        // Single pair anchors the placeholder slope through the pair: at the pair's own raw
        // the meter value is reproduced exactly (raw 8000 → 160 mg/dL).
        assertEquals(160.0, m.valueMgDl)
        // First frame anchors sensor minute 100 to its arrival time.
        assertEquals(clock.instant(), m.measuredAt)
        driver.stop()
    }

    @Test
    fun `two point calibration scales the estimate`() = runTest {
        val store = InMemorySensorProvisioningStore()
        store.save(provisionedSensor)
        val source = FakeSource()
        val driver = Libre2BleDriver(source, store, this, FixedClock())
        driver.addCalibrationPair(rawAdc = 8000, meterMgDl = 160.0, sensorMinute = 100)
        driver.addCalibrationPair(rawAdc = 4000, meterMgDl = 80.0, sensorMinute = 101)

        val estimate = driver.streamStatus.value.calibration!!.estimate(6000)
        assertEquals(2, estimate.calibrationCount)
        assertTrue(!estimate.provisional)
        assertEquals(120.0, estimate.mgDl)
    }

    @Test
    fun `invalid current record produces no measurement`() = runTest {
        val store = InMemorySensorProvisioningStore()
        store.save(provisionedSensor)
        val source = FakeSource()
        source.events = flowOf(
            Libre2StreamEvent.Frame(driverFrame(sensorMinute = 100, currentAdc = 0)), // invalid marker
        )
        val driver = Libre2BleDriver(source, store, this, FixedClock())
        driver.addCalibrationPair(rawAdc = 8000, meterMgDl = 160.0, sensorMinute = 99)

        val received = ArrayList<Measurement>()
        val collector = launch { driver.readings().collect { received.add(it) } }
        driver.start()
        advanceUntilIdle()
        collector.cancel()

        assertTrue(received.isEmpty())
        assertEquals(0, driver.streamStatus.value.framesDecoded)
        driver.stop()
    }

    @Test
    fun `expired sensor stops the stream with an error`() = runTest {
        val store = InMemorySensorProvisioningStore()
        store.save(provisionedSensor)
        val source = FakeSource()
        source.events = flowOf(
            Libre2StreamEvent.Frame(driverFrame(sensorMinute = Libre2BleDriver.WEAR_LIMIT_MINUTES + 1, currentAdc = 0x1F40)),
        )
        val driver = Libre2BleDriver(source, store, this, FixedClock())
        driver.start()
        advanceUntilIdle()

        val state = driver.observeState().first()
        val failed = assertIs<ConnectionState.Failed>(state)
        assertEquals("sensor_expired", assertIs<DriverError.Unexpected>(failed.error).kind)
    }

    @Test
    fun `provisional values raise alarms too (owner decision 2026-11-25)`() = runTest {
        val store = InMemorySensorProvisioningStore()
        store.save(provisionedSensor)
        val source = FakeSource()
        source.events = flowOf(
            // Provisional estimate: 1200 * 0.1 = 120 mg/dL — below the low threshold.
            Libre2StreamEvent.Frame(driverFrame(sensorMinute = 100, currentAdc = 0x04B0)),
        )
        val driver = Libre2BleDriver(source, store, this, FixedClock())
        driver.setAlarmThresholds(lowMgDl = 150.0, highMgDl = null)

        val received = ArrayList<AlarmEngine.AlarmEvent>()
        val collector = launch { driver.alarms.collect { received.add(it) } }
        driver.start()
        advanceUntilIdle()
        collector.cancel()
        driver.stop()

        // Without any calibration pair the provisional value still raises the LOW alarm.
        assertEquals(1, received.size)
        assertEquals(AlarmEngine.AlarmKind.LOW, assertIs<AlarmEngine.AlarmEvent.Raised>(received.single()).kind)
        assertEquals(1, assertIs<DriverResult.Success<List<Measurement>>>(driver.readHistory()).value.size)
    }

    @Test
    fun `implausible estimate is refused, not emitted or alarmed (owner report 2026-11-26)`() = runTest {
        val store = InMemorySensorProvisioningStore()
        store.save(provisionedSensor)
        val source = FakeSource()
        // Placeholder scale: 7000 * 0.1 = 700 mg/dL — above the meter range (600 mg/dL).
        source.events = flowOf(
            Libre2StreamEvent.Frame(driverFrame(sensorMinute = 100, currentAdc = 0x1B58)),
        )
        val driver = Libre2BleDriver(source, store, this, FixedClock())
        driver.setAlarmThresholds(lowMgDl = 500.0, highMgDl = null)

        val received = ArrayList<Measurement>()
        val collector = launch { driver.readings().collect { received.add(it) } }
        val alarms = ArrayList<AlarmEngine.AlarmEvent>()
        val alarmCollector = launch { driver.alarms.collect { alarms.add(it) } }
        driver.start()
        advanceUntilIdle()
        collector.cancel()
        alarmCollector.cancel()

        // The frame itself is decoded; the glucose interpretation is refused.
        assertEquals(1, driver.streamStatus.value.framesDecoded)
        assertEquals(7000, driver.streamStatus.value.currentRawAdc)
        assertNull(driver.streamStatus.value.currentEstimateMgDl)
        assertTrue(received.isEmpty())
        assertTrue(alarms.isEmpty())
        assertTrue(assertIs<DriverResult.Success<List<Measurement>>>(driver.readHistory()).value.isEmpty())
        driver.stop()
    }

    /** Sensor-side simulator: root slot, challenge, 0x1F auth, block reads with real crypto. */
}
