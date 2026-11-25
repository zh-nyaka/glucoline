package org.universalcgm.drivers.libre2ble

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * BLE login handshake round-trip against a simulated sensor. The sensor side is implemented
 * with the same primitives (pinned by external vectors elsewhere); the asserted session key
 * for the fixed 16-byte context matches the value computed by the independent Python port.
 */
class Gen2BleHandshakeTest {
    private val sensorKey = Gen2Crypto.deriveSensorKey(1, bytes(0x12, 0x34, 0x56, 0x78, 0x9A, 0xBC, 0x07, 0xE0))!!
    private val provisioning = bytes(0xDE, 0xAD, 0xBE, 0xEF, 0x91, 0x92, 0x93, 0x77, 0x88, 0x99, 0x01, 0x00)
    private val challenge = bytes(0x5F, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x01, 0x02, 0x03, 0x04, 0xAA, 0xBB, 0xCC)
    private val context = bytes(0x60, 0x61, 0x62, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69, 0x6A, 0x6B, 0x6C, 0x6D, 0x6E, 0x6F)

    /** From the independent Python port: KDF(session root slot 1, ctx 0x60..0x6F). */
    private val expectedSessionKey = bytes(
        0x74, 0xAF, 0x43, 0xA4, 0x01, 0x57, 0x86, 0x1C, 0x6D, 0x7D, 0xE9, 0x08, 0x70, 0xCA, 0x1A, 0x25,
    )

    private fun bleNonce(step: Int): ByteArray {
        val salt = provisioning.copyOfRange(4, 7)
        val counter = (challenge[7].toInt() and 0xFF) or
            ((challenge[8].toInt() and 0xFF) shl 8) or
            ((challenge[9].toInt() and 0xFF) shl 16) or
            ((challenge[10].toInt() and 0xFF) shl 24)
        return ByteArray(8).also { n ->
            n[1] = salt[0]
            n[2] = salt[1]
            n[3] = ((salt[2].toInt() and 0x7F) or 0x80).toByte()
            val word = counter + step
            for (i in 0 until 4) n[4 + i] = (word ushr (8 * i)).toByte()
        }
    }

    @Test
    fun `full login handshake`() {
        val handshake = Gen2BleHandshake(sensorKey, rootSlot = 1, provisioning = provisioning)

        assertEquals(Gen2BleHandshake.Phase.AWAIT_CHALLENGE, handshake.phase)
        assertContentEquals(byteArrayOf(0x20), handshake.startRequest())

        // Sensor: decrypt the request, check it, build the response.
        val request = handshake.onChallenge(challenge)
        assertTrue(request != null && request.size == 19)
        assertEquals(Gen2BleHandshake.Phase.AWAIT_RESPONSE, handshake.phase)
        assertEquals(0x1F, request!![0].toInt() and 0xFF)

        val payload = SpeckCipher.cryptCtr(sensorKey, bleNonce(0), request.copyOfRange(1, 19))
        assertContentEquals(challenge.copyOfRange(0, 7), payload.copyOfRange(11, 18)) // sensor random echo
        assertEquals(((0x1F).inv()).toByte(), payload[7]) // ~command
        assertContentEquals(provisioning.copyOfRange(7, 10), payload.copyOfRange(8, 11)) // BLE extra

        val hostRandom = payload.copyOfRange(0, 7)
        val responsePlain = hostRandom + context
        val responseEnc = SpeckCipher.cryptCtr(sensorKey, bleNonce(1), responsePlain)
        val crc = Gen2Crypto.crc16(responseEnc)
        val response = responseEnc + bytes(crc and 0xFF, (crc ushr 8) and 0xFF)

        // First fragment (7 bytes) is not enough.
        assertFalse(handshake.onResponseFragment(response.copyOfRange(0, 7)))
        assertEquals(Gen2BleHandshake.Phase.AWAIT_RESPONSE, handshake.phase)
        // Second fragment completes authentication.
        assertTrue(handshake.onResponseFragment(response.copyOfRange(7, 25)))

        assertEquals(Gen2BleHandshake.Phase.AUTHENTICATED, handshake.phase)
        assertContentEquals(expectedSessionKey, handshake.sessionKey)
    }

    @Test
    fun `wrong length challenge fails the handshake`() {
        val handshake = Gen2BleHandshake(sensorKey, rootSlot = 1, provisioning = provisioning)
        val request = handshake.onChallenge(bytes(1, 2, 3))
        assertTrue(request == null)
        assertEquals(Gen2BleHandshake.Phase.FAILED, handshake.phase)
        assertEquals("build_request", handshake.failureReason)
    }

    @Test
    fun `tampered response is rejected`() {
        val handshake = Gen2BleHandshake(sensorKey, rootSlot = 1, provisioning = provisioning)
        handshake.onChallenge(challenge)

        // A response encrypted with the wrong key cannot echo our random.
        val wrongPlain = bytes(1, 2, 3, 4, 5, 6, 7) + context
        val wrongKey = ByteArray(16) { (it * 3).toByte() }
        val response = SpeckCipher.cryptCtr(wrongKey, bleNonce(1), wrongPlain)
        val crc = Gen2Crypto.crc16(response)
        val full = response + bytes(crc and 0xFF, (crc ushr 8) and 0xFF)

        // First fragment: incomplete, returns false. Second: complete but authentication
        // fails — the wrong key cannot echo our random.
        assertFalse(handshake.onResponseFragment(full.copyOfRange(0, 7)))
        assertFalse(handshake.onResponseFragment(full.copyOfRange(7, 25)))
        assertEquals(Gen2BleHandshake.Phase.FAILED, handshake.phase)
    }

    @Test
    fun `decrypting frames requires a finished handshake`() {
        val handshake = Gen2BleHandshake(sensorKey, rootSlot = 1, provisioning = provisioning)
        assertEquals(null, handshake.decryptFrame(ByteArray(46)))
    }
}
