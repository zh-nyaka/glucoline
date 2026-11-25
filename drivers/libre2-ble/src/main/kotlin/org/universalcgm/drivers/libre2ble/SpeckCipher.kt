package org.universalcgm.drivers.libre2ble

/**
 * Speck block cipher (128-bit key, 64-bit block, 27 rounds) as used by the FreeStyle Libre 2
 * "security generation 2" protocol.
 *
 * Algorithmic port of Juggluco `cpp/libre2_imp/gen2/protocol.c` (rev 81f5968, GPL-3.0);
 * see docs/PROTOCOL_RESEARCH.md, "Provenance log". The block layout (little-endian words,
 * `left` from input+4, `right` from input+0) and the key schedule follow that source exactly;
 * correctness is pinned by the published self-test vector in [SpeckCipherTest].
 */
internal object SpeckCipher {
    const val ROUNDS = 27
    const val KEY_BYTES = 16
    const val BLOCK_BYTES = 8

    fun expandKey(key: ByteArray): IntArray {
        require(key.size == KEY_BYTES) { "Speck key must be 16 bytes" }
        var current = load32(key, 0)
        var oldest = load32(key, 4)
        var middle = load32(key, 8)
        var newest = load32(key, 12)
        val roundKeys = IntArray(ROUNDS)
        for (round in 0 until ROUNDS) {
            roundKeys[round] = current
            val next = (rotateRight(oldest, 8) + current) xor round
            current = rotateLeft(current, 3) xor next
            oldest = middle
            middle = newest
            newest = next
        }
        return roundKeys
    }

    fun encryptBlock(roundKeys: IntArray, input: ByteArray, output: ByteArray) {
        var left = load32(input, 4)
        var right = load32(input, 0)
        for (round in 0 until ROUNDS) {
            left = (rotateRight(left, 8) + right) xor roundKeys[round]
            right = rotateLeft(right, 3) xor left
        }
        store32(output, 0, right)
        store32(output, 4, left)
    }

    /**
     * CTR-mode keystream XOR. The counter wraps within byte zero without carry, matching the
     * sensor's implementation: only `nonce[0]` increments.
     */
    fun cryptCtr(key: ByteArray, nonce: ByteArray, input: ByteArray): ByteArray {
        val roundKeys = expandKey(key)
        val n = nonce.copyOf()
        val output = ByteArray(input.size)
        val keystream = ByteArray(BLOCK_BYTES)
        var offset = 0
        while (offset < input.size) {
            encryptBlock(roundKeys, n, keystream)
            val count = minOf(BLOCK_BYTES, input.size - offset)
            for (i in 0 until count) {
                output[offset + i] = (input[offset + i].toInt() xor keystream[i].toInt()).toByte()
            }
            n[0] = (n[0] + 1).toByte()
            offset += count
        }
        return output
    }

    private fun load32(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)

    private fun store32(b: ByteArray, off: Int, value: Int) {
        for (i in 0 until 4) {
            b[off + i] = (value ushr (8 * i)).toByte()
        }
    }

    private fun rotateRight(x: Int, bits: Int): Int = (x ushr bits) or (x shl (32 - bits))

    private fun rotateLeft(x: Int, bits: Int): Int = (x shl bits) or (x ushr (32 - bits))
}
