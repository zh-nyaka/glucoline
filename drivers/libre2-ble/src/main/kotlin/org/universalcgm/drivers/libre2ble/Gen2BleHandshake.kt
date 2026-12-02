package org.universalcgm.drivers.libre2ble

import java.security.SecureRandom

/**
 * Pure logic of the Libre 2 Gen2 BLE login handshake; the Android GATT layer feeds bytes in
 * and writes the produced requests out.
 *
 * Message flow (Juggluco `Libre2GattCallback`, rev 81f5968, GPL-3.0):
 * 1. write `0x20` to the login characteristic ("read security challenge");
 * 2. login characteristic notifies 14 bytes — the challenge;
 * 3. this class answers with the 19-byte authenticated request, written to the same
 *    characteristic;
 * 4. the sensor notifies the 25-byte response in two fragments (7 bytes, then 18);
 * 5. [onResponseFragment] verifies it and derives the session key; only then may the data
 *    characteristic be subscribed.
 */
class Gen2BleHandshake(
    private val sensorKey: ByteArray,
    private val rootSlot: Int,
    /** The 12-byte provisioning record saved when streaming was enabled over NFC. */
    private val provisioning: ByteArray,
    private val random: SecureRandom = SecureRandom(),
) {
    enum class Phase { AWAIT_CHALLENGE, AWAIT_RESPONSE, AUTHENTICATED, FAILED }

    var phase: Phase = Phase.AWAIT_CHALLENGE
        private set

    /** Valid after [onResponseFragment] returns true. */
    var sessionKey: ByteArray? = null
        private set

    /** The one-byte request that starts the exchange. */
    fun startRequest(): ByteArray = byteArrayOf(CHALLENGE_REQUEST)

    /**
     * Consumes the 14-byte challenge and returns the 19-byte request to write, or null
     * (phase becomes FAILED) when the challenge is malformed.
     */
    fun onChallenge(challenge: ByteArray): ByteArray? {
        if (phase != Phase.AWAIT_CHALLENGE) return fail("wrong_phase")
        val hostRandom = ByteArray(Gen2Crypto.RANDOM_BYTES).also(random::nextBytes)
        val exchange = Gen2Crypto.newExchange()
        val request = Gen2Crypto.buildBleAuthRequest(
            exchange, sensorKey, LOGIN_COMMAND, provisioning, challenge, hostRandom,
        ) ?: return fail("build_request")
        this.exchange = exchange
        phase = Phase.AWAIT_RESPONSE
        responseBuffer.reset()
        return request
    }

    /**
     * Consumes one response fragment (7 then 18 bytes). Returns true when authentication
     * succeeded and [sessionKey] is available. Returns false when the response is merely
     * INCOMPLETE so far (check [phase] — it is [Phase.FAILED] only on a real failure, with
     * [failureReason] set; the caller must not treat an incomplete response as an error).
     */
    fun onResponseFragment(fragment: ByteArray): Boolean {
        if (phase != Phase.AWAIT_RESPONSE) return false
        val ok = responseBuffer.offer(fragment)
        if (!ok) {
            fail("response_length")
            return false
        }
        val response = responseBuffer.assembled ?: return false
        val result = Gen2Crypto.acceptAuthResponse(
            exchange!!, sensorKey, rootSlot, Gen2Crypto.Transport.BLE, response,
        )
        val key = result.getOrNull()
        if (key == null) {
            fail("auth_response")
            return false
        }
        sessionKey = key
        phase = Phase.AUTHENTICATED
        return true
    }

    /** The stream prefix from the provisioning record, needed for frame decryption. */
    fun streamPrefix(): ByteArray = provisioning.copyOfRange(0, 4)

    /** The decrypted (still unparsed) 46-byte packet, or null on crypto failure. */
    fun decryptPacket(frame46: ByteArray): ByteArray? {
        val key = sessionKey ?: return null
        return Gen2Crypto.decryptBleFrame(key, streamPrefix(), frame46)
    }

    /** Decrypts and parses; null when either step fails (the packet is not trusted). */
    fun decryptFrame(frame46: ByteArray): BleFrame? =
        decryptPacket(frame46)?.let(BleFrame::parse)

    private fun fail(reason: String): ByteArray? {
        phase = Phase.FAILED
        failureReason = reason
        return null
    }

    var failureReason: String? = null
        private set

    private var exchange: Gen2Crypto.Exchange? = null
    private val responseBuffer = ResponseBuffer()

    /** Assembles the 7 + 18 byte authentication response. */
    private class ResponseBuffer {
        private val buffer = ByteArray(Gen2Crypto.BLE_RESPONSE_BYTES)
        private var filled = 0

        fun reset() {
            filled = 0
        }

        fun offer(fragment: ByteArray): Boolean {
            if (filled + fragment.size > buffer.size) return false
            fragment.copyInto(buffer, filled)
            filled += fragment.size
            return true
        }

        val assembled: ByteArray?
            get() = if (filled == buffer.size) buffer.copyOf() else null
    }

    companion object {
        const val CHALLENGE_REQUEST: Byte = 0x20
        const val LOGIN_COMMAND = 0x1F
    }
}
