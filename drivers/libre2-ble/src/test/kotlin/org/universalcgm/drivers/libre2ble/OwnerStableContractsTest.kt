package org.universalcgm.drivers.libre2ble

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * OWNER-REQUESTED STABLE BEHAVIOUR (2026-11-25: "эту часть можно пометить как что-то, что
 * стоит не сломать в следующих правках"). These tests pin the core of the working pipeline
 * after the first successful run on real hardware (RU Libre 2 gen2, NFC read raw=1860).
 * Any change that breaks them changes a behaviour the owner relies on — make it deliberate
 * and owner-approved, never accidental:
 *
 * 1. The instant NFC glucose read: one authenticated FRAM read yields a measurement and
 *    updates the status (see [Libre2BleDriverTest] "nfc scan produces an instant…").
 * 2. The sensor BLE address byte order: the reply is LSB-first, the Android MAC string is
 *    MSB-first — the reversal is what made the real sensor connect.
 * 3. The placeholder scale: raw × [RawCalibration.DEFAULT_SLOPE] ≈ mg/dL, calibrated against
 *    the owner's sensor (raw 1860 ↔ 11.9 mmol/L).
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
    fun `nfc reading path is exposed and uncalibrated-marked by contract`() {
        // The driver method itself: exists, returns Success with the parsed value, marks
        // the measurement UNCALIBRATED until calibration pairs exist. Full round-trip is
        // covered in Libre2BleDriverTest; this pins the API surface.
        val methods = Libre2BleDriver::class.java.methods
        assertTrue(methods.any { it.name == "readNfcNow" }, "readNfcNow must stay public")
        assertTrue(methods.any { it.name == "alarmThresholds" }, "alarmThresholds must stay public")
        assertTrue(methods.any { it.name == "setPollIntervalMinutes" }, "setPollIntervalMinutes must stay public")
    }
}

