package org.universalcgm.drivers.libre2ble

/**
 * Parsed content of a decrypted 46-byte Libre 2 BLE frame.
 *
 * Layout (community-documented; Juggluco `libre2_imp/processing/ble_processing.hpp`,
 * rev 81f5968, GPL-3.0 — see docs/PROTOCOL_RESEARCH.md):
 * - bytes 0–1: sequence number (plaintext, kept by the decryptor);
 * - bytes 2–41: ten 32-bit little-endian records; the first seven are trend samples at
 *   [0, 2, 4, 6, 7, 12, 15] minutes before the frame's sensor minute, the last three are
 *   15-minute history records;
 * - bytes 42–43: the frame's sensor minute (uint16 LE);
 * - bytes 44–45: CRC16 over bytes 2–43.
 *
 * A record packs: 14-bit raw ADC, 12-bit temperature, 5-bit thermistor adjustment and its
 * sign. `adc == 0` marks an invalid record.
 */
class BleFrame private constructor(
    /** Rolling sequence number; increments per frame. */
    val sequence: Int,
    /** Sensor age in minutes when the frame was produced. */
    val sensorMinute: Int,
    val records: List<RawRecord>,
) {
    /** One unpacked 32-bit record. */
    data class RawRecord(
        /** Index within the frame payload (0–9). */
        val index: Int,
        /** True for the seven per-minute trend records, false for the three history ones. */
        val isTrend: Boolean,
        /** Minutes before [sensorMinute] this sample was taken (trend records only). */
        val lagMinutes: Int?,
        /** Raw 14-bit ADC value; 0 means the record is invalid. */
        val rawAdc: Int,
        /** 12-bit temperature code. */
        val temperatureCode: Int,
        /** Thermistor adjustment magnitude and sign from the record. */
        val thermistorAdjustment: Int,
        val adjustmentNegative: Boolean,
    ) {
        val valid: Boolean get() = rawAdc != 0
    }

    /** The freshest sample: trend record 0 (lag 0). Null while it is invalid. */
    val current: RawRecord? get() = records.firstOrNull { it.isTrend && it.index == 0 }

    companion object {
        const val FRAME_BYTES = 46
        const val RECORD_COUNT = 10
        val TREND_LAGS = intArrayOf(0, 2, 4, 6, 7, 12, 15)

        /**
         * Parses a decrypted frame (sequence number first). Returns null when the length or the
         * payload CRC is wrong — such frames must be discarded, never partially trusted.
         *
         * Offsets in the 46-byte frame: sequence [0..1], ten records [2..41], sensor minute
         * [42..43], CRC16 over bytes 2–43 stored at [44..45].
         */
        fun parse(decrypted: ByteArray): BleFrame? {
            if (decrypted.size != FRAME_BYTES) return null
            val plain = decrypted
            if (Gen2Crypto.crc16(plain.copyOfRange(2, 44)) != readU16(plain, 44)) return null

            val records = ArrayList<RawRecord>(RECORD_COUNT)
            for (i in 0 until RECORD_COUNT) {
                val bits = readU32(plain, 2 + 4 * i)
                val isTrend = i < 7
                records += RawRecord(
                    index = i,
                    isTrend = isTrend,
                    lagMinutes = if (isTrend) TREND_LAGS[i] else null,
                    rawAdc = bits and 0x3FFF,
                    temperatureCode = (bits ushr 14) and 0xFFF,
                    thermistorAdjustment = (bits ushr 26) and 31,
                    adjustmentNegative = (bits ushr 31) != 0,
                )
            }
            return BleFrame(
                sequence = readU16(plain, 0),
                sensorMinute = readU16(plain, 42),
                records = records,
            )
        }

        private fun readU16(b: ByteArray, off: Int): Int =
            (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

        private fun readU32(b: ByteArray, off: Int): Int =
            readU16(b, off) or (readU16(b, off + 2) shl 16)
    }
}
