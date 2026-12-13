package org.universalcgm.drivers.libre2ble

/**
 * Parsed content of the decrypted 344-byte NFC FRAM of a Libre 2 gen2 sensor.
 *
 * Layout per Juggluco `cpp/libre2_imp/processing/nfc_payload.hpp` (rev 81f5968, GPL-3.0):
 * - `fram_age` (minutes since activation) — u16 at 316;
 * - `footer_age` — u16 at 0x146 (caps the reading age after wear ends);
 * - `phase` — byte 4 (readable while 2..4);
 * - trend ring: 16 records × 6 bytes from offset 28, `trend_pointer` (byte 26) = next write
 *   slot, so the newest completed record is at slot `(trend_pointer + 15) % 16`;
 * - history ring: 32 records × 6 bytes from offset 124, `history_pointer` (byte 27);
 * - three CRC segments [0..24), [24..320), [320..344): CRC16 over `[start+2, end)` stored at
 *   `u16 @start`;
 * - a 6-byte record (little-endian 48 bits): raw ADC = bits 0–13, quality = bits 14–23,
 *   temperature = bits 26–37, thermistor delta = bits 38–46, sign = bit 47.
 */
object NfcFram {
    const val FRAM_BYTES = 344
    const val TREND_OFFSET = 28
    const val TREND_COUNT = 16
    const val HISTORY_OFFSET = 124
    const val HISTORY_COUNT = 32

    data class Parsed(
        /** Minutes since activation (the sensor's own clock). */
        val sensorMinute: Int,
        /** Age of the newest readable record in minutes (footer-capped after wear ends). */
        val readingAgeMinutes: Int,
        /** Raw 14-bit ADC of the newest completed trend record; null when no valid record. */
        val rawAdc: Int?,
        val temperatureCode: Int,
        val phase: Int,
        val checksumsValid: Boolean,
        val pointersValid: Boolean,
        /**
         * The 15-minute history ring (owner request 2026-12-13: «при сканировании пусть
         * достраивает данные на отсутствующий период как в либре»): up to 32 raw ADC
         * values, newest first, 15 minutes apart — what LibreLink backfills from a scan.
         * Null records (raw 0) are skipped.
         */
        val historyRaw: List<Int?>,
    ) {
        /** False while the sensor is not yet producing readings (e.g. during warm-up). */
        val readable: Boolean get() = phase in 2..4
    }

    fun parse(fram: ByteArray): Parsed? {
        if (fram.size != FRAM_BYTES) return null
        val framAge = readU16(fram, 316)
        val footerAge = readU16(fram, 0x146)
        val phase = fram[4].toInt() and 0xFF
        val trendPointer = fram[26].toInt() and 0xFF
        val historyPointer = fram[27].toInt() and 0xFF

        // Three CRC segments; a frame with wrong checksums must not be trusted.
        var checksumsValid = true
        val starts = intArrayOf(0, 24, 320)
        val ends = intArrayOf(24, 320, 344)
        for (i in starts.indices) {
            val crcArea = fram.copyOfRange(starts[i] + 2, ends[i])
            checksumsValid = checksumsValid && Gen2Crypto.crc16(crcArea) == readU16(fram, starts[i])
        }

        val finalReadings = footerAge != 0 && framAge >= footerAge
        val readingAge = if (finalReadings) footerAge else framAge
        val lag = (framAge - trendPointer) and 15
        val pointersValid = trendPointer < TREND_COUNT && historyPointer < HISTORY_COUNT &&
            lag <= minOf(framAge, 5)

        var rawAdc: Int? = null
        var temperature = 0
        if (pointersValid) {
            // The newest completed record: the slot just before the write pointer.
            val slot = (trendPointer + TREND_COUNT - 1) % TREND_COUNT
            val offset = TREND_OFFSET + 6 * slot
            val bits = readU48(fram, offset)
            val adc = (bits and 0x3FFFu).toInt()
            if (adc != 0) {
                rawAdc = adc
                temperature = ((bits shr 26) and 0xFFFu).toInt()
            }
        }

        // The history ring: 32 records × 6 bytes at 124, newest first (the slot just
        // before the history write pointer), 15 minutes apart (owner 2026-12-13).
        val historyRaw = if (pointersValid) {
            (0 until HISTORY_COUNT).map { k ->
                val slot = (historyPointer + HISTORY_COUNT - 1 - k) % HISTORY_COUNT
                val offset = HISTORY_OFFSET + 6 * slot
                val bits = readU48(fram, offset)
                val adc = (bits and 0x3FFFu).toInt()
                if (adc != 0) adc else null
            }
        } else {
            emptyList()
        }

        return Parsed(
            sensorMinute = framAge,
            readingAgeMinutes = readingAge,
            rawAdc = rawAdc,
            temperatureCode = temperature,
            phase = phase,
            checksumsValid = checksumsValid,
            pointersValid = pointersValid,
            historyRaw = historyRaw,
        )
    }

    private fun readU16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun readU48(b: ByteArray, off: Int): ULong {
        var v = 0UL
        for (i in 5 downTo 0) {
            v = (v shl 8) or (b[off + i].toLong() and 0xFF).toULong()
        }
        return v
    }
}
