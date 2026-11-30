package org.universalcgm.drivers.libre2ble

/**
 * Gen2 key derivation: the NIST SP 800-108-style CMAC KDF the sensor uses.
 *  - sensor key = KDF(sensor root, sensor label, UID without its two trailing bytes);
 *  - session key = KDF(session root, session label, the 16-byte context of the auth response).
 *
 * The KDF produces two 8-byte output blocks: counter, 17-byte label (with terminator),
 * context, {128, 0} length, padded with 0x80, finalised with the doubled CMAC subkey.
 * Port of Juggluco `cpp/libre2_imp/gen2/protocol.c` (rev 81f5968, GPL-3.0).
 */
internal object Gen2KeyDerivation {
    /** Sensor key for [rootSlot]/[uid], or null for a bad slot or a too-short UID. */
    fun deriveSensorKey(rootSlot: Int, uid: ByteArray): ByteArray? {
        if (uid.size < 3) return null
        if (rootSlot < Gen2RootKeys.SLOT_MIN || rootSlot > Gen2RootKeys.SLOT_MAX) return null
        return deriveKey(
            Gen2RootKeys.SENSOR_ROOTS[rootSlot - 1],
            Gen2RootKeys.SENSOR_LABEL,
            uid.copyOf(uid.size - 2),
        )
    }

    /** Session key from the 16-byte decrypted context of the authentication response. */
    fun deriveSessionKey(rootSlot: Int, context16: ByteArray): ByteArray {
        require(rootSlot in Gen2RootKeys.SLOT_MIN..Gen2RootKeys.SLOT_MAX) { "root slot out of range" }
        require(context16.size == 16) { "session context must be 16 bytes" }
        return deriveKey(Gen2RootKeys.SESSION_ROOTS[rootSlot - 1], Gen2RootKeys.SESSION_LABEL, context16)
    }

    private fun deriveKey(root: ByteArray, label: ByteArray, context: ByteArray): ByteArray {
        val roundKeys = SpeckCipher.expandKey(root)
        val zeroBlock = ByteArray(Gen2Crypto.BLOCK_BYTES)
        val subkey = zeroBlock.copyOf().also { SpeckCipher.encryptBlock(roundKeys, it, it) }
        doubleInPlace(subkey)
        if ((1 + label.size + context.size + 2) % Gen2Crypto.BLOCK_BYTES != 0) {
            doubleInPlace(subkey)
        }

        val output = ByteArray(Gen2Crypto.KEY_BYTES)
        for (counter in 1..2) {
            val block = ByteArray(Gen2Crypto.BLOCK_BYTES)
            var used = 0
            fun feed(byte: Int) {
                if (used == Gen2Crypto.BLOCK_BYTES) {
                    SpeckCipher.encryptBlock(roundKeys, block, block)
                    used = 0
                }
                block[used] = (block[used].toInt() xor byte).toByte()
                used++
            }
            feed(counter)
            for (b in label) feed(b.toInt() and 0xFF)
            for (b in context) feed(b.toInt() and 0xFF)
            feed(128)
            feed(0)
            if (used < Gen2Crypto.BLOCK_BYTES) {
                block[used] = (block[used].toInt() xor 0x80).toByte()
            }
            for (i in 0 until Gen2Crypto.BLOCK_BYTES) {
                block[i] = ((block[i].toInt() xor subkey[i].toInt()).toByte())
            }
            SpeckCipher.encryptBlock(roundKeys, block, block)
            System.arraycopy(block, 0, output, Gen2Crypto.BLOCK_BYTES * (counter - 1), Gen2Crypto.BLOCK_BYTES)
        }
        return output
    }

    /** Doubling in GF(2^8) with reduction constant 0x1B, as in CMAC subkey generation. */
    private fun doubleInPlace(block: ByteArray) {
        val carry = (block[0].toInt() and 0x80) != 0
        for (i in 0 until 7) {
            block[i] = (((block[i].toInt() and 0xFF) shl 1) or ((block[i + 1].toInt() and 0xFF) ushr 7)).toByte()
        }
        // XOR (not OR): (x << 1) and 0x1B can share bits beyond bit 0.
        block[7] = (((block[7].toInt() and 0xFF) shl 1) xor (if (carry) 0x1B else 0)).toByte()
    }
}
