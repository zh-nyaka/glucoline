package org.universalcgm.drivers.libre2ble

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** FRAM layout per Juggluco nfc_payload.hpp; CRCs computed with our (pinned) Gen2Crypto.crc16. */
class NfcFramTest {
    private fun fram(block: (ByteArray) -> Unit = {}): ByteArray {
        val f = ByteArray(NfcFram.FRAM_BYTES)
        f[4] = 3.toByte() // phase: readable
        writeU16(f, 316, 100) // fram_age
        writeU16(f, 0x146, 0) // footer_age: not final
        f[26] = 4 // trend_pointer (lag 0 at age 100)
        f[27] = 3 // history_pointer
        block(f)
        fixChecksums(f)
        return f
    }

    private fun fixChecksums(f: ByteArray) {
        val starts = intArrayOf(0, 24, 320)
        val ends = intArrayOf(24, 320, 344)
        for (i in starts.indices) {
            val crc = Gen2Crypto.crc16(f.copyOfRange(starts[i] + 2, ends[i]))
            writeU16(f, starts[i], crc)
        }
    }

    private fun writeU16(b: ByteArray, off: Int, v: Int) {
        b[off] = (v and 0xFF).toByte()
        b[off + 1] = ((v ushr 8) and 0xFF).toByte()
    }

    /** 6-byte little-endian record: adc (14 bits) + temperature (12 bits at bit 26). */
    private fun writeRecord(f: ByteArray, slot: Int, adc: Int, temperature: Int) {
        val bits = (adc and 0x3FFF).toLong() or ((temperature and 0xFFF).toLong() shl 26)
        val off = NfcFram.TREND_OFFSET + 6 * slot
        for (i in 0 until 6) {
            f[off + i] = ((bits ushr (8 * i)) and 0xFF).toByte()
        }
    }

    @Test
    fun `parses the newest trend record`() {
        // trend_pointer = 4 → newest completed record at slot 3.
        val f = fram { writeRecord(it, 3, adc = 0x1F40, temperature = 0x234) }

        val parsed = NfcFram.parse(f)!!

        assertTrue(parsed.checksumsValid)
        assertTrue(parsed.pointersValid)
        assertTrue(parsed.readable)
        assertEquals(100, parsed.sensorMinute)
        assertEquals(100, parsed.readingAgeMinutes)
        assertEquals(0x1F40, parsed.rawAdc)
        assertEquals(0x234, parsed.temperatureCode)
    }

    @Test
    fun `checksum mismatch is visible`() {
        val f = fram { writeRecord(it, 3, 0x1000, 0) }
        f[300] = (f[300].toInt() xor 0x40).toByte() // corrupt a data byte, keep the stored CRC

        val parsed = NfcFram.parse(f)!!

        assertFalse(parsed.checksumsValid)
    }

    @Test
    fun `warm-up record gives no value`() {
        val f = fram { writeRecord(it, 3, adc = 0, temperature = 0) }

        val parsed = NfcFram.parse(f)!!

        assertNull(parsed.rawAdc)
    }

    @Test
    fun `unreadable phase is reported`() {
        val f = fram { it[4] = 1 }

        val parsed = NfcFram.parse(f)!!

        assertFalse(parsed.readable)
    }

    @Test
    fun `wrong length rejected`() {
        assertNull(NfcFram.parse(ByteArray(343)))
    }
}
