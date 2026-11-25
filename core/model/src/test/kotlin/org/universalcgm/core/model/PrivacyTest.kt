package org.universalcgm.core.model

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PrivacyTest {
    @Test
    fun pseudonymIsStableShortAndSaltDependent() {
        val id = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val a = Pseudonymizer { ByteArray(32) { 1 } }
        val b = Pseudonymizer { ByteArray(32) { 2 } }
        assertEquals(a.pseudonym("nfc", id), a.pseudonym("nfc", id))
        assertEquals(8, a.pseudonym("nfc", id).length)
        assertNotEquals(a.pseudonym("nfc", id), b.pseudonym("nfc", id))
        assertNotEquals(a.pseudonym("nfc", id), a.pseudonym("ble", id))
        assertTrue(a.pseudonym("nfc", id).none { it.isUpperCase() })
    }

    @Test
    fun redactionDropsOnlySensitiveKeys() {
        val e = DiagnosticEvent(
            at = Instant.EPOCH,
            category = DiagnosticCategory.NFC,
            severity = DiagnosticSeverity.INFO,
            code = "nfc.tag_detected",
            details = mapOf("tech" to "NfcV", "tag" to "ab12cd34"),
            sensitiveKeys = setOf("tag"),
        )
        assertEquals(mapOf("tech" to "NfcV", "tag" to DiagnosticEvent.REDACTED), e.redacted().details)
    }
}
