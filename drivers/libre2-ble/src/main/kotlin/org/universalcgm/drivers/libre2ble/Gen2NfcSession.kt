package org.universalcgm.drivers.libre2ble

import java.security.SecureRandom

/**
 * The NFC side of the Libre 2 "security generation 2" protocol: the authenticated
 * enable-streaming command and the authenticated FRAM read that yields an instant glucose
 * sample (the Juggluco-style "поднёс телефон — увидел значение").
 *
 * Command sequences per Juggluco `Gen2.java` (rev 81f5968, GPL-3.0). Every byte this class
 * sends MUST go through a [org.universalcgm.drivers.libre2.NfcCommandPolicy]-guarded
 * transport; the policy allowlists these exact gen2 shapes only in research builds.
 *
 * SAFETY: the enable command re-targets the sensor's BLE link to this phone (LibreLink
 * alarms stop working for it). The FRAM read (`A1 1F` + `A1 21`) reads memory and is not
 * known to change sensor state.
 */
class Gen2NfcSession(
    /** Transceive including the ISO 15693 response flags byte; null on tag loss/timeout. */
    private val transceive: (ByteArray) -> ByteArray?,
    private val random: SecureRandom = SecureRandom(),
) {
    sealed interface EnableResult {
        /**
         * Streaming is enabled for this phone.
         * @param provisioning 12 bytes: stream prefix, salt, three reply bytes, root slot.
         * @param bleAddress the 6-byte address the sensor now broadcasts on.
         * @param rootSlot 1 or 2.
         */
        data class Success(val provisioning: ByteArray, val bleAddress: ByteArray, val rootSlot: Int) : EnableResult

        data class Failed(val stage: String) : EnableResult
    }

    /** One authenticated NFC read of the 344-byte FRAM: the decrypted bytes. */
    sealed interface FramResult {
        data class Success(val fram: ByteArray) : FramResult
        data class Failed(val stage: String) : FramResult
    }

    /** Root slot + challenge + sensor key, shared by the enable and FRAM-read flows. */
    private class Session(
        val exchange: Gen2Crypto.Exchange,
        val sensorKey: ByteArray,
        val rootSlot: Int,
        var challenge: ByteArray,
    )

    fun enableStreaming(uid: ByteArray): EnableResult {
        if (uid.size != UID_BYTES) return EnableResult.Failed("uid_length")
        val session = openSession(uid) ?: return EnableResult.Failed(openFailure ?: "open_session")
        val hostRandom = ByteArray(Gen2Crypto.RANDOM_BYTES).also(random::nextBytes)
        val request = Gen2Crypto.buildNfcAuthRequest(
            session.exchange, session.sensorKey, ENABLE_STREAMING, session.challenge, hostRandom,
        ) ?: return EnableResult.Failed("build_request")

        val reply = transceive(request) ?: return EnableResult.Failed("enable_no_reply")
        if (reply.isEmpty() || (reply[0].toInt() and 0x01) != 0) return EnableResult.Failed("enable_error_flag")
        val replyBody = reply.copyOfRange(1, reply.size)
        val payload = Gen2Crypto.readCommandReply(
            session.exchange, session.sensorKey, Gen2Crypto.Transport.NFC, replyBody, payloadSize = ENABLE_REPLY_BYTES,
        ) ?: return EnableResult.Failed("enable_reply_rejected")

        val metadata = Gen2Crypto.writeMetadata(session.exchange, session.rootSlot)
        val provisioning = ByteArray(PROVISIONING_BYTES)
        System.arraycopy(metadata, 0, provisioning, 0, 7)
        System.arraycopy(payload, 6, provisioning, 7, 3)
        System.arraycopy(metadata, 7, provisioning, 10, 2)
        val bleAddress = payload.copyOfRange(0, 6)
        return EnableResult.Success(provisioning, bleAddress, session.rootSlot)
    }

    /**
     * Authenticated FRAM read: opens the session with `A1 1F`, then reads all 43 blocks with
     * `A1 21` and decrypts them. Returns the decrypted 344 bytes (parse with [NfcFram]).
     */
    fun readFram(uid: ByteArray): FramResult {
        if (uid.size != UID_BYTES) return FramResult.Failed("uid_length")
        val session = openSession(uid) ?: return FramResult.Failed(openFailure ?: "open_session")
        val hostRandom = ByteArray(Gen2Crypto.RANDOM_BYTES).also(random::nextBytes)
        val request = Gen2Crypto.buildNfcAuthRequest(
            session.exchange, session.sensorKey, AUTHENTICATE_FRAM_READ, session.challenge, hostRandom,
        ) ?: return FramResult.Failed("build_request")

        val reply = transceive(request) ?: return FramResult.Failed("auth_no_reply")
        if (reply.isEmpty() || (reply[0].toInt() and 0x01) != 0) return FramResult.Failed("auth_error_flag")
        val sessionKey = Gen2Crypto.acceptAuthResponse(
            session.exchange, session.sensorKey, session.rootSlot,
            Gen2Crypto.Transport.NFC, reply.copyOfRange(1, reply.size),
        ).getOrNull() ?: return FramResult.Failed("auth_rejected")

        // 43 blocks × 8 bytes = 344, read 3 blocks per command like Juggluco.
        val encrypted = ByteArray(FRAM_BYTES)
        var block = 0
        while (block < FRAM_BLOCKS) {
            val count = minOf(3, FRAM_BLOCKS - block)
            val blockReply = transceive(
                bytes(0x02, 0xA1, TI_MANUFACTURER, READ_BLOCKS, block, count - 1),
            ) ?: return FramResult.Failed("blocks_no_reply")
            if (blockReply.size < BLOCK_REPLY_BYTES + count * BLOCK_BYTES ||
                (blockReply[0].toInt() and 0x01) != 0
            ) {
                return FramResult.Failed("blocks_bad_reply")
            }
            System.arraycopy(blockReply, BLOCK_REPLY_BYTES, encrypted, block * BLOCK_BYTES, count * BLOCK_BYTES)
            block += count
        }
        val nonce = Gen2Crypto.makeDataNonce(session.exchange, Gen2Crypto.Transport.NFC)
        val fram = Gen2Crypto.decryptNfcBlocks(sessionKey, nonce, 0, encrypted)
        return FramResult.Success(fram)
    }

    private var openFailure: String? = null

    /** Root slot → challenge → derived sensor key. Sets [openFailure] on failure. */
    private fun openSession(uid: ByteArray): Session? {
        openFailure = null
        // Android hands the ISO 15693 UID over LSB-first: [unique(6), manufacturer, 0xE0].
        val manufacturer = uid[6].toInt() and 0xFF
        if (manufacturer != TI_MANUFACTURER) {
            openFailure = "not_ti_manufacturer"
            return null
        }

        val rootSlotReply = transceive(bytes(0x02, 0xA1, manufacturer, READ_ROOT_SLOT))
        if (rootSlotReply == null || rootSlotReply.isEmpty() || (rootSlotReply[0].toInt() and 0x01) != 0 || rootSlotReply.size < 5) {
            openFailure = "root_slot_bad_reply"
            return null
        }
        val rootSlot = (rootSlotReply[3].toInt() and 0xFF) or ((rootSlotReply[4].toInt() and 0xFF) shl 8)
        if (rootSlot < 1 || rootSlot > 2) {
            openFailure = "root_slot_out_of_range"
            return null
        }

        val challengeReply = transceive(bytes(0x02, 0xA1, manufacturer, READ_CHALLENGE))
        if (challengeReply == null || challengeReply.size < 1 + Gen2Crypto.NFC_CHALLENGE_BYTES ||
            (challengeReply[0].toInt() and 0x01) != 0
        ) {
            openFailure = "challenge_bad_reply"
            return null
        }
        val challenge = challengeReply.copyOfRange(1, 1 + Gen2Crypto.NFC_CHALLENGE_BYTES)

        val sensorKey = Gen2Crypto.deriveSensorKey(rootSlot, uid) ?: run {
            openFailure = "key_derivation"
            return null
        }
        return Session(Gen2Crypto.newExchange(), sensorKey, rootSlot, challenge)
    }

    companion object {
        const val UID_BYTES = 8
        const val TI_MANUFACTURER = 0x07
        const val READ_ROOT_SLOT = 0x22
        const val READ_CHALLENGE = 0x20
        const val ENABLE_STREAMING = 0x1E
        const val AUTHENTICATE_FRAM_READ = 0x1F
        const val READ_BLOCKS = 0x21
        const val ENABLE_REPLY_BYTES = 9
        const val PROVISIONING_BYTES = 12
        const val FRAM_BYTES = 344
        const val FRAM_BLOCKS = 43
        const val BLOCK_BYTES = 8

        /** Flags byte + 8 bytes of reply header before the block data (Juggluco). */
        const val BLOCK_REPLY_BYTES = 9
    }
}

private fun bytes(vararg values: Int): ByteArray = values.map { it.toByte() }.toByteArray()
