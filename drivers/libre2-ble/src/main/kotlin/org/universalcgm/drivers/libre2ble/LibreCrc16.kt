package org.universalcgm.drivers.libre2ble

/**
 * Libre CRC16: reflected polynomial 0x8408, init 0xFFFF, odd-length input padded with a zero
 * byte, result bit-reflected and stored little-endian on the wire.
 *
 * Port of Juggluco `cpp/libre2_imp/gen2/protocol.c` (rev 81f5968, GPL-3.0); test vectors in
 * [Gen2CryptoTest] pin it against an independent Python implementation.
 */
internal object LibreCrc16 {
    /** CRC16 over the first [size] bytes of [data]. */
    fun crc16(data: ByteArray, size: Int = data.size): Int {
        var crc = 0xFFFF
        for (i in 0 until size) {
            crc = crcByte(crc, data[i].toInt() and 0xFF)
        }
        if (size and 1 == 1) {
            crc = crcByte(crc, 0)
        }
        var reflected = 0
        repeat(16) {
            reflected = (reflected shl 1) or (crc and 1)
            crc = crc ushr 1
        }
        return reflected
    }

    /** True when the little-endian CRC16 after [payloadSize] bytes matches the payload's CRC. */
    fun matches(frame: ByteArray, payloadSize: Int): Boolean {
        val stored = (frame[payloadSize].toInt() and 0xFF) or ((frame[payloadSize + 1].toInt() and 0xFF) shl 8)
        return crc16(frame, payloadSize) == stored
    }

    private fun crcByte(crc: Int, byte: Int): Int {
        var c = crc xor byte
        repeat(8) {
            c = if (c and 1 != 0) (c ushr 1) xor 0x8408 else c ushr 1
        }
        return c and 0xFFFF
    }
}
