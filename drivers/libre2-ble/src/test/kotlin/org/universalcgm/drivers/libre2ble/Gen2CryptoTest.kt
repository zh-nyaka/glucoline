package org.universalcgm.drivers.libre2ble

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Cross-validated vectors from an independent Python implementation of Juggluco's
 * gen2/protocol.c (rev 81f5968). All fixed inputs below were chosen independently of this
 * Kotlin code; the expected outputs were computed with the Python port.
 */
class Gen2CryptoTest {
    private val uid = bytes(0x12, 0x34, 0x56, 0x78, 0x9A, 0xBC, 0x07, 0xE0)
    private val slot = 1

    private fun sensorKey(): ByteArray? = Gen2Crypto.deriveSensorKey(slot, uid)

    @Test
    fun `sensor key derivation matches reference`() {
        val expected = bytes(0x19, 0x8D, 0x90, 0x85, 0xBB, 0x14, 0xC4, 0xAC, 0xE5, 0xFB, 0xB7, 0xC5, 0x82, 0xF3, 0x7A, 0xEF)
        assertContentEquals(expected, sensorKey())
    }

    @Test
    fun `sensor key derivation slot 2 matches reference`() {
        val expected = bytes(0xE7, 0x46, 0xA1, 0xCF, 0x2D, 0xA9, 0xB2, 0x5E, 0x58, 0x66, 0xBE, 0x20, 0x11, 0x25, 0x6E, 0x92)
        assertContentEquals(expected, Gen2Crypto.deriveSensorKey(2, bytes(0xE0, 0x01, 0x34, 0x56, 0x78, 0x9A, 0x07, 0xBC)))
    }

    @Test
    fun `invalid root slot or uid rejected`() {
        assertNull(Gen2Crypto.deriveSensorKey(0, uid))
        assertNull(Gen2Crypto.deriveSensorKey(3, uid))
        assertNull(Gen2Crypto.deriveSensorKey(1, byteArrayOf(1, 2)))
    }

    @Test
    fun `crc16 matches reference vectors`() {
        assertEquals(0xFFFF, Gen2Crypto.crc16(ByteArray(0)))
        assertEquals(0x0697, Gen2Crypto.crc16(bytes(0x01)))
        assertEquals(0x4E53, Gen2Crypto.crc16(bytes(0x01, 0x02)))
        assertEquals(0x87D1, Gen2Crypto.crc16(ByteArray(23) { it.toByte() }))
    }

    @Test
    fun `nfc auth request matches reference`() {
        val challenge = bytes(
            0x5F, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0xDD, 0xCC, 0xBB, 0xAA, 0xF1, 0xF2, 0xF3,
            0x91, 0x92, 0x93, 0xDE, 0xAD, 0xBE, 0xEF, 0x12, 0x34, 0xC9, 0xBB,
        )
        val hostRandom = bytes(0x7A, 0x0A, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F)
        val expectedWire = bytes(
            0x02, 0xA1, 0x07, 0x1E, 0x6A, 0x3E, 0x84, 0x94, 0xD9, 0x5E, 0x19, 0x1A, 0x0C, 0x9D,
            0x97, 0x94, 0x3B, 0x2E, 0x47,
        )

        val exchange = Gen2Crypto.newExchange()
        val request = Gen2Crypto.buildNfcAuthRequest(
            exchange, sensorKey()!!, command = 0x1E, challenge = challenge, hostRandom = hostRandom,
        )

        assertContentEquals(expectedWire, request)
    }

    @Test
    fun `nfc command reply roundtrip`() {
        val challenge = referenceChallenge()
        val hostRandom = bytes(0x7A, 0x0A, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F)
        val reply = bytes(
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0xF4, 0x66, 0x71, 0xEF, 0x7E, 0x87,
            0x97, 0x1A, 0x07, 0xA7, 0x95, 0x43, 0x2F, 0xC6, 0x7F, 0xD1, 0xA2, 0xE4, 0x49, 0x5F,
            0xEA, 0x0C, 0x61, 0x8B, 0xF4,
        )
        val exchange = Gen2Crypto.newExchange()
        Gen2Crypto.buildNfcAuthRequest(exchange, sensorKey()!!, 0x1E, challenge, hostRandom)

        val payload = Gen2Crypto.readCommandReply(
            exchange, sensorKey()!!, Gen2Crypto.Transport.NFC, reply, payloadSize = 9,
        ) ?: fail("reply rejected")

        // BLE address first, then three provisioning bytes.
        assertContentEquals(bytes(0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x88, 0x99), payload)
    }

    @Test
    fun `nfc command reply with corrupted random echo rejected`() {
        val challenge = referenceChallenge()
        val hostRandom = bytes(0x7A, 0x0A, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F)
        val reply = referenceCommandReply()
        // Corrupt the encrypted sensor echo, then refresh the CRC so the only remaining
        // check that can fail is the decrypted random-echo comparison.
        reply[16] = (reply[16].toInt() xor 0x40).toByte()
        val crc = Gen2Crypto.crc16(reply, 8 + 23)
        reply[31] = (crc and 0xFF).toByte()
        reply[32] = ((crc ushr 8) and 0xFF).toByte()

        val exchange = Gen2Crypto.newExchange()
        Gen2Crypto.buildNfcAuthRequest(exchange, sensorKey()!!, 0x1E, challenge, hostRandom)

        val payload = Gen2Crypto.readCommandReply(
            exchange, sensorKey()!!, Gen2Crypto.Transport.NFC, reply, payloadSize = 9,
        )
        assertNull(payload)
    }

    @Test
    fun `ble auth request matches reference`() {
        val provisioning = bytes(0xDE, 0xAD, 0xBE, 0xEF, 0x91, 0x92, 0x93, 0x77, 0x88, 0x99, 0x01, 0x00)
        val challenge = bytes(0x5F, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0xDD, 0xCC, 0xBB, 0xAA, 0xAA, 0xBB, 0xCC)
        val hostRandom = bytes(0x7A, 0x0A, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F)
        val expected = bytes(
            0x1F, 0x80, 0x2D, 0x3C, 0xC5, 0xBE, 0xE9, 0xB5, 0x81, 0x73, 0x2A, 0x22, 0x64, 0xEE,
            0x66, 0x2E, 0xE3, 0x71, 0x03,
        )

        val exchange = Gen2Crypto.newExchange()
        val request = Gen2Crypto.buildBleAuthRequest(
            exchange, sensorKey()!!, command = 0x1F, provisioning = provisioning,
            challenge = challenge, hostRandom = hostRandom,
        )

        assertContentEquals(expected, request)
    }

    @Test
    fun `ble auth response accepted and session key matches reference`() {
        val provisioning = bytes(0xDE, 0xAD, 0xBE, 0xEF, 0x91, 0x92, 0x93, 0x77, 0x88, 0x99, 0x01, 0x00)
        val challenge = bytes(0x5F, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0xDD, 0xCC, 0xBB, 0xAA, 0xAA, 0xBB, 0xCC)
        val hostRandom = bytes(0x7A, 0x0A, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F)
        val response = bytes(
            0x82, 0xA9, 0xFB, 0xFB, 0x5D, 0x03, 0xE0, 0xA2, 0x75, 0xEA, 0xCC, 0xB3, 0x73, 0xF5,
            0x4F, 0x9B, 0x55, 0x3C, 0x16, 0x57, 0xE5, 0xE1, 0x89, 0x62, 0x4D,
        )
        val expectedSessionKey = bytes(0x74, 0xAF, 0x43, 0xA4, 0x01, 0x57, 0x86, 0x1C, 0x6D, 0x7D, 0xE9, 0x08, 0x70, 0xCA, 0x1A, 0x25)

        val exchange = Gen2Crypto.newExchange()
        Gen2Crypto.buildBleAuthRequest(
            exchange, sensorKey()!!, command = 0x1F, provisioning = provisioning,
            challenge = challenge, hostRandom = hostRandom,
        )
        val result = Gen2Crypto.acceptAuthResponse(
            exchange, sensorKey()!!, slot, Gen2Crypto.Transport.BLE, response,
        )

        assertContentEquals(expectedSessionKey, result.getOrThrow())
    }

    @Test
    fun `auth response with wrong random echo fails with RandomMismatch`() {
        val provisioning = bytes(0xDE, 0xAD, 0xBE, 0xEF, 0x91, 0x92, 0x93, 0x77, 0x88, 0x99, 0x01, 0x00)
        val challenge = bytes(0x5F, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0xDD, 0xCC, 0xBB, 0xAA, 0xAA, 0xBB, 0xCC)
        val hostRandom = bytes(0x7A, 0x0A, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F)
        // Correct response, but the client used a different host random: the echo check
        // is the only thing that can catch it.
        val response = bytes(
            0x82, 0xA9, 0xFB, 0xFB, 0x5D, 0x03, 0xE0, 0xA2, 0x75, 0xEA, 0xCC, 0xB3, 0x73, 0xF5,
            0x4F, 0x9B, 0x55, 0x3C, 0x16, 0x57, 0xE5, 0xE1, 0x89, 0x62, 0x4D,
        )

        val exchange = Gen2Crypto.newExchange()
        Gen2Crypto.buildBleAuthRequest(
            exchange, sensorKey()!!, command = 0x1F, provisioning = provisioning,
            challenge = challenge, hostRandom = bytes(0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07),
        )
        val result = Gen2Crypto.acceptAuthResponse(
            exchange, sensorKey()!!, slot, Gen2Crypto.Transport.BLE, response,
        )

        val failure = assertIs<Gen2Crypto.Gen2Exception>(result.exceptionOrNull()).failure
        assertEquals(Gen2Crypto.AuthFailure.RandomMismatch, failure)
    }

    @Test
    fun `ble frame decryption matches reference and keeps sequence number`() {
        val sessionKey = bytes(0x74, 0xAF, 0x43, 0xA4, 0x01, 0x57, 0x86, 0x1C, 0x6D, 0x7D, 0xE9, 0x08, 0x70, 0xCA, 0x1A, 0x25)
        val streamPrefix = bytes(0xDE, 0xAD, 0xBE, 0xEF)
        val frame = bytes(
            0x07, 0x09, 0xDE, 0xA1, 0x63, 0x02, 0xB7, 0xA4, 0xD9, 0x0A, 0xD6, 0xB3, 0x3E, 0xF7,
            0xBC, 0x61, 0x84, 0xFC, 0xF6, 0x0A, 0xCA, 0xD2, 0x09, 0xC5, 0xFC, 0xF2, 0xE8, 0xAB,
            0xC7, 0xD9, 0xC9, 0xBD, 0x24, 0xA4, 0x4D, 0x93, 0xD6, 0x3D, 0xB7, 0xF8, 0x95, 0x0D,
            0x6C, 0x5D, 0x59, 0xB7,
        )

        val plain = Gen2Crypto.decryptBleFrame(sessionKey, streamPrefix, frame) ?: fail("frame not decrypted")

        assertEquals(46, plain.size)
        assertEquals(0x07, plain[0].toInt() and 0xFF)
        assertEquals(0x09, plain[1].toInt() and 0xFF)
        // minute (uint16 LE at frame[42..43]) from the reference run
        assertEquals(0x050D, (plain[42].toInt() and 0xFF) or ((plain[43].toInt() and 0xFF) shl 8))
        // payload CRC over frame[2..43] (LE at [44..45]) must satisfy the parser
        assertEquals(
            Gen2Crypto.crc16(plain.copyOfRange(2, 44)),
            (plain[44].toInt() and 0xFF) or ((plain[45].toInt() and 0xFF) shl 8),
        )
        assertTrue(BleFrame.parse(plain) != null)
    }

    @Test
    fun `short ble frame rejected`() {
        assertNull(Gen2Crypto.decryptBleFrame(ByteArray(16), ByteArray(4), ByteArray(45)))
    }

    @Test
    fun `metadata contains prefix salt and root slot`() {
        val exchange = Gen2Crypto.newExchange()
        exchange.streamPrefix[0] = 0xDE.toByte()
        exchange.streamPrefix[1] = 0xAD.toByte()
        exchange.streamPrefix[2] = 0xBE.toByte()
        exchange.streamPrefix[3] = 0xEF.toByte()
        exchange.salt[0] = 0x91.toByte()
        exchange.salt[1] = 0x92.toByte()
        exchange.salt[2] = 0x93.toByte()

        val metadata = Gen2Crypto.writeMetadata(exchange, 2)

        assertContentEquals(bytes(0xDE, 0xAD, 0xBE, 0xEF, 0x91, 0x92, 0x93, 0x02, 0x00), metadata)
    }

    private fun referenceChallenge(): ByteArray = bytes(
        0x5F, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0xDD, 0xCC, 0xBB, 0xAA, 0xF1, 0xF2, 0xF3,
        0x91, 0x92, 0x93, 0xDE, 0xAD, 0xBE, 0xEF, 0x12, 0x34, 0xC9, 0xBB,
    )

    private fun referenceCommandReply(): ByteArray = bytes(
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0xF4, 0x66, 0x71, 0xEF, 0x7E, 0x87,
        0x97, 0x1A, 0x07, 0xA7, 0x95, 0x43, 0x2F, 0xC6, 0x7F, 0xD1, 0xA2, 0xE4, 0x49, 0x5F,
        0xEA, 0x0C, 0x61, 0x8B, 0xF4,
    )
}
