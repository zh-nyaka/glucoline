package org.universalcgm.drivers.libre2ble

/**
 * Root keys and KDF labels for the Libre 2 "security generation 2" protocol.
 *
 * PROVENANCE (docs/PROTOCOL_RESEARCH.md, "Provenance log"): the four 16-byte constants and the
 * two labels below appear in Juggluco `cpp/libre2_imp/gen2/protocol.c` (rev 81f5968, GPL-3.0).
 * Juggluco does not state where they come from; they are believed to be recovered from Abbott
 * software. Their legal status (trade secret / anti-circumvention) is unclear. The project owner
 * explicitly accepted that risk when choosing the direct-reading path ("как Juggluco"); this
 * module exists only in the *research* build flavor and is never shipped in the standard APK.
 *
 * Nothing here is copied from Abbott code; it is a re-implementation of publicly documented,
 * GPL-licensed community research.
 */
internal object Gen2RootKeys {
    /** `sensor_roots` in Juggluco protocol.c; index = root slot - 1. */
    val SENSOR_ROOTS: List<ByteArray> = listOf(
        byteArrayOf(
            0xA1.toByte(), 0xAA.toByte(), 0x73.toByte(), 0x8F.toByte(), 0x0C.toByte(), 0xF7.toByte(), 0x58.toByte(), 0x01.toByte(),
            0xA1.toByte(), 0x6D.toByte(), 0xD4.toByte(), 0xF7.toByte(), 0x90.toByte(), 0x6E.toByte(), 0x97.toByte(), 0x2A.toByte(),
        ),
        byteArrayOf(
            0x3C.toByte(), 0xE8.toByte(), 0xBD.toByte(), 0xBB.toByte(), 0x8C.toByte(), 0xB3.toByte(), 0x0A.toByte(), 0x48.toByte(),
            0xA7.toByte(), 0xD6.toByte(), 0x93.toByte(), 0xF7.toByte(), 0xB7.toByte(), 0x2E.toByte(), 0xEC.toByte(), 0x6C.toByte(),
        ),
    )

    /** `session_roots` in Juggluco protocol.c; index = root slot - 1. */
    val SESSION_ROOTS: List<ByteArray> = listOf(
        byteArrayOf(
            0xE8.toByte(), 0x2F.toByte(), 0x8F.toByte(), 0xC3.toByte(), 0x21.toByte(), 0x99.toByte(), 0x56.toByte(), 0x3C.toByte(),
            0xFD.toByte(), 0xA8.toByte(), 0x0C.toByte(), 0x7F.toByte(), 0x6C.toByte(), 0x2A.toByte(), 0x67.toByte(), 0x21.toByte(),
        ),
        byteArrayOf(
            0x4E.toByte(), 0x28.toByte(), 0x73.toByte(), 0xBD.toByte(), 0x16.toByte(), 0xC5.toByte(), 0x4A.toByte(), 0xDC.toByte(),
            0xE0.toByte(), 0x38.toByte(), 0xEA.toByte(), 0xD5.toByte(), 0xB2.toByte(), 0x5B.toByte(), 0x68.toByte(), 0xA3.toByte(),
        ),
    )

    /** 17 bytes including the terminating zero, which is the CMAC separator. */
    val SENSOR_LABEL: ByteArray = "ADC_*SpeckPatch#".toByteArray(Charsets.US_ASCII) + byteArrayOf(0)

    /** 17 bytes including the terminating zero. */
    val SESSION_LABEL: ByteArray = "ADC_*SpecKpatch#".toByteArray(Charsets.US_ASCII) + byteArrayOf(0)

    const val SLOT_MIN = 1
    const val SLOT_MAX = 2
}
