package org.universalcgm.drivers.libre2ble

/**
 * Result of an on-demand NFC glucose scan — the Juggluco-style instant reading
 * ("поднёс телефон — увидел значение").
 */
sealed interface NfcScanOutcome {
    /** The scan produced a value (provisional while the placeholder scale is in use). */
    data class Success(val valueMgDl: Double, val provisional: Boolean, val sensorMinute: Int) : NfcScanOutcome

    /** The scan failed at [stage] (tag lost, checksum, implausible estimate…). */
    data class Failed(val stage: String) : NfcScanOutcome
}
