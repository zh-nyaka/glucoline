package org.universalcgm.drivers.libre2ble

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Vectors were produced by an independent Python implementation of Juggluco's
 * `cpp/libre2_imp/gen2/protocol.c` (rev 81f5968) — see docs/PROTOCOL_RESEARCH.md. The Speck
 * self-test vector is published inside that C file itself, so these tests catch transcription
 * errors in the Kotlin port.
 */
class SpeckCipherTest {
    @Test
    fun `cipher self test matches Juggluco vector`() {
        val key = byteArrayOf(0, 1, 2, 3, 8, 9, 10, 11, 16, 17, 18, 19, 24, 25, 26, 27)
        val plain = byteArrayOf(0x2D, 0x43, 0x75, 0x74, 0x74, 0x65, 0x72, 0x3B) // "-Cutter;"
        val expected = byteArrayOf(0x8B.toByte(), 0x02, 0x4E, 0x45, 0x48, 0xA5.toByte(), 0x6F, 0x8C.toByte())

        val roundKeys = SpeckCipher.expandKey(key)
        val output = ByteArray(8)
        SpeckCipher.encryptBlock(roundKeys, plain, output)

        assertContentEquals(expected, output)
    }

    @Test
    fun `ctr counter wraps in byte zero`() {
        // 9 bytes forces one full block plus one byte, i.e. exactly one counter increment.
        val key = ByteArray(16) { it.toByte() }
        val nonce = byteArrayOf(0xFF.toByte(), 1, 2, 3, 4, 5, 6, 7)
        val input = ByteArray(9) { 0x00 }
        val out = SpeckCipher.cryptCtr(key, nonce, input)

        val roundKeys = SpeckCipher.expandKey(key)
        val ks0 = ByteArray(8).also { SpeckCipher.encryptBlock(roundKeys, nonce, it) }
        val nonce1 = nonce.copyOf().also { it[0] = (it[0] + 1).toByte() }
        val ks1 = ByteArray(8).also { SpeckCipher.encryptBlock(roundKeys, nonce1, it) }

        assertContentEquals(ks0 + byteArrayOf(ks1[0]), out)
    }

    @Test
    fun `expandKey requires 16 byte key`() {
        val error = runCatching { SpeckCipher.expandKey(ByteArray(15)) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
    }
}
