package org.universalcgm.drivers.libre2ble

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.universalcgm.core.model.ConnectionState
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.QualityStatus
import org.universalcgm.drivers.api.CheckStatus
import org.universalcgm.drivers.api.DriverResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The driver's NFC and calibration behaviours: the instant scan, the trend arrow, the
 * self-diagnosis report, and the persistence of calibration pairs across a process restart
 * (the 2026-11-30 restore fix). Stream/lifecycle tests live in [Libre2BleDriverTest].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Libre2BleNfcCalibrationTest {
    @Test
    fun `nfc scan produces an instant measurement and updates the status`() = runTest {
        val store = InMemorySensorProvisioningStore()
        store.save(provisionedSensor)
        val saved = ArrayList<Measurement>()
        val driver = Libre2BleDriver(FakeSource(), store, this, FixedClock(), measurementSink = { saved.add(it) })
        val transceive = simulatedSensorTransceive()

        val outcome = driver.readNfcNow(provisionedSensor.uid, transceive)

        val success = assertIs<NfcScanOutcome.Success>(outcome)
        // Placeholder scale: raw 0x04B0 = 1200 → 120 mg/dL, provisional.
        assertEquals(120.0, success.valueMgDl)
        assertTrue(success.provisional)
        assertTrue(driver.streamStatus.value.lastSourceNfc)
        assertEquals(1200, driver.streamStatus.value.currentRawAdc)
        val history = assertIs<DriverResult.Success<List<Measurement>>>(driver.readHistory())
        assertEquals(1, history.value.size)
        assertEquals(QualityStatus.UNCALIBRATED, history.value.single().qualityStatus)
        assertEquals(120.0, history.value.single().valueMgDl)
        // The synchronous sink must deliver the measurement even with NO flow subscriber —
        // that is the NFC race that silently dropped values before (owner report 2026-11-25).
        assertEquals(1, saved.size)
        assertEquals(120.0, saved.single().valueMgDl)
    }

    @Test
    fun `trend arrow appears after two frames minutes apart`() = runTest {
        val store = InMemorySensorProvisioningStore()
        store.save(provisionedSensor)
        val source = FakeSource()
        source.events = kotlinx.coroutines.flow.flow {
            emit(Libre2StreamEvent.Frame(driverFrame(sensorMinute = 100, currentAdc = 0x04B0))) // 1200 raw → 120 mg/dL
            emit(Libre2StreamEvent.Frame(driverFrame(sensorMinute = 105, currentAdc = 0x04F6))) // 1270 raw → 127
            emit(Libre2StreamEvent.Frame(driverFrame(sensorMinute = 106, currentAdc = 0x04F6)))
            awaitCancellation()
        }
        val driver = Libre2BleDriver(source, store, this, FixedClock())

        driver.start()
        advanceUntilIdle()

        // 120 → 127 over 6 minutes = +1.2 mg/dL/min → RISING.
        assertEquals(org.universalcgm.core.model.TrendDirection.RISING, driver.streamStatus.value.trend)
        driver.stop()
    }

    @Test
    fun `diagnose reflects missing provisioning and provisional values`() = runTest {
        val driver = Libre2BleDriver(FakeSource(), InMemorySensorProvisioningStore(), this, FixedClock())
        driver.setAlarmThresholds(lowMgDl = 70.0, highMgDl = 180.0)
        val report = driver.diagnose()

        assertTrue(report.checks.any { it.code == "ble.provisioned" && it.status == CheckStatus.FAILED })
        // Calibration is optional now: missing pairs means provisional values, a warning.
        assertTrue(report.checks.any { it.code == "ble.calibration" && it.status == CheckStatus.WARNING })
        // Alarms work without calibration since the owner decision of 2026-11-25.
        assertTrue(report.checks.any { it.code == "ble.alarms" && it.status == CheckStatus.OK })
    }

    @Test
    fun `bluetooth off never becomes a fatal failure`() = runTest {
        val store = InMemorySensorProvisioningStore()
        store.save(provisionedSensor)
        // The stream ends with "bluetooth off" repeatedly; a real transport re-checks the
        // adapter on every openStream call.
        var opened = 0
        val source = object : Libre2StreamSource {
            override fun openStream(
                provisioning: SensorProvisioning,
                sensorKey: ByteArray,
            ) = kotlinx.coroutines.flow.flow {
                opened++
                emit(Libre2StreamEvent.State(Libre2StreamEvent.Phase.FAILED, "bluetooth_off"))
            }
        }
        val driver = Libre2BleDriver(source, store, this, FixedClock())

        driver.start()
        advanceTimeBy(120_000) // 2 minutes of Bluetooth being off

        // It kept retrying instead of giving up or going to Failed.
        assertTrue(opened > 10, "expected many retries, got $opened")
        assertEquals(ConnectionState.Streaming(), driver.observeState().first())
        driver.stop()
    }

    @Test
    fun `calibration pairs survive via sink and restore`() = runTest {
        val store = InMemorySensorProvisioningStore()
        store.save(provisionedSensor)
        val saved = mutableListOf<List<RawCalibrationPair>>()
        val first = Libre2BleDriver(
            FakeSource(), store, this, FixedClock(),
            calibrationSink = { saved.add(it) },
        )
        first.addCalibrationPair(rawAdc = 8000, meterMgDl = 160.0, sensorMinute = 100)
        first.addCalibrationPair(rawAdc = 4000, meterMgDl = 80.0, sensorMinute = 101)

        // "Process restart": a new driver restores what the sink persisted.
        val second = Libre2BleDriver(FakeSource(), store, this, FixedClock())
        second.restoreCalibration(saved.last())

        val estimate = second.streamStatus.value.calibration!!.estimate(6000)
        assertEquals(2, estimate.calibrationCount)
        assertEquals(120.0, estimate.mgDl, 1e-9)
    }

    @Test
    fun `restore keeps the NEWEST pairs after a process restart (owner report 2026-11-30)`() = runTest {
        val store = InMemorySensorProvisioningStore()
        store.save(provisionedSensor)
        val saved = mutableListOf<List<RawCalibrationPair>>()
        val driver = Libre2BleDriver(
            FakeSource(), store, this, FixedClock(),
            calibrationSink = { saved.add(it) },
        )
        for (minute in 1..5) {
            driver.addCalibrationPair(rawAdc = 1000 + minute, meterMgDl = 100.0 + minute, sensorMinute = minute)
        }
        // The sink persists ascending by sensor minute, capped at MAX_PAIRS + 2.
        val persisted = saved.last()
        assertEquals(5, persisted.size)

        // "Process death": a fresh driver restores what was persisted. The old code kept
        // the OLDEST take(MAX_PAIRS) and dropped the freshest calibrations.
        val restarted = Libre2BleDriver(FakeSource(), store, this, FixedClock())
        restarted.restoreCalibration(persisted)
        val pairs = restarted.calibrationPairs()
        assertEquals(RawCalibration.MAX_PAIRS, pairs.size)
        // The NEWEST pair survived and anchors the fit: its raw reproduces its meter value.
        val newest = persisted.last()
        assertEquals(
            newest.meterMgDl,
            restarted.streamStatus.value.calibration!!.estimate(newest.rawAdc).mgDl,
            1e-9,
        )
    }
}

private typealias RawCalibrationPair = org.universalcgm.drivers.libre2ble.RawCalibration.CalibrationPair
