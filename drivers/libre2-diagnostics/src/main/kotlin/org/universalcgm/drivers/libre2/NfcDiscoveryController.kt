package org.universalcgm.drivers.libre2

import kotlinx.coroutines.flow.StateFlow

/** User-initiated, one-shot passive NFC tag discovery. */
interface NfcDiscoveryController {
    val state: StateFlow<NfcDiscoveryState>

    /** True only in research builds: [arm] may then read the sensor's patch info. */
    val patchInfoSupported: Boolean

    /** True only in research builds with a Stage B hook installed (BLE enable possible). */
    val bleEnableSupported: Boolean

    /** True only in research builds with an NFC glucose read hook (instant scan). */
    val nfcGlucoseReadSupported: Boolean

    /**
     * Starts waiting for a single tap. No-op if NFC is missing or disabled. With
     * [readPatchInfo] (research builds only) the single allowlisted identification command is
     * sent to a TI ISO 15693 tag; nothing else is ever sent.
     *
     * With [enableBleStreaming] (research builds only, spare sensors only) the discovered
     * Libre-like tag is handed to the Stage B hook, which runs the Gen2 authenticated
     * enable-streaming exchange through the policy-guarded transport.
     *
     * With [readGlucose] (research builds only) the tag is handed to the NFC read hook, which
     * performs the authenticated FRAM read and produces an instant value.
     */
    fun arm(readPatchInfo: Boolean = false, enableBleStreaming: Boolean = false, readGlucose: Boolean = false)

    fun disarm()

    fun refreshAvailability()
}
