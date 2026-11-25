package org.universalcgm.drivers.libre2ble

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Full NFC enable-streaming round-trip against a simulated sensor. The simulator implements
 * the sensor side of the protocol with the same crypto (the crypto itself is pinned by
 * externally generated vectors in [Gen2CryptoTest]); this test validates the command
 * sequence, reply parsing and provisioning assembly.
 */
class Gen2NfcSessionTest {
    private val uid = bytes(0x12, 0x34, 0x56, 0x78, 0x9A, 0xBC, 0x07, 0xE0)
    private val rootSlot = 1
    private val sensorRandom = bytes(0x5F, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06)
    private val counterBytes = bytes(0x01, 0x02, 0x03, 0x04)
    private val salt = bytes(0x91, 0x92, 0x93)
    private val streamPrefix = bytes(0xDE, 0xAD, 0xBE, 0xEF)
    private val bleAddress = bytes(0x11, 0x22, 0x33, 0x44, 0x55, 0x66)
    private val replyExtra = bytes(0x77, 0x88, 0x99)
    private val context = bytes(0x60, 0x61, 0x62, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69, 0x6A, 0x6B, 0x6C, 0x6D, 0x6E, 0x6F)

    /** Prefixes every ISO 15693 reply with a clean flags byte, as Android does. */
    private class Transceiver(private val handle: (ByteArray) -> ByteArray?) {
        var sent: MutableList<ByteArray> = mutableListOf()
        fun transceive(command: ByteArray): ByteArray? {
            sent += command
            return handle(command)?.let { byteArrayOf(0x00) + it }
        }
    }

    private fun challenge(): ByteArray {
        val body = sensorRandom + counterBytes + bytes(0xF1, 0xF2, 0xF3) + salt + streamPrefix + bytes(0x12, 0x34)
        val crc = Gen2Crypto.crc16(body)
        return body + bytes(crc and 0xFF, (crc ushr 8) and 0xFF)
    }

    private fun sensorKey(): ByteArray = Gen2Crypto.deriveSensorKey(rootSlot, uid)!!

    private fun authNonce(step: Int): ByteArray {
        val exchange = Gen2Crypto.newExchange()
        // Rebuild the nonce exactly as the crypto layer does for this challenge.
        salt.copyInto(exchange.salt)
        counterBytes.copyInto(exchange.counter)
        return with(exchange) {
            ByteArray(8).also { n ->
                n[1] = salt[0]
                n[2] = salt[1]
                n[3] = (salt[2].toInt() and 0x7F).toByte()
                val counter = (counter[0].toInt() and 0xFF) or
                    ((counter[1].toInt() and 0xFF) shl 8) or
                    ((counter[2].toInt() and 0xFF) shl 16) or
                    ((counter[3].toInt() and 0xFF) shl 24)
                val word = counter + step
                for (i in 0 until 4) n[4 + i] = (word ushr (8 * i)).toByte()
            }
        }
    }

    @Test
    fun `enable streaming roundtrip`() {
        val challenge = challenge()
        lateinit var hostRandomEcho: ByteArray

        val transceiver = Transceiver { command ->
            when {
                command.contentEquals(bytes(0x02, 0xA1, 0x07, 0x22)) ->
                    byteArrayOf(0x00, 0x00, rootSlot.toByte(), 0x00)

                command.size == 4 && command[3] == 0x20.toByte() -> challenge

                command.size == 19 && command[3] == 0x1E.toByte() -> {
                    // Sensor: decrypt the request, echo the sensor random, hand out the BLE
                    // address, and echo the host random.
                    val payload = SpeckCipher.cryptCtr(
                        sensorKey(), authNonce(0), command.copyOfRange(4, 19),
                    )
                    hostRandomEcho = payload.copyOfRange(0, 7)
                    assertContentEquals(sensorRandom, payload.copyOfRange(8, 15))
                    assertEquals(((0x1E).inv()).toByte(), payload[7])

                    val plain = sensorRandom + bleAddress + replyExtra + hostRandomEcho
                    val encrypted = SpeckCipher.cryptCtr(sensorKey(), authNonce(1), plain)
                    val crc = Gen2Crypto.crc16(encrypted)
                    ByteArray(8) + encrypted + bytes(crc and 0xFF, (crc ushr 8) and 0xFF)
                }

                else -> null
            }
        }

        val session = Gen2NfcSession(transceiver::transceive)
        val result = session.enableStreaming(uid)

        val success = assertIs<Gen2NfcSession.EnableResult.Success>(result)
        assertEquals(rootSlot, success.rootSlot)
        assertContentEquals(bleAddress, success.bleAddress)
        // provisioning = prefix(4) + salt(3) + reply extra(3) + root slot(2)
        assertContentEquals(streamPrefix + salt + replyExtra + bytes(0x01, 0x00), success.provisioning)
        // Exactly three commands left the phone, in the documented order.
        assertEquals(3, transceiver.sent.size)
        assertEquals(listOf(0x22, 0x20, 0x1E), transceiver.sent.map { it[3].toInt() and 0xFF })
    }

    @Test
    fun `non TI uid refused before any command is sent`() {
        var sent = 0
        val session = Gen2NfcSession(transceive = { sent++; null })
        val result = session.enableStreaming(bytes(0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0xE0, 0x07))
        assertTrue(result is Gen2NfcSession.EnableResult.Failed)
        assertEquals("not_ti_manufacturer", (result as Gen2NfcSession.EnableResult.Failed).stage)
        assertEquals(0, sent)
    }

    @Test
    fun `root slot out of range stops the session`() {
        val session = Gen2NfcSession(transceive = { command ->
            when {
                command.contentEquals(bytes(0x02, 0xA1, 0x07, 0x22)) ->
                    byteArrayOf(0x00, 0x00, 0x00, 0x07, 0x00) // flags + 2 + slot 7
                else -> null
            }
        })
        val result = session.enableStreaming(uid)
        assertTrue(result is Gen2NfcSession.EnableResult.Failed)
        assertEquals("root_slot_out_of_range", (result as Gen2NfcSession.EnableResult.Failed).stage)
    }

    @Test
    fun `sensor rejecting the enable command is reported`() {
        val challenge = challenge()
        val session = Gen2NfcSession(transceive = { command ->
            when {
                command.contentEquals(bytes(0x02, 0xA1, 0x07, 0x22)) ->
                    byteArrayOf(0x00, 0x00, 0x00, rootSlot.toByte(), 0x00)
                command.size == 4 && command[3] == 0x20.toByte() -> byteArrayOf(0x00) + challenge
                command.size == 19 && command[3] == 0x1E.toByte() -> byteArrayOf(0x01) // error flag
                else -> null
            }
        })
        val result = session.enableStreaming(uid)
        assertTrue(result is Gen2NfcSession.EnableResult.Failed)
        assertEquals("enable_error_flag", (result as Gen2NfcSession.EnableResult.Failed).stage)
    }

    @Test
    fun `authenticated FRAM read roundtrip`() {
        val challenge = challenge()
        val sensorFram = ByteArray(Gen2NfcSession.FRAM_BYTES).also { fram ->
            fram[4] = 3
            fram[26] = 4
            fram[27] = 3
            writeU16(fram, 316, 100)
            writeU16(fram, 0x146, 0)
            writeU48(fram, NfcFram.TREND_OFFSET + 6 * 3, (0x1F40).toLong() or (0x234L shl 26))
            // CRCs as the sensor would store them.
            val starts = intArrayOf(0, 24, 320)
            val ends = intArrayOf(24, 320, 344)
            for (i in starts.indices) {
                writeU16(fram, starts[i], Gen2Crypto.crc16(fram.copyOfRange(starts[i] + 2, ends[i])))
            }
        }
        val sensorKey = Gen2Crypto.deriveSensorKey(rootSlot, uid)!!
        val sessionKey = Gen2Crypto.deriveSessionKey(rootSlot, context)
        val dataNonce = dataNonceFor(challenge)

        val session = Gen2NfcSession(transceive = { command ->
            when {
                command.contentEquals(bytes(0x02, 0xA1, 0x07, 0x22)) ->
                    byteArrayOf(0x00, 0x00, 0x00, rootSlot.toByte(), 0x00)
                command.size == 4 && command[3] == 0x20.toByte() -> byteArrayOf(0x00) + challenge
                command.size == 19 && command[3] == 0x1F.toByte() -> {
                    // Sensor: verify the request, answer with hostRandom echo + session context.
                    val payload = SpeckCipher.cryptCtr(sensorKey, authNonce(0), command.copyOfRange(4, 19))
                    assertContentEquals(sensorRandom, payload.copyOfRange(8, 15))
                    val plain = payload.copyOfRange(0, 7) + context
                    val enc = SpeckCipher.cryptCtr(sensorKey, authNonce(1), plain)
                    val crc = Gen2Crypto.crc16(enc)
                    // flags(1) + header(8) + enc(23) + crc(2) — 34 bytes total.
                    ByteArray(9) + enc + bytes(crc and 0xFF, (crc ushr 8) and 0xFF)
                }
                command.size == 6 && command[3] == 0x21.toByte() -> {
                    // Read blocks: flags + 8 header + encrypted blocks (CTR is symmetric).
                    val firstBlock = command[4].toInt() and 0xFF
                    val count = (command[5].toInt() and 0xFF) + 1
                    val plain = sensorFram.copyOfRange(firstBlock * 8, (firstBlock + count) * 8)
                    val enc = Gen2Crypto.decryptNfcBlocks(sessionKey, dataNonce, firstBlock, plain)
                    // flags(1) + header(8) + encrypted blocks.
                    ByteArray(9) + enc
                }
                else -> null
            }
        })

        val result = session.readFram(uid)

        val success = kotlin.test.assertIs<Gen2NfcSession.FramResult.Success>(result)
        assertContentEquals(sensorFram, success.fram)
        // And the FRAM parses into a reading.
        val parsed = NfcFram.parse(success.fram)!!
        assertEquals(0x1F40, parsed.rawAdc)
    }

    private fun writeU16(b: ByteArray, off: Int, v: Int) {
        b[off] = (v and 0xFF).toByte()
        b[off + 1] = ((v ushr 8) and 0xFF).toByte()
    }

    private fun writeU48(b: ByteArray, off: Int, v: Long) {
        for (i in 0 until 6) {
            b[off + i] = ((v ushr (8 * i)) and 0xFF).toByte()
        }
    }

    /** The FRAM data nonce: prefix/epoch from the challenge, bit 7 of byte 5 clear. */
    private fun dataNonceFor(challenge: ByteArray): ByteArray {
        val exchange = Gen2Crypto.newExchange()
        System.arraycopy(challenge, 17, exchange.streamPrefix, 0, 4)
        System.arraycopy(challenge, 14, exchange.salt, 0, 3)
        System.arraycopy(challenge, 21, exchange.nfcEpoch, 0, 2)
        return Gen2Crypto.makeDataNonce(exchange, Gen2Crypto.Transport.NFC)
    }

    private fun readU32(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)
}
