package org.universalcgm.drivers.libre2

/**
 * Decoded Libre "patch info" (reply to `02 A1 07`). Field meanings follow public community
 * documentation (DiaBLE, MIT; Juggluco, GPL-3.0) — see docs/PROTOCOL_RESEARCH.md for citations.
 * Nothing here is used to decrypt anything; it only identifies the sensor.
 */
data class PatchInfo(val bytes: List<Byte>) {
    init {
        require(bytes.size == 6) { "patch info is 6 bytes" }
    }

    private fun u(i: Int) = bytes[i].toInt() and 0xFF

    val typeByte: Int get() = u(0)
    val familyCode: Int get() = u(2) shr 4
    val generation: Int get() = u(2) and 0x0F
    val regionCode: Int get() = u(3)

    val family: SensorFamily
        get() = when (familyCode) {
            0 -> SensorFamily.LIBRE_1
            1 -> SensorFamily.LIBRE_PRO
            3 -> SensorFamily.LIBRE_2
            4 -> SensorFamily.LIBRE_3
            5 -> SensorFamily.LIBRE_X
            7 -> SensorFamily.LIBRE_SENSE
            9 -> SensorFamily.LINGO
            else -> SensorFamily.UNKNOWN
        }

    /**
     * 1 = classic Libre 2 cipher (publicly documented); 2 = authenticated "Gen2" protocol, whose
     * only open implementation relies on keys of unstated provenance. Null if not applicable.
     */
    val securityGeneration: Int?
        get() = when (family) {
            SensorFamily.LIBRE_2 -> if (generation < 9) 1 else 2
            SensorFamily.LIBRE_SENSE -> if (generation < 4) 1 else 2
            SensorFamily.LIBRE_1, SensorFamily.LIBRE_PRO -> 0
            else -> null
        }

    val region: SensorRegion
        get() = when (regionCode) {
            1 -> SensorRegion.EUROPE
            2 -> SensorRegion.USA
            4 -> SensorRegion.AUSTRALIA_CANADA
            8 -> SensorRegion.REST_OF_WORLD
            else -> SensorRegion.UNKNOWN
        }

    /** First four bytes as hex, e.g. "2B 0A 39 08" — identifies the product, not the unit. */
    val productCodeHex: String get() = bytes.take(4).joinToString(" ") { "%02X".format(it) }

    /** Bytes 4–5 vary per sensor and feed community decryption; treated as sensitive. */
    val unitBytesHex: String get() = bytes.drop(4).joinToString(" ") { "%02X".format(it) }

    /** A product label if this exact code was reported publicly, else null. */
    val knownProduct: String? get() = KNOWN[bytes.take(4).map { it.toInt() and 0xFF }]

    companion object {
        /** Codes reported in DiaBLE (Libre.swift, comments at lines 67–73, rev e6a909c). */
        private val KNOWN: Map<List<Int>, String> = mapOf(
            listOf(0xC6, 0x09, 0x31, 0x01) to "Libre 2+ EU",
            listOf(0x7F, 0x0E, 0x31, 0x01) to "Libre 2+ EU",
            listOf(0x7F, 0x0E, 0x30, 0x01) to "Libre 2 EU",
            listOf(0x2C, 0x0A, 0x3A, 0x02) to "Libre 2+ US",
            listOf(0x2B, 0x0A, 0x3A, 0x08) to "Libre 2+ LA",
            listOf(0x2B, 0x0A, 0x39, 0x08) to "Libre 2 RU",
        )
    }
}

enum class SensorFamily { LIBRE_1, LIBRE_PRO, LIBRE_2, LIBRE_3, LIBRE_X, LIBRE_SENSE, LINGO, UNKNOWN }

enum class SensorRegion { EUROPE, USA, AUSTRALIA_CANADA, REST_OF_WORLD, UNKNOWN }

sealed interface PatchInfoResult {
    data class Ok(val info: PatchInfo) : PatchInfoResult

    /** Tag answered with an ISO 15693 error flag or an unexpected length. */
    data class Unexpected(val length: Int, val errorFlag: Boolean) : PatchInfoResult

    /** The tag left the field or I/O failed. */
    data class Failed(val kind: String) : PatchInfoResult

    companion object {
        /** Android returns the ISO 15693 response flags byte first, then the payload. */
        fun parse(response: ByteArray): PatchInfoResult {
            if (response.isEmpty()) return Unexpected(0, errorFlag = false)
            val errorFlag = response[0].toInt() and 0x01 != 0
            if (errorFlag || response.size != 7) return Unexpected(response.size, errorFlag)
            return Ok(PatchInfo(response.drop(1)))
        }
    }
}
