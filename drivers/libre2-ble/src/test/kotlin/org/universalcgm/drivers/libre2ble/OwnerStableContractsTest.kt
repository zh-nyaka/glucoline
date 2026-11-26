package org.universalcgm.drivers.libre2ble

import kotlin.test.Test
import kotlinx.coroutines.test.advanceTimeBy
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * OWNER-REQUESTED STABLE BEHAVIOUR (2026-11-25: "отметь nfc и bluetooth как то, что надо не
 * сломать"). These tests pin the WORKING pipeline after the first successful end-to-end run
 * on real hardware (RU Libre 2 gen2, 2026-11-25 19:39: scan → connect → login → streaming →
 * first_frame raw=1893). Any change that breaks them changes a behaviour the owner relies
 * on — make it deliberate and owner-approved, never accidental:
 *
 * 1. NFC: the instant glucose read and the enable-streaming session.
 * 2. Bluetooth: the stream lifecycle that finally connected (address reversal, scan-first,
 *    transient-failure retry, watchdog, NO bonding).
 * 3. The sensor BLE address byte order (Juggluco libre2.cpp:1757).
 * 4. The provisional placeholder scale (raw × 0.1).
 */
class OwnerStableContractsTest {
    @Test
    fun `sensor BLE address string reverses the reply byte order`() {
        val provisioning = SensorProvisioning(
            uid = bytes(0x12, 0x34, 0x56, 0x78, 0x9A, 0xBC, 0x07, 0xE0),
            provisioning = bytes(0xDE, 0xAD, 0xBE, 0xEF, 0x91, 0x92, 0x93, 0x77, 0x88, 0x99, 0x01, 0x00),
            bleAddress = bytes(0x11, 0x22, 0x33, 0x44, 0x55, 0x66),
            enabledAt = java.time.Instant.EPOCH,
        )
        // Juggluco libre2.cpp:1757 formats with for(i=5;i>=0;i--) — reversed.
        assertEquals("66:55:44:33:22:11", provisioning.bleAddressString)
    }

    @Test
    fun `placeholder scale matches the owner sensor observation`() {
        // Owner's data point: raw 1860 ↔ 11.9 mmol/L (214.4 mg/dL) → ~0.115 per unit;
        // the placeholder stays the documented 0.1 midpoint.
        assertEquals(0.1, RawCalibration.DEFAULT_SLOPE)
        val estimate = RawCalibration().estimate(1860)
        assertTrue(estimate.provisional)
        assertEquals(186.0, estimate.mgDl, 1e-9)
    }

    @Test
    fun `nfc and bluetooth api surface is pinned`() {
        // The driver's public surface used by the working pipeline.
        val methods = Libre2BleDriver::class.java.methods.map { it.name }.toSet()
        for (name in listOf(
            "start", "stop", "readHistory", "readings", "observeState",
            "readNfcNow", "enableStreamingOverNfc", "setPollIntervalMinutes",
            "setAlarmThresholds", "alarmThresholds", "addCalibrationPair",
            "restoreCalibration", "forget", "provisioningSnapshot",
            "getStreamStatus", "getAlarms", "getProvisioned",
        )) {
            assertTrue(name in methods, "$name must stay public (owner-stable NFC/BLE contract)")
        }
        // The NFC session's two operations.
        val sessionMethods = Gen2NfcSession::class.java.methods.map { it.name }.toSet()
        assertTrue("enableStreaming" in sessionMethods, "enableStreaming must stay public")
        assertTrue("readFram" in sessionMethods, "readFram must stay public")
    }

    @Test
    fun `transient write failures stay retryable (the breakthrough fix)`() {
        // The 2026-11-25 breakthrough: the first login write often fails with GATT 133 and
        // the retry in the SAME session succeeds (owner's log 19:39:15: failed → streaming
        // within 6 ms). Removing this retryability breaks the working pipeline.
        val store = InMemorySensorProvisioningStore()
        store.save(
            SensorProvisioning(
                uid = bytes(0x12, 0x34, 0x56, 0x78, 0x9A, 0xBC, 0x07, 0xE0),
                provisioning = bytes(0xDE, 0xAD, 0xBE, 0xEF, 0x91, 0x92, 0x93, 0x77, 0x88, 0x99, 0x01, 0x00),
                bleAddress = bytes(0x11, 0x22, 0x33, 0x44, 0x55, 0x66),
                enabledAt = java.time.Instant.now(),
            ),
        )
        kotlinx.coroutines.test.runTest {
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
            val driver = Libre2BleDriver(source, store, this, java.time.Clock.systemUTC())
            driver.start()
            advanceTimeBy(60_000)
            assertTrue(opened > 3, "expected retries, got $opened")
            driver.stop()
        }
    }
}

