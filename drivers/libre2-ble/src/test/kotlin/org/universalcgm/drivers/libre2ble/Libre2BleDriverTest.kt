package org.universalcgm.drivers.libre2ble

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.universalcgm.core.model.ConnectionState
import org.universalcgm.core.model.DriverError
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.QualityStatus
import org.universalcgm.drivers.api.CheckStatus
import org.universalcgm.drivers.libre2ble.AlarmEngine
import org.universalcgm.drivers.libre2ble.Gen2NfcSession
import org.universalcgm.drivers.libre2ble.NfcFram
import org.universalcgm.drivers.libre2ble.SpeckCipher
import org.universalcgm.drivers.api.DriverResult
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class Libre2BleDriverTest {
    private val provisionedSensor = SensorProvisioning(
        uid = bytes(0x12, 0x34, 0x56, 0x78, 0x9A, 0xBC, 0x07, 0xE0),
        provisioning = bytes(0xDE, 0xAD, 0xBE, 0xEF, 0x91, 0x92, 0x93, 0x77, 0x88, 0x99, 0x01, 0x00),
        bleAddress = bytes(0x11, 0x22, 0x33, 0x44, 0x55, 0x66),
        enabledAt = Instant.parse("2026-11-25T10:00:00Z"),
    )

    private class FakeSource : Libre2StreamSource {
        val openCount = MutableStateFlow(0)
        var events = flowOf<Libre2StreamEvent>()

        override fun openStream(
            provisioning: SensorProvisioning,
            sensorKey: ByteArray,
        ) = kotlinx.coroutines.flow.flow {
            openCount.value++
            emit(Libre2StreamEvent.State(Libre2StreamEvent.Phase.CONNECTING))
            emit(Libre2StreamEvent.State(Libre2StreamEvent.Phase.AUTHENTICATING))
            emit(Libre2StreamEvent.State(Libre2StreamEvent.Phase.STREAMING))
            emitAll(events)
            // A real transport never completes on its own: stay open until cancelled,
            // so the driver's reconnect loop is not triggered by a closed flow.
            awaitCancellation()
        }
    }    private fun frame(sensorMinute: Int, currentAdc: Int): BleFrame {
        val plain = ByteArray(46)
        writeRecord(plain, 0, currentAdc) // trend record 0 = current sample
        plain[42] = (sensorMinute and 0xFF).toByte()
        plain[43] = ((sensorMinute ushr 8) and 0xFF).toByte()
        val crc = Gen2Crypto.crc16(plain.copyOfRange(2, 44))
        plain[44] = (crc and 0xFF).toByte()
        plain[45] = ((crc ushr 8) and 0xFF).toByte()
        return BleFrame.parse(plain)!!
    }

    private fun writeRecord(plain: ByteArray, index: Int, adc: Int) {
        val bits = adc and 0x3FFF
        val off = 2 + 4 * index
        plain[off] = (bits and 0xFF).toByte()
        plain[off + 1] = ((bits ushr 8) and 0xFF).toByte()
        plain[off + 2] = ((bits ushr 16) and 0xFF).toByte()
        plain[off + 3] = ((bits ushr 24) and 0xFF).toByte()
    }

    private class FixedClock(var now: Instant = Instant.parse("2026-11-25T12:00:00Z")) : Clock() {
        override fun getZone(): ZoneOffset = ZoneOffset.UTC
        override fun withZone(zone: java.time.ZoneId): Clock = this
        override fun instant(): Instant = now
    }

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
            Libre2StreamEvent.Frame(frame(sensorMinute = 100, currentAdc = 0x04B0)), // 1200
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
            Libre2StreamEvent.Frame(frame(sensorMinute = 100, currentAdc = 0x1F40)),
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
            Libre2StreamEvent.Frame(frame(sensorMinute = 100, currentAdc = 0)), // invalid marker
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
            Libre2StreamEvent.Frame(frame(sensorMinute = Libre2BleDriver.WEAR_LIMIT_MINUTES + 1, currentAdc = 0x1F40)),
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
            Libre2StreamEvent.Frame(frame(sensorMinute = 100, currentAdc = 0x04B0)),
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
    fun `nfc scan produces an instant measurement and updates the status`() = runTest {
        val store = InMemorySensorProvisioningStore()
        store.save(provisionedSensor)
        val saved = ArrayList<Measurement>()
        val driver = Libre2BleDriver(FakeSource(), store, this, FixedClock(), measurementSink = { saved.add(it) })
        val transceive = simulatedSensorTransceive()

        val outcome = driver.readNfcNow(provisionedSensor.uid, transceive)

        val success = assertIs<org.universalcgm.drivers.libre2ble.Libre2BleDriver.NfcOutcome.Success>(outcome)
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
    fun `transient write_133 is retried, not fatal`() = runTest {
        val store = InMemorySensorProvisioningStore()
        store.save(provisionedSensor)
        var opened = 0
        val source = object : Libre2StreamSource {
            override fun openStream(
                provisioning: SensorProvisioning,
                sensorKey: ByteArray,
            ) = kotlinx.coroutines.flow.flow {
                opened++
                emit(Libre2StreamEvent.State(Libre2StreamEvent.Phase.CONNECTED))
                emit(Libre2StreamEvent.State(Libre2StreamEvent.Phase.FAILED, "write_133"))
            }
        }
        val driver = Libre2BleDriver(source, store, this, FixedClock())

        driver.start()
        advanceTimeBy(60_000) // a minute of retries

        assertTrue(opened > 3, "expected retries, got $opened")
        // Not a terminal failure: the state stays retrying, not Failed.
        assertEquals(ConnectionState.Streaming(), driver.observeState().first())
        driver.stop()
    }

    @Test
    fun `null-detail failure before a routine close is retried, not fatal (owner report 2026-11-26)`() = runTest {
        // The overnight log: login succeeded ("failed" with no detail right before
        // "streaming"), the link then dropped with status_8 at 00:45 — and the stream
        // never reconnected until a manual NFC tap. The null-detail FAILED must not
        // turn the next routine disconnect into a permanent exit.
        val store = InMemorySensorProvisioningStore()
        store.save(provisionedSensor)
        var opened = 0
        val source = object : Libre2StreamSource {
            override fun openStream(
                provisioning: SensorProvisioning,
                sensorKey: ByteArray,
            ) = kotlinx.coroutines.flow.flow {
                opened++
                emit(Libre2StreamEvent.State(Libre2StreamEvent.Phase.CONNECTING))
                emit(Libre2StreamEvent.State(Libre2StreamEvent.Phase.FAILED, null))
                emit(Libre2StreamEvent.State(Libre2StreamEvent.Phase.STREAMING))
                emit(Libre2StreamEvent.State(Libre2StreamEvent.Phase.CLOSED, "status_8"))
            }
        }
        val driver = Libre2BleDriver(source, store, this, FixedClock())

        driver.start()
        advanceTimeBy(60_000) // a minute of reconnect cycles

        assertTrue(opened > 3, "expected reconnect attempts, got $opened")
        // Still retrying, not a terminal failure.
        assertIs<ConnectionState.Streaming>(driver.observeState().first())
        driver.stop()
    }

    @Test
    fun `implausible estimate is refused, not emitted or alarmed (owner report 2026-11-26)`() = runTest {
        val store = InMemorySensorProvisioningStore()
        store.save(provisionedSensor)
        val source = FakeSource()
        // Placeholder scale: 7000 * 0.1 = 700 mg/dL — above the meter range (600 mg/dL).
        source.events = flowOf(
            Libre2StreamEvent.Frame(frame(sensorMinute = 100, currentAdc = 0x1B58)),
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
    private fun simulatedSensorTransceive(): (ByteArray) -> ByteArray? {
        val uid = provisionedSensor.uid
        val rootSlot = 1
        val sensorRandom = bytes(0x5F, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06)
        val counterBytes = bytes(0x01, 0x02, 0x03, 0x04)
        val salt = bytes(0x91, 0x92, 0x93)
        val prefix = bytes(0xDE, 0xAD, 0xBE, 0xEF)
        val epoch = bytes(0x12, 0x34)
        val context = bytes(0x60, 0x61, 0x62, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69, 0x6A, 0x6B, 0x6C, 0x6D, 0x6E, 0x6F)
        val body = sensorRandom + counterBytes + bytes(0xF1, 0xF2, 0xF3) + salt + prefix + epoch
        val challenge = body + bytes(
            (Gen2Crypto.crc16(body) and 0xFF),
            ((Gen2Crypto.crc16(body) ushr 8) and 0xFF),
        )
        val sensorKey = Gen2Crypto.deriveSensorKey(rootSlot, uid)!!
        val sessionKey = Gen2Crypto.deriveSessionKey(rootSlot, context)

        val fram = ByteArray(Gen2NfcSession.FRAM_BYTES).also { f ->
            f[4] = 3
            f[26] = 4
            f[27] = 3
            f[316] = 100.toByte()
            val record = (0x04B0).toLong() or (0x234L shl 26)
            val off = NfcFram.TREND_OFFSET + 6 * 3
            for (i in 0 until 6) f[off + i] = ((record ushr (8 * i)) and 0xFF).toByte()
            val starts = intArrayOf(0, 24, 320)
            val ends = intArrayOf(24, 320, 344)
            for (i in starts.indices) {
                val crc = Gen2Crypto.crc16(f.copyOfRange(starts[i] + 2, ends[i]))
                f[starts[i]] = (crc and 0xFF).toByte()
                f[starts[i] + 1] = ((crc ushr 8) and 0xFF).toByte()
            }
        }
        val exchange = Gen2Crypto.newExchange()
        prefix.copyInto(exchange.streamPrefix)
        salt.copyInto(exchange.salt)
        epoch.copyInto(exchange.nfcEpoch)
        val dataNonce = Gen2Crypto.makeDataNonce(exchange, Gen2Crypto.Transport.NFC)

        fun authNonce(step: Int): ByteArray {
            val counter = (counterBytes[0].toInt() and 0xFF) or
                ((counterBytes[1].toInt() and 0xFF) shl 8) or
                ((counterBytes[2].toInt() and 0xFF) shl 16) or
                ((counterBytes[3].toInt() and 0xFF) shl 24)
            return ByteArray(8).also { n ->
                n[1] = salt[0]
                n[2] = salt[1]
                n[3] = (salt[2].toInt() and 0x7F).toByte()
                val word = counter + step
                for (i in 0 until 4) n[4 + i] = (word ushr (8 * i)).toByte()
            }
        }

        return { command ->
            when {
                command.contentEquals(bytes(0x02, 0xA1, 0x07, 0x22)) ->
                    byteArrayOf(0x00, 0x00, 0x00, rootSlot.toByte(), 0x00)
                command.size == 4 && command[3] == 0x20.toByte() -> byteArrayOf(0x00) + challenge
                command.size == 19 && command[3] == 0x1F.toByte() -> {
                    val payload = SpeckCipher.cryptCtr(sensorKey, authNonce(0), command.copyOfRange(4, 19))
                    val hostRandom = payload.copyOfRange(0, 7)
                    val enc = SpeckCipher.cryptCtr(sensorKey, authNonce(1), hostRandom + context)
                    val crc = Gen2Crypto.crc16(enc)
                    ByteArray(9) + enc + bytes(crc and 0xFF, (crc ushr 8) and 0xFF)
                }
                command.size == 6 && command[3] == 0x21.toByte() -> {
                    val firstBlock = command[4].toInt() and 0xFF
                    val count = (command[5].toInt() and 0xFF) + 1
                    val plain = fram.copyOfRange(firstBlock * 8, (firstBlock + count) * 8)
                    val enc = Gen2Crypto.decryptNfcBlocks(sessionKey, dataNonce, firstBlock, plain)
                    ByteArray(9) + enc
                }
                else -> null
            }
        }
    }

    @Test
    fun `trend arrow appears after two frames minutes apart`() = runTest {
        val store = InMemorySensorProvisioningStore()
        store.save(provisionedSensor)
        val source = FakeSource()
        source.events = kotlinx.coroutines.flow.flow {
            emit(Libre2StreamEvent.Frame(frame(sensorMinute = 100, currentAdc = 0x04B0))) // 1200 raw → 120 mg/dL
            emit(Libre2StreamEvent.Frame(frame(sensorMinute = 105, currentAdc = 0x04F6))) // 1270 raw → 127
            emit(Libre2StreamEvent.Frame(frame(sensorMinute = 106, currentAdc = 0x04F6)))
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
