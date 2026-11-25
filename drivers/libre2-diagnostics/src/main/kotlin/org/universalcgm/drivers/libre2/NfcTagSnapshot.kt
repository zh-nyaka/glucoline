package org.universalcgm.drivers.libre2

import org.universalcgm.core.model.Pseudonymizer
import org.universalcgm.core.model.TagCompatibility

/**
 * Sanitised, I/O-free view of a discovered tag. Built only from data the Android NFC stack
 * already collected during anticollision; the raw UID is reduced to its length, its
 * manufacturer byte and a per-install pseudonym, then discarded.
 */
data class NfcTagSnapshot(
    /** Simple class names, e.g. "NfcV", "NfcA", "IsoDep". */
    val techs: List<String>,
    val idLength: Int,
    /** True if the UID has the ISO 15693 layout (8 bytes, 0xE0 prefix). */
    val iso15693Uid: Boolean,
    /** IC manufacturer code from an ISO 15693 UID (ISO/IEC 7816-6), if present. */
    val manufacturerCode: Int?,
    val dsfId: Int?,
    val pseudonym: String,
)

object TagClassifier {
    /** Texas Instruments — the IC manufacturer code seen in FreeStyle Libre family UIDs. */
    const val MANUFACTURER_TI = 0x07

    private const val ISO15693_UID_PREFIX = 0xE0

    fun snapshot(techClassNames: List<String>, id: ByteArray, dsfId: Int?, pseudonymizer: Pseudonymizer): NfcTagSnapshot {
        val simple = techClassNames.map { it.substringAfterLast('.') }.sorted()
        // Android reports NfcV UIDs least-significant byte first; accept either order.
        val manufacturer = when {
            id.size != 8 -> null
            id[7].toInt() and 0xFF == ISO15693_UID_PREFIX -> id[6].toInt() and 0xFF
            id[0].toInt() and 0xFF == ISO15693_UID_PREFIX -> id[1].toInt() and 0xFF
            else -> null
        }
        return NfcTagSnapshot(
            techs = simple,
            idLength = id.size,
            iso15693Uid = manufacturer != null,
            manufacturerCode = manufacturer,
            dsfId = dsfId,
            pseudonym = pseudonymizer.pseudonym("nfc", id),
        )
    }

    /**
     * Passive classification. "Libre-like" only means "ISO 15693 tag made by TI"; it is not
     * proof of a Libre 2 sensor, its region or its firmware.
     */
    fun classify(s: NfcTagSnapshot): TagCompatibility = when {
        "NfcV" !in s.techs -> TagCompatibility.NOT_ISO15693
        s.iso15693Uid && s.manufacturerCode == MANUFACTURER_TI -> TagCompatibility.ISO15693_LIBRE_LIKE
        else -> TagCompatibility.ISO15693_OTHER
    }
}
