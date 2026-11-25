package org.universalcgm.core.model

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Turns hardware identifiers (NFC UID, BLE address) into short per-install pseudonyms with
 * HMAC-SHA256 and a random install-local salt. Raw identifiers are never stored or shown.
 * Rotating the salt makes all previous pseudonyms unlinkable.
 */
class Pseudonymizer(private val saltProvider: () -> ByteArray) {
    fun pseudonym(namespace: String, identifier: ByteArray): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(saltProvider(), "HmacSHA256"))
        mac.update(namespace.toByteArray())
        mac.update(0)
        val digest = mac.doFinal(identifier)
        return digest.take(4).joinToString("") { "%02x".format(it) }
    }
}
