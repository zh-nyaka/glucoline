package org.universalcgm.drivers.libre2

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

class NfcCommandPolicyTest {
    @Test
    fun onlyExactPatchInfoCommandIsAllowed() {
        assertEquals(NfcCommandPolicy.Decision.Allowed, NfcCommandPolicy.check(bytes(0x02, 0xA1, 0x07)))
        // Same opcode with other flags, manufacturer, or any trailing byte is refused.
        listOf(
            bytes(0x22, 0xA1, 0x07),
            bytes(0x02, 0xA1, 0x7A),
            bytes(0x02, 0xA1, 0x07, 0x00),
            bytes(0x02, 0xA1),
            bytes(),
        ).forEach { assertIs<NfcCommandPolicy.Decision.Denied>(NfcCommandPolicy.check(it), it.joinToString()) }
    }

    @Test
    fun everyKnownDangerousCommandIsDeniedWithReason() {
        val expected = mapOf(
            bytes(0x02, 0xA1, 0x07, 0x1E, 0, 0, 0, 42, 1, 2, 3, 4) to "enable_streaming",
            bytes(0x02, 0xA1, 0x07, 0x1B) to "activate_libre2",
            bytes(0x02, 0xA1, 0x07, 0x1A) to "unlock_fram",
            bytes(0x02, 0xA1, 0x07, 0x1D) to "disable_bluetooth",
            bytes(0x02, 0xA1, 0x07, 0x1F) to "authenticate",
            bytes(0x02, 0xA1, 0x07, 0x1C) to "unknown_a1_1c",
            bytes(0x02, 0xA1, 0x07, 0x10) to "unknown_a1_10",
            bytes(0x02, 0xA0, 0x07, 0xC2, 0xAD, 0x75, 0x21) to "activate",
            bytes(0x02, 0xA4, 0x07) to "vendor_unlock",
            bytes(0x02, 0xE0, 0x07) to "reset",
            bytes(0x02, 0xE1, 0x07) to "vendor_e1",
            bytes(0x02, 0xE2, 0x07) to "vendor_e2",
            bytes(0x02, 0xB1, 0x07, 0, 0) to "vendor_write_block",
            bytes(0x02, 0xB4, 0x07, 0, 0) to "vendor_write_blocks",
            bytes(0x02, 0x21, 0x00, 1, 2, 3, 4, 5, 6, 7, 8) to "iso_write_block",
            bytes(0x02, 0x24, 0x00, 0x01) to "iso_write_multiple",
            bytes(0x02, 0x22, 0x00) to "iso_lock_block",
            bytes(0x02, 0x29, 0x00) to "iso_write_dsfid",
        )
        for ((cmd, reason) in expected) {
            assertEquals(NfcCommandPolicy.Decision.Denied(reason), NfcCommandPolicy.check(cmd), reason)
        }
        // Even plain reads are not allowlisted in stage A.
        assertEquals(NfcCommandPolicy.Decision.Denied("not_allowlisted"), NfcCommandPolicy.check(bytes(0x02, 0x23, 0x00, 0x02)))
    }

    @Test
    fun guardedTransportNeverForwardsDeniedCommands() {
        val sent = mutableListOf<ByteArray>()
        val guarded = GuardedNfcTransport(raw = { sent += it; bytes(0x00, 0x2B, 0x0A, 0x39, 0x08, 0x11, 0x22) })
        assertFailsWith<NfcCommandDeniedException> { guarded.send(bytes(0x02, 0xA1, 0x07, 0x1E)) }
        assertFailsWith<NfcCommandDeniedException> { guarded.send(bytes(0x02, 0xA0, 0x07)) }
        assertTrue(sent.isEmpty())
        guarded.send(NfcCommandPolicy.READ_PATCH_INFO.toByteArray())
        assertEquals(1, sent.size)
        assertContentEquals(bytes(0x02, 0xA1, 0x07), sent.single())
    }
}

class Gen2CommandPolicyTest {
    private val enable = bytes(0x02, 0xA1, 0x07, 0x1E) + ByteArray(15) { (it + 1).toByte() }

    @Test
    fun gen2ShapesAreDeniedInStandardMode() {
        assertIs<NfcCommandPolicy.Decision.Denied>(NfcCommandPolicy.check(bytes(0x02, 0xA1, 0x07, 0x22)))
        assertIs<NfcCommandPolicy.Decision.Denied>(NfcCommandPolicy.check(bytes(0x02, 0xA1, 0x07, 0x20)))
        assertIs<NfcCommandPolicy.Decision.Denied>(NfcCommandPolicy.check(enable))
        assertEquals(
            NfcCommandPolicy.Decision.Denied("enable_streaming"),
            NfcCommandPolicy.check(enable),
        )
    }

    @Test
    fun gen2ShapesAreAllowedOnlyWithExactBytesInResearchMode() {
        assertEquals(NfcCommandPolicy.Decision.Allowed, NfcCommandPolicy.check(bytes(0x02, 0xA1, 0x07, 0x22), true))
        assertEquals(NfcCommandPolicy.Decision.Allowed, NfcCommandPolicy.check(bytes(0x02, 0xA1, 0x07, 0x20), true))
        assertEquals(NfcCommandPolicy.Decision.Allowed, NfcCommandPolicy.check(bytes(0x02, 0xA1, 0x07, 0x21, 0x00, 0x02), true))
        assertEquals(NfcCommandPolicy.Decision.Allowed, NfcCommandPolicy.check(enable, true))
        // The authenticated FRAM read (instant NFC glucose scan): same shape, command 0x1F.
        val framAuth = bytes(0x02, 0xA1, 0x07, 0x1F) + ByteArray(15) { (it + 2).toByte() }
        assertEquals(NfcCommandPolicy.Decision.Allowed, NfcCommandPolicy.check(framAuth, true))

        // Wrong length, flags, manufacturer or command byte → still denied.
        listOf(
            bytes(0x02, 0xA1, 0x07, 0x22, 0x00), // root slot with trailing byte
            bytes(0x02, 0xA1, 0x07, 0x1E) + ByteArray(14), // enable too short
            bytes(0x02, 0xA1, 0x07, 0x1E) + ByteArray(16), // enable too long
            bytes(0x22, 0xA1, 0x07, 0x20), // wrong flags
            bytes(0x02, 0xA1, 0x7A, 0x20), // wrong manufacturer
            bytes(0x02, 0xA1, 0x07, 0x21, 0x00), // read blocks wrong length
            bytes(0x02, 0xA1, 0x07, 0x1D), // disable bluetooth is never allowed
            bytes(0x02, 0xA1, 0x07, 0x1B), // activation is never allowed
        ).forEach {
            assertIs<NfcCommandPolicy.Decision.Denied>(NfcCommandPolicy.check(it, true), it.joinToString())
        }
    }

    @Test
    fun guardedTransportForwardsGen2OnlyWhenOptedIn() {
        val sent = mutableListOf<ByteArray>()
        val strict = GuardedNfcTransport(raw = { sent += it; bytes(0x00) })
        assertFailsWith<NfcCommandDeniedException> { strict.send(enable) }
        assertTrue(sent.isEmpty())

        val research = GuardedNfcTransport(raw = { sent += it; bytes(0x00) }, gen2ResearchEnabled = true)
        research.send(enable)
        assertEquals(1, sent.size)
        assertContentEquals(enable, sent.single())
    }
}

class PatchInfoTest {
    private fun parse(vararg v: Int) = PatchInfoResult.parse(bytes(*v))

    @Test
    fun russianLibre2IsGen2() {
        val r = parse(0x00, 0x2B, 0x0A, 0x39, 0x08, 0x11, 0x22)
        assertIs<PatchInfoResult.Ok>(r)
        with(r.info) {
            assertEquals(SensorFamily.LIBRE_2, family)
            assertEquals(9, generation)
            assertEquals(2, securityGeneration)
            assertEquals(SensorRegion.REST_OF_WORLD, region)
            assertEquals("2B 0A 39 08", productCodeHex)
            assertEquals("11 22", unitBytesHex)
            assertEquals("Libre 2 RU", knownProduct)
        }
    }

    @Test
    fun euLibre2IsGen1() {
        val r = parse(0x00, 0x7F, 0x0E, 0x30, 0x01, 0x00, 0x00) as PatchInfoResult.Ok
        assertEquals(SensorFamily.LIBRE_2, r.info.family)
        assertEquals(1, r.info.securityGeneration)
        assertEquals(SensorRegion.EUROPE, r.info.region)
        assertEquals("Libre 2 EU", r.info.knownProduct)
    }

    @Test
    fun libre2PlusEuAndUnknownCodes() {
        val plus = parse(0x00, 0xC6, 0x09, 0x31, 0x01, 0, 0) as PatchInfoResult.Ok
        assertEquals(1, plus.info.securityGeneration)
        val unknown = parse(0x00, 0x99, 0x09, 0x3B, 0x08, 0, 0) as PatchInfoResult.Ok
        assertEquals(2, unknown.info.securityGeneration)
        assertNull(unknown.info.knownProduct)
        val libre1 = parse(0x00, 0xDF, 0x00, 0x00, 0x01, 0, 0) as PatchInfoResult.Ok
        assertEquals(SensorFamily.LIBRE_1, libre1.info.family)
        assertEquals(0, libre1.info.securityGeneration)
    }

    @Test
    fun errorsAndOddLengthsAreNotDecoded() {
        assertEquals(PatchInfoResult.Unexpected(2, errorFlag = true), parse(0x01, 0x0F))
        assertEquals(PatchInfoResult.Unexpected(0, errorFlag = false), parse())
        assertEquals(PatchInfoResult.Unexpected(4, errorFlag = false), parse(0x00, 1, 2, 3))
        // Libre 3 style reply (A5 00 …) is not misread as a Libre 2 patch info.
        assertIs<PatchInfoResult.Unexpected>(PatchInfoResult.parse(ByteArray(27).also { it[0] = 0xA5.toByte() }))
    }

    @Test
    fun machineCarriesPatchInfoIntoDetectedState() {
        val snap = TagClassifier.snapshot(
            listOf("android.nfc.tech.NfcV"),
            bytes(1, 2, 3, 4, 5, 0, 0x07, 0xE0),
            null,
            org.universalcgm.core.model.Pseudonymizer { ByteArray(32) },
        )
        val info = parse(0x00, 0x2B, 0x0A, 0x39, 0x08, 0, 0)
        val t = java.time.Instant.EPOCH
        val s = NfcDiscoveryMachine.reduce(NfcDiscoveryState.Waiting(t), NfcEvent.TagFound(snap, t, info))
        assertEquals(info, (s as NfcDiscoveryState.Detected).patchInfo)
    }
}
