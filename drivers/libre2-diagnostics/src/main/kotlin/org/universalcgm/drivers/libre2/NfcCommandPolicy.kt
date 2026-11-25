package org.universalcgm.drivers.libre2

/**
 * The single gate every byte sent to a tag must pass. It is an **allowlist**: only the exact
 * byte sequences listed in [ALLOWED] (or, in research builds, the Stage B Gen2 shapes in
 * [GEN2_ALLOWED]) may be transmitted; everything else — activation, unlock, reset, writes,
 * locks, any other vendor command — is refused.
 *
 * Adding a command here requires a reviewed experiment plan (docs/PROTOCOL_RESEARCH.md).
 */
object NfcCommandPolicy {
    /**
     * `02 A1 07`: ISO 15693 custom command 0xA1 (flags 0x02 = high data rate, IC manufacturer
     * 0x07 = TI) with no parameters. Returns the 6-byte "patch info" (sensor type/region).
     * Official and community apps send it at the start of every scan; it is not known to
     * change sensor state (docs/PROTOCOL_RESEARCH.md, "Stage A").
     */
    val READ_PATCH_INFO: List<Byte> = listOf(0x02, 0xA1.toByte(), 0x07)

    private val ALLOWED: Set<List<Byte>> = setOf(READ_PATCH_INFO)

    /**
     * Stage B (research builds only, docs/PROTOCOL_RESEARCH.md): the Gen2 authenticated
     * session. Five shapes, byte-exact:
     * - `02 A1 07 22` — read the authentication root slot;
     * - `02 A1 07 20` — read the 25-byte challenge;
     * - `02 A1 07 21 b c` — read FRAM blocks b..b+c (c ≤ 2);
     * - `02 A1 07 1E + 15 encrypted bytes` — the authenticated "enable streaming" command;
     * - `02 A1 07 1F + 15 encrypted bytes` — the authenticated FRAM-read command (the
     *   instant NFC glucose scan; reads memory, not known to change sensor state).
     *
     * The enable command re-targets the sensor's BLE link to this phone; after it succeeds,
     * LibreLink alarms stop working for that sensor. It must only ever be sent to a spare,
     * deliberately sacrificed sensor, after an explicit user action.
     */
    private const val GEN2_READ_ROOT_SLOT: Int = 0x22
    private const val GEN2_READ_CHALLENGE: Int = 0x20
    private const val GEN2_READ_BLOCKS: Int = 0x21
    private const val GEN2_ENABLE_STREAMING: Int = 0x1E
    private const val GEN2_AUTHENTICATE_FRAM_READ: Int = 0x1F
    private const val GEN2_MANUFACTURER: Int = 0x07

    /**
     * Known state-changing or unknown commands, kept only to make the refusal reason explicit in
     * logs and tests. The policy does not depend on this list: anything not allowlisted is denied.
     * Sources: docs/PROTOCOL_RESEARCH.md, "Command blocklist".
     */
    private val KNOWN_DANGEROUS_OPCODES: Map<Int, String> = mapOf(
        0x21 to "iso_write_block",
        0x22 to "iso_lock_block",
        0x24 to "iso_write_multiple",
        0x27 to "iso_write_afi",
        0x28 to "iso_lock_afi",
        0x29 to "iso_write_dsfid",
        0x2A to "iso_lock_dsfid",
        0xA0 to "activate",
        0xA2 to "vendor_lock",
        0xA3 to "vendor_read_raw",
        0xA4 to "vendor_unlock",
        0xA8 to "switch_receiver",
        0xA9 to "event_log",
        0xB1 to "vendor_write_block",
        0xB2 to "vendor_lock_block",
        0xB4 to "vendor_write_blocks",
        0xE0 to "reset",
        0xE1 to "vendor_e1",
        0xE2 to "vendor_e2",
    )

    private val KNOWN_DANGEROUS_A1_SUBCOMMANDS: Map<Int, String> = mapOf(
        0x10 to "unknown_a1_10",
        0x1A to "unlock_fram",
        0x1B to "activate_libre2",
        0x1C to "unknown_a1_1c",
        0x1D to "disable_bluetooth",
        0x1E to "enable_streaming",
        0x1F to "authenticate",
    )

    sealed interface Decision {
        data object Allowed : Decision
        data class Denied(val reason: String) : Decision
    }

    fun check(command: ByteArray): Decision = check(command, gen2ResearchEnabled = false)

    /**
     * @param gen2ResearchEnabled must only be true in the research flavor, after the user
     * explicitly armed a Stage B session (enable BLE streaming on a spare sensor).
     */
    fun check(command: ByteArray, gen2ResearchEnabled: Boolean): Decision {
        if (command.toList() in ALLOWED) return Decision.Allowed
        if (gen2ResearchEnabled && isGen2Allowed(command)) return Decision.Allowed
        val opcode = command.getOrNull(1)?.toInt()?.and(0xFF)
            ?: return Decision.Denied("malformed")
        if (opcode == 0xA1) {
            val sub = command.getOrNull(3)?.toInt()?.and(0xFF)
            return Decision.Denied(sub?.let { KNOWN_DANGEROUS_A1_SUBCOMMANDS[it] } ?: "a1_not_allowlisted")
        }
        return Decision.Denied(KNOWN_DANGEROUS_OPCODES[opcode] ?: "not_allowlisted")
    }

    private fun isGen2Allowed(command: ByteArray): Boolean {
        if (command.size < 4) return false
        if (command[0].toInt() and 0xFF != 0x02) return false
        if (command[1].toInt() and 0xFF != 0xA1) return false
        if (command[2].toInt() and 0xFF != GEN2_MANUFACTURER) return false
        return when (command[3].toInt() and 0xFF) {
            GEN2_READ_ROOT_SLOT, GEN2_READ_CHALLENGE -> command.size == 4
            GEN2_READ_BLOCKS -> command.size == 6
            GEN2_ENABLE_STREAMING, GEN2_AUTHENTICATE_FRAM_READ -> command.size == 19
            else -> false
        }
    }
}

class NfcCommandDeniedException(val reason: String) : SecurityException("NFC command denied: $reason")

/** Raw transport. Implementations must only be reachable through [GuardedNfcTransport]. */
fun interface NfcTransport {
    fun transceive(command: ByteArray): ByteArray
}

/**
 * Wraps a transport so that nothing outside [NfcCommandPolicy] can be transmitted. The Gen2
 * research shapes stay denied unless the caller explicitly opts in for a Stage B session.
 */
class GuardedNfcTransport(private val raw: NfcTransport, private val gen2ResearchEnabled: Boolean = false) {
    fun send(command: ByteArray): ByteArray =
        when (val d = NfcCommandPolicy.check(command, gen2ResearchEnabled)) {
            NfcCommandPolicy.Decision.Allowed -> raw.transceive(command.copyOf())
            is NfcCommandPolicy.Decision.Denied -> throw NfcCommandDeniedException(d.reason)
        }
}
