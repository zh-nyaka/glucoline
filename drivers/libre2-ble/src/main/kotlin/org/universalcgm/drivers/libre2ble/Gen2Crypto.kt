package org.universalcgm.drivers.libre2ble

/**
 * FreeStyle Libre 2 "security generation 2" protocol crypto: key derivation (CMAC KDF),
 * authenticated command construction, response verification and data decryption.
 *
 * Algorithmic port of Juggluco `cpp/libre2_imp/gen2/protocol.c` (rev 81f5968, GPL-3.0);
 * docs/PROTOCOL_RESEARCH.md, "Provenance log". Test vectors in [Gen2CryptoTest] were produced
 * by an independent Python implementation of the same source, so a transcription error in this
 * port fails the tests rather than corrupting a sensor exchange.
 *
 * The primitives live in their own objects ([LibreCrc16], [Gen2KeyDerivation],
 * [Gen2FrameCipher], [SpeckCipher]); this object keeps the wire-layout rules and the public
 * surface the sessions and tests code against.
 *
 * Wire layouts (offsets include the ISO 15693 response-flags byte where noted):
 * - NFC challenge, 25 bytes: sensor_random[0..6], counter[7..10], unknown[11..13],
 *   salt[14..16], stream_prefix[17..20], nfc_epoch[21..22], CRC16 over bytes 0..22 at [23..24].
 * - BLE challenge, 14 bytes: sensor_random[0..6], counter[7..10], remainder unused.
 * - Auth request, 19 bytes: NFC header `00 00 00 cmd` (or BLE header `cmd`), then an encrypted
 *   payload of host_random[7], ~cmd, [BLE: provisioning[7..9]], sensor_random[7].
 * - Auth response, NFC 33 / BLE 25 bytes: 8-byte NFC header, encrypted host_random echo[7] +
 *   16-byte session-key context, CRC16. Decrypted with the auth nonce at counter step +1.
 * - Command reply, 8-byte NFC header + encrypted(sensor_random echo, payload, host_random echo)
 *   + CRC16.
 */
internal object Gen2Crypto {
    const val KEY_BYTES = 16
    const val RANDOM_BYTES = 7
    const val AUTH_REQUEST_BYTES = 19
    const val NFC_CHALLENGE_BYTES = 25
    const val BLE_CHALLENGE_BYTES = 14
    const val BLE_PROVISIONING_BYTES = 10
    const val BLE_RESPONSE_BYTES = 25
    const val NFC_RESPONSE_BYTES = 33
    const val BLE_FRAME_BYTES = 46
    const val METADATA_BYTES = 9
    const val BLOCK_BYTES = 8

    enum class Transport { NFC, BLE }

    /** One challenge/response exchange; the fields keep their wire byte order. */
    internal class Exchange {
        val streamPrefix = ByteArray(4)
        val salt = ByteArray(3)
        val counter = ByteArray(4)
        val sensorRandom = ByteArray(RANDOM_BYTES)
        val hostRandom = ByteArray(RANDOM_BYTES)
        val nfcEpoch = ByteArray(2)
    }

    sealed interface AuthFailure {
        /** The challenge's CRC16 did not match (bad read or not a Gen2 sensor). */
        data object BadChallenge : AuthFailure

        /** Response length wrong for the transport. */
        data object BadLength : AuthFailure

        /** NFC response CRC16 mismatch. */
        data object BadResponseCrc : AuthFailure

        /** The sensor did not echo our random — wrong key, wrong slot or a replay. */
        data object RandomMismatch : AuthFailure
    }

    class Gen2Exception(val failure: AuthFailure) : Exception("Gen2 authentication failed: $failure")

    /** Creates [Exchange] for tests and NFC use; the driver uses the parse functions below. */
    fun newExchange(): Exchange = Exchange()

    /** Sensor key = KDF(sensor root, sensor label, UID without its two trailing bytes). */
    fun deriveSensorKey(rootSlot: Int, uid: ByteArray): ByteArray? =
        Gen2KeyDerivation.deriveSensorKey(rootSlot, uid)

    /** Session key = KDF(session root, session label, the 16-byte context of the response). */
    fun deriveSessionKey(rootSlot: Int, context16: ByteArray): ByteArray =
        Gen2KeyDerivation.deriveSessionKey(rootSlot, context16)

    /**
     * Parses the 25-byte NFC challenge and builds the 19-byte authenticated command.
     * On success [exchange] is fully initialised for later response/reply handling.
     */
    fun buildNfcAuthRequest(
        exchange: Exchange,
        sensorKey: ByteArray,
        command: Int,
        challenge: ByteArray,
        hostRandom: ByteArray,
    ): ByteArray? {
        if (challenge.size != NFC_CHALLENGE_BYTES) return null
        if (!LibreCrc16.matches(challenge, 23)) return null
        System.arraycopy(challenge, 0, exchange.sensorRandom, 0, 7)
        System.arraycopy(challenge, 7, exchange.counter, 0, 4)
        System.arraycopy(challenge, 14, exchange.salt, 0, 3)
        System.arraycopy(challenge, 17, exchange.streamPrefix, 0, 4)
        System.arraycopy(challenge, 21, exchange.nfcEpoch, 0, 2)
        return writeAuthRequest(exchange, sensorKey, Transport.NFC, command, null, hostRandom)
    }

    /**
     * Builds the 19-byte BLE login request. [provisioning] is the 10-byte record saved when
     * streaming was enabled over NFC (prefix, salt, three reply bytes); [challenge] is the
     * 14-byte notification from the login characteristic.
     */
    fun buildBleAuthRequest(
        exchange: Exchange,
        sensorKey: ByteArray,
        command: Int,
        provisioning: ByteArray,
        challenge: ByteArray,
        hostRandom: ByteArray,
    ): ByteArray? {
        if (provisioning.size < BLE_PROVISIONING_BYTES || challenge.size != BLE_CHALLENGE_BYTES) return null
        System.arraycopy(provisioning, 0, exchange.streamPrefix, 0, 4)
        System.arraycopy(provisioning, 4, exchange.salt, 0, 3)
        System.arraycopy(challenge, 0, exchange.sensorRandom, 0, 7)
        System.arraycopy(challenge, 7, exchange.counter, 0, 4)
        return writeAuthRequest(exchange, sensorKey, Transport.BLE, command, provisioning.copyOfRange(7, 10), hostRandom)
    }

    private fun writeAuthRequest(
        exchange: Exchange,
        sensorKey: ByteArray,
        transport: Transport,
        command: Int,
        bleExtra: ByteArray?,
        hostRandom: ByteArray,
    ): ByteArray? {
        val headerSize = if (transport == Transport.BLE) 1 else 4
        val request = ByteArray(AUTH_REQUEST_BYTES)
        System.arraycopy(hostRandom, 0, exchange.hostRandom, 0, RANDOM_BYTES)
        var p = headerSize
        hostRandom.copyInto(request, p)
        p += RANDOM_BYTES
        request[p++] = ((command).inv()).toByte()
        if (bleExtra != null) {
            if (bleExtra.size != 3) return null
            bleExtra.copyInto(request, p)
            p += 3
        }
        exchange.sensorRandom.copyInto(request, p)
        val payload = request.copyOfRange(headerSize, AUTH_REQUEST_BYTES)
        val nonce = Gen2FrameCipher.makeAuthNonce(exchange, transport, step = 0)
        val encrypted = SpeckCipher.cryptCtr(sensorKey, nonce, payload)
        encrypted.copyInto(request, headerSize)
        if (transport == Transport.NFC) {
            request[0] = 0x02 // NFC flags: high data rate
            request[1] = 0xA1.toByte() // Abbott custom command
            request[2] = 0x07 // IC manufacturer (TI)
        }
        request[headerSize - 1] = command.toByte()
        return request
    }

    /**
     * Verifies an authentication response and derives the session key. [response] excludes the
     * ISO 15693 flags byte: 33 bytes for NFC, 25 for BLE. The nfc header bytes [0..7] are not
     * part of the crypto.
     */
    fun acceptAuthResponse(
        exchange: Exchange,
        sensorKey: ByteArray,
        rootSlot: Int,
        transport: Transport,
        response: ByteArray,
    ): Result<ByteArray> {
        val headerSize = if (transport == Transport.NFC) 8 else 0
        val plainSize = 23
        if (response.size != headerSize + plainSize + 2) {
            return Result.failure(Gen2Exception(AuthFailure.BadLength))
        }
        // CRC16 sits directly after the encrypted payload, inside the response.
        val framed = response.copyOfRange(headerSize, response.size)
        if (transport == Transport.NFC && !LibreCrc16.matches(framed, plainSize)) {
            return Result.failure(Gen2Exception(AuthFailure.BadResponseCrc))
        }
        val payload = framed.copyOfRange(0, plainSize)
        val nonce = Gen2FrameCipher.makeAuthNonce(exchange, transport, step = 1)
        val plain = SpeckCipher.cryptCtr(sensorKey, nonce, payload)
        if (!plain.copyOfRange(0, RANDOM_BYTES).contentEquals(exchange.hostRandom)) {
            return Result.failure(Gen2Exception(AuthFailure.RandomMismatch))
        }
        if (rootSlot < Gen2RootKeys.SLOT_MIN || rootSlot > Gen2RootKeys.SLOT_MAX) {
            return Result.failure(Gen2Exception(AuthFailure.BadLength))
        }
        return Result.success(Gen2KeyDerivation.deriveSessionKey(rootSlot, plain.copyOfRange(7, 23)))
    }

    /**
     * Verifies both random echoes of a command reply and returns the [payloadSize]-byte payload.
     * [response] excludes the ISO 15693 flags byte.
     */
    fun readCommandReply(
        exchange: Exchange,
        sensorKey: ByteArray,
        transport: Transport,
        response: ByteArray,
        payloadSize: Int,
    ): ByteArray? {
        val headerSize = if (transport == Transport.NFC) 8 else 0
        val encryptedSize = payloadSize + 2 * RANDOM_BYTES
        if (response.size != headerSize + encryptedSize + 2) return null
        // CRC16 sits directly after the encrypted region, inside the response.
        val framed = response.copyOfRange(headerSize, response.size)
        if (transport == Transport.NFC && !LibreCrc16.matches(framed, encryptedSize)) return null
        val encrypted = framed.copyOfRange(0, encryptedSize)
        val nonce = Gen2FrameCipher.makeAuthNonce(exchange, transport, step = 1)
        val plain = SpeckCipher.cryptCtr(sensorKey, nonce, encrypted)
        if (!plain.copyOfRange(0, RANDOM_BYTES).contentEquals(exchange.sensorRandom)) return null
        val tail = plain.copyOfRange(RANDOM_BYTES + payloadSize, plain.size)
        if (!tail.copyOfRange(0, RANDOM_BYTES).contentEquals(exchange.hostRandom)) return null
        return plain.copyOfRange(RANDOM_BYTES, RANDOM_BYTES + payloadSize)
    }

    /** 9-byte provisioning metadata: stream prefix, salt, root slot (little-endian). */
    fun writeMetadata(exchange: Exchange, rootSlot: Int): ByteArray {
        val metadata = ByteArray(METADATA_BYTES)
        exchange.streamPrefix.copyInto(metadata, 0)
        exchange.salt.copyInto(metadata, 4)
        metadata[7] = (rootSlot and 0xFF).toByte()
        metadata[8] = ((rootSlot ushr 8) and 0xFF).toByte()
        return metadata
    }

    /** Session nonce for NFC FRAM block reads. */
    fun makeDataNonce(exchange: Exchange, transport: Transport): ByteArray =
        Gen2FrameCipher.makeDataNonce(exchange, transport)

    /** Decrypts [blockCount] consecutive 8-byte FRAM blocks starting at [firstBlock]. */
    fun decryptNfcBlocks(
        sessionKey: ByteArray,
        sessionNonce: ByteArray,
        firstBlock: Int,
        input: ByteArray,
    ): ByteArray = Gen2FrameCipher.decryptNfcBlocks(sessionKey, sessionNonce, firstBlock, input)

    /** Decrypts a 46-byte BLE frame — see [Gen2FrameCipher.decryptBleFrame]. */
    fun decryptBleFrame(sessionKey: ByteArray, streamPrefix: ByteArray, frame: ByteArray): ByteArray? =
        Gen2FrameCipher.decryptBleFrame(sessionKey, streamPrefix, frame)

    /** Libre CRC16 — see [LibreCrc16.crc16]. */
    fun crc16(data: ByteArray, size: Int = data.size): Int = LibreCrc16.crc16(data, size)
}
