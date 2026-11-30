package org.universalcgm.drivers.libre2ble

/**
 * Gen2 stream ciphers: nonce construction (auth and data, NFC vs BLE flavour) and the
 * CTR-mode decryption of NFC FRAM blocks and 46-byte BLE frames. Port of Juggluco
 * `cpp/libre2_imp/gen2/protocol.c` (rev 81f5968, GPL-3.0).
 */
internal object Gen2FrameCipher {
    /** Auth nonce: salt + transport bit + counter advanced by [step] (0=request, 1=response). */
    fun makeAuthNonce(exchange: Gen2Crypto.Exchange, transport: Gen2Crypto.Transport, step: Int): ByteArray {
        val nonce = ByteArray(Gen2Crypto.BLOCK_BYTES)
        nonce[1] = exchange.salt[0]
        nonce[2] = exchange.salt[1]
        val s2 = exchange.salt[2].toInt() and 0x7F
        nonce[3] = (s2 or (if (transport == Gen2Crypto.Transport.BLE) 0x80 else 0)).toByte()
        val counter = (exchange.counter[0].toInt() and 0xFF) or
            ((exchange.counter[1].toInt() and 0xFF) shl 8) or
            ((exchange.counter[2].toInt() and 0xFF) shl 16) or
            ((exchange.counter[3].toInt() and 0xFF) shl 24)
        val word = counter + step
        for (i in 0 until 4) {
            nonce[4 + i] = (word ushr (8 * i)).toByte()
        }
        return nonce
    }

    /** Session nonce for NFC FRAM block reads (NFC epoch) or the BLE stream (bit 7 set). */
    fun makeDataNonce(exchange: Gen2Crypto.Exchange, transport: Gen2Crypto.Transport): ByteArray {
        val nonce = ByteArray(Gen2Crypto.BLOCK_BYTES)
        System.arraycopy(exchange.streamPrefix, 0, nonce, 2, 4)
        if (transport == Gen2Crypto.Transport.NFC) {
            nonce[5] = (nonce[5].toInt() and 0x7F).toByte()
            System.arraycopy(exchange.nfcEpoch, 0, nonce, 6, 2)
        } else {
            nonce[5] = (nonce[5].toInt() or 0x80).toByte()
        }
        return nonce
    }

    /** Decrypts [blockCount] consecutive 8-byte FRAM blocks starting at [firstBlock]. */
    fun decryptNfcBlocks(
        sessionKey: ByteArray,
        sessionNonce: ByteArray,
        firstBlock: Int,
        input: ByteArray,
    ): ByteArray {
        val roundKeys = SpeckCipher.expandKey(sessionKey)
        val nonce = sessionNonce.copyOf()
        val output = ByteArray(input.size)
        val keystream = ByteArray(Gen2Crypto.BLOCK_BYTES)
        var block = 0
        while (block * Gen2Crypto.BLOCK_BYTES < input.size) {
            nonce[1] = (firstBlock + block).toByte()
            SpeckCipher.encryptBlock(roundKeys, nonce, keystream)
            for (i in 0 until Gen2Crypto.BLOCK_BYTES) {
                val off = block * Gen2Crypto.BLOCK_BYTES + i
                if (off < input.size) output[off] = ((input[off].toInt() xor keystream[i].toInt()).toByte())
            }
            block++
        }
        return output
    }

    /**
     * Decrypts a 46-byte BLE frame. Bytes 0–1 (the sequence number) stay in the clear; the
     * remaining 44 bytes are CTR-encrypted. Returns the full 46-byte plaintext frame
     * (sequence number first), or null for short input.
     */
    fun decryptBleFrame(sessionKey: ByteArray, streamPrefix: ByteArray, frame: ByteArray): ByteArray? {
        if (frame.size < Gen2Crypto.BLE_FRAME_BYTES) return null
        val nonce = ByteArray(Gen2Crypto.BLOCK_BYTES)
        System.arraycopy(streamPrefix, 0, nonce, 2, 4)
        nonce[5] = (nonce[5].toInt() or 0x80).toByte()
        nonce[6] = frame[0]
        nonce[7] = frame[1]
        val decrypted = SpeckCipher.cryptCtr(sessionKey, nonce, frame.copyOfRange(2, frame.size))
        return frame.copyOf(2) + decrypted
    }
}
