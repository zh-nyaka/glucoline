package org.universalcgm.drivers.libre2ble

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BleFrameTest {
    @Test
    fun `parses records minute and sequence`() {
        val plain = ByteArray(46)
        plain[0] = 0x34
        plain[1] = 0x12 // sequence 0x1234
        // Trend record 0: adc 0x0ABC, temp 0x234, delta 5, negative.
        writeRecord(plain, 0, adc = 0x0ABC, temperature = 0x234, delta = 5, negative = true)
        // Trend record 1: invalid (adc 0).
        writeRecord(plain, 1, adc = 0, temperature = 0, delta = 0, negative = false)
        plain[42] = 0x2A
        plain[43] = 0x05 // minute 0x052A
        val crc = Gen2Crypto.crc16(plain.copyOfRange(2, 44))
        plain[44] = (crc and 0xFF).toByte()
        plain[45] = ((crc ushr 8) and 0xFF).toByte()

        val frame = assertNotNull(BleFrame.parse(plain))

        assertEquals(0x1234, frame.sequence)
        assertEquals(0x052A, frame.sensorMinute)
        assertEquals(10, frame.records.size)

        val current = assertNotNull(frame.current)
        assertTrue(current.valid)
        assertEquals(0x0ABC, current.rawAdc)
        assertEquals(0x234, current.temperatureCode)
        assertEquals(5, current.thermistorAdjustment)
        assertTrue(current.adjustmentNegative)
        assertEquals(0, current.lagMinutes)

        val record1 = frame.records[1]
        assertTrue(!record1.valid)
        assertEquals(2, record1.lagMinutes)
        assertEquals(15, frame.records[6].lagMinutes)
        assertTrue(!frame.records[7].isTrend)
        assertNull(frame.records[7].lagMinutes)
    }

    @Test
    fun `wrong crc rejects the frame`() {
        val plain = ByteArray(46)
        writeRecord(plain, 0, adc = 0x100, temperature = 0, delta = 0, negative = false)
        plain[42] = 0x10
        plain[43] = 0x00
        plain[44] = 0x00
        plain[45] = 0x00 // wrong CRC

        assertNull(BleFrame.parse(plain))
    }    @Test
    fun `wrong length rejects the frame`() {
        assertNull(BleFrame.parse(ByteArray(45)))
    }

    private fun writeRecord(plain: ByteArray, index: Int, adc: Int, temperature: Int, delta: Int, negative: Boolean) {
        var bits = (adc and 0x3FFF) or ((temperature and 0xFFF) shl 14) or ((delta and 31) shl 26)
        if (negative) bits = bits or (1 shl 31)
        val off = 2 + 4 * index
        plain[off] = (bits and 0xFF).toByte()
        plain[off + 1] = ((bits ushr 8) and 0xFF).toByte()
        plain[off + 2] = ((bits ushr 16) and 0xFF).toByte()
        plain[off + 3] = ((bits ushr 24) and 0xFF).toByte()
    }
}

class BleFrameAssemblerTest {
    @Test
    fun `assembles 20 plus 18 plus 8 fragments`() {
        val assembler = BleFrameAssembler()
        val frame = ByteArray(46) { (it * 3).toByte() }

        assertNull(assembler.offer(frame.copyOfRange(0, 20)))
        assertNull(assembler.offer(frame.copyOfRange(20, 38)))
        assertEquals(frame.toList(), assembler.offer(frame.copyOfRange(38, 46))!!.toList())
    }

    @Test
    fun `missing first part drops the tail`() {
        val assembler = BleFrameAssembler()
        assertNull(assembler.offer(ByteArray(18)))
        assertNull(assembler.offer(ByteArray(8)))
    }

    @Test
    fun `unexpected length resets assembly`() {
        val assembler = BleFrameAssembler()
        val frame = ByteArray(46) { (it + 1).toByte() }
        assertNull(assembler.offer(frame.copyOfRange(0, 20)))
        // A stray 8-byte fragment cannot complete the frame without part 2.
        assertNull(assembler.offer(ByteArray(8)))
        // Part 2 arrives only after a fresh part 1.
        assertNull(assembler.offer(frame.copyOfRange(20, 38)))
        assertNull(assembler.offer(frame.copyOfRange(38, 46)))
    }
}

class RawCalibrationTest {
    @Test
    fun `no pairs gives a provisional estimate on the placeholder scale`() {
        val calibration = RawCalibration()
        val estimate = calibration.estimate(8000)
        assertTrue(estimate.provisional)
        assertEquals(0, estimate.calibrationCount)
        // 8000 * 0.1 = 800 mg/dL on the documented placeholder scale.
        assertEquals(800.0, estimate.mgDl, 1e-9)
        assertEquals(RawCalibration.DEFAULT_SLOPE, estimate.slope!!)
    }

    @Test
    fun `single pair anchors the placeholder slope through the pair (owner report 2026-11-26)`() {
        // The owner's morning: one pair from a scan raw 1525 + meter 198 mg/dL (11 mmol/L),
        // then a scan reading raw 1318. The old unit slope displayed 1318 + 198 − 1525 =
        // −9 mg/dL = −0.5 mmol/L. The anchored slope must give a plausible near-pair value.
        val calibration = RawCalibration().withPair(RawCalibration.CalibrationPair(1525, 198.0, 17_000))
        val estimate = calibration.estimate(1318)
        assertTrue(!estimate.provisional)
        assertEquals(1, estimate.calibrationCount)
        assertEquals(RawCalibration.DEFAULT_SLOPE, estimate.slope!!, 1e-9)
        // 0.1 × 1318 + (198 − 0.1 × 1525) = 177.3 mg/dL.
        assertEquals(177.3, estimate.mgDl, 0.01)
        assertTrue(estimate.plausible)
        // At the pair's own raw the meter value is reproduced exactly.
        assertEquals(198.0, calibration.estimate(1525).mgDl, 1e-9)
    }

    @Test
    fun `values outside the meter range are flagged implausible`() {
        // Meter range: 1.1–33.3 mmol/L = 20–600 mg/dL (owner decision 2026-11-27).
        assertTrue(RawCalibration().estimate(1860).plausible) // 186 mg/dL — in range
        assertFalse(RawCalibration().estimate(6500).plausible) // 650 mg/dL — above
        assertFalse(RawCalibration().estimate(150).plausible) // 15 mg/dL — below
        // A genuine severe hypo at 26–39 mg/dL MUST pass through.
        assertTrue(RawCalibration().estimate(300).plausible) // 30 mg/dL — hypo, in range
        assertTrue(RawCalibration().estimate(250).plausible) // 25 mg/dL — deep hypo, in range
    }

    @Test
    fun `sensor age drift decays the slope between calibrations (xDrip-derived)`() {
        val calibration = RawCalibration()
            .withPair(RawCalibration.CalibrationPair(8000, 160.0, sensorMinute = 1440)) // day 1

        // Same age as the pair: no drift.
        assertEquals(160.0, calibration.estimate(8000, sensorAgeMinutes = 1440).mgDl, 1e-9)
        // Two days later: slope × (1 − 0.048×2) = 0.904 → 144.6 mg/dL.
        assertEquals(144.6, calibration.estimate(8000, sensorAgeMinutes = 1440 + 2880).mgDl, 0.1)
        // A month later: the factor is floored at 0.5.
        assertEquals(80.0, calibration.estimate(8000, sensorAgeMinutes = 1440 + 43200).mgDl, 1e-9)
    }

    @Test
    fun `two pairs give a least squares line`() {
        val calibration = RawCalibration()
            .withPair(RawCalibration.CalibrationPair(8000, 160.0, 10))
            .withPair(RawCalibration.CalibrationPair(4000, 80.0, 11))
        val estimate = calibration.estimate(6000)
        assertEquals(120.0, estimate.mgDl, 1e-9)
        assertEquals(0.02, estimate.slope!!, 1e-9)
        assertEquals(0.0, estimate.maxResidualMgDl!!, 1e-9)
    }

    @Test
    fun `implausible slope is clamped`() {
        val calibration = RawCalibration()
            .withPair(RawCalibration.CalibrationPair(8000, 5.0, 10))
            .withPair(RawCalibration.CalibrationPair(8100, 400.0, 11))
        val estimate = calibration.estimate(8000)
        // Degenerate input must not produce a wild value; slope is clamped to the safe range.
        assertTrue(estimate.mgDl > 0)
        assertTrue(estimate.slope!! >= RawCalibration.MIN_SLOPE)
        assertTrue(estimate.slope!! <= RawCalibration.MAX_SLOPE)
    }

    @Test
    fun `newest calibration anchors the line so the display snaps to the meter (owner 2026-11-30)`() {
        // The owner's log 2026-11-30: raw 1226 displayed 161 mg/dL (8.9 mmol/L) while the
        // meter read 97.3 (5.4 mmol/L) — a flat least-squares line over stale high-range
        // pairs. After entering the meter value, the display MUST show it.
        val fresh = listOf(
            RawCalibration.CalibrationPair(2055, 187.38928, sensorMinute = 2709),
            RawCalibration.CalibrationPair(1226, 97.29828, sensorMinute = 2771),
        )
        val stale = listOf(
            RawCalibration.CalibrationPair(2000, 215.0, sensorMinute = 2650),
            RawCalibration.CalibrationPair(1700, 185.0, sensorMinute = 2600),
        )
        val withStale = RawCalibration(stale + fresh)
        // The newest pair's raw reproduces its meter value EXACTLY, whatever stale pairs do.
        assertEquals(97.29828, withStale.estimate(1226, sensorAgeMinutes = 2771).mgDl, 1e-6)
        // Stale pairs may bend the slope but not the anchor — the old fit read 161 here.
        assertTrue(withStale.estimate(1226, sensorAgeMinutes = 2771).mgDl < 110.0)
        // With just the owner's two same-day pairs, both lie on the line.
        val two = RawCalibration(fresh)
        assertEquals(187.38928, two.estimate(2055).mgDl, 1e-6)
        assertEquals((187.38928 - 97.29828) / (2055 - 1226), two.estimate(1000).slope!!, 1e-9)
    }

    @Test
    fun `a meter value outside the meter range never feeds the fit`() {
        // A "LO" finger-stick (5 mg/dL) is not a calibration point: the fit must anchor on
        // the plausible pair instead of producing impossible extrapolations.
        val calibration = RawCalibration(
            listOf(
                RawCalibration.CalibrationPair(8000, 5.0, 10),
                RawCalibration.CalibrationPair(1500, 150.0, 20),
            ),
        )
        val estimate = calibration.estimate(1500)
        assertEquals(150.0, estimate.mgDl, 1e-9)
        assertEquals(RawCalibration.DEFAULT_SLOPE, estimate.slope!!, 1e-9)
    }

    @Test
    fun `adding a calibration immediately moves the display to the meter value`() {
        // The owner's 04:49 scan: raw 2055 showed 226 mg/dL on stale pairs, the meter said
        // 187.4. After the pair is added, the very next estimate at that raw is the meter
        // value — no waiting for the stale fit to slowly converge.
        val stale = listOf(
            RawCalibration.CalibrationPair(2000, 215.0, sensorMinute = 2650),
            RawCalibration.CalibrationPair(1700, 185.0, sensorMinute = 2600),
            RawCalibration.CalibrationPair(2050, 224.0, sensorMinute = 2680),
            RawCalibration.CalibrationPair(1900, 205.0, sensorMinute = 2620),
        )
        val before = RawCalibration(stale)
        val after = RawCalibration(stale + RawCalibration.CalibrationPair(2055, 187.38928, sensorMinute = 2709))
        assertEquals(187.38928, after.estimate(2055, sensorAgeMinutes = 2709).mgDl, 1e-6)
        // And it really was a correction, not a no-op.
        assertTrue(kotlin.math.abs(before.estimate(2055).mgDl - 187.38928) > 1.0)
    }
}
