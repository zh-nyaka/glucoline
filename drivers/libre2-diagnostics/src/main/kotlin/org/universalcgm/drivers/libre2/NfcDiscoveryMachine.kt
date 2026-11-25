package org.universalcgm.drivers.libre2

import org.universalcgm.core.model.TagCompatibility
import java.time.Instant

sealed interface NfcDiscoveryState {
    data object NoHardware : NfcDiscoveryState
    data object Disabled : NfcDiscoveryState
    data object Idle : NfcDiscoveryState
    data class Waiting(val until: Instant) : NfcDiscoveryState
    data class Detected(
        val snapshot: NfcTagSnapshot,
        val compatibility: TagCompatibility,
        val at: Instant,
        /** Present only if the user asked for identification in a research build. */
        val patchInfo: PatchInfoResult? = null,
    ) : NfcDiscoveryState
    data object TimedOut : NfcDiscoveryState
    data class Failed(val kind: String) : NfcDiscoveryState
}

sealed interface NfcEvent {
    data class Availability(val hasHardware: Boolean, val enabled: Boolean) : NfcEvent
    data class Arm(val until: Instant) : NfcEvent
    data object Disarm : NfcEvent
    data class TagFound(val snapshot: NfcTagSnapshot, val at: Instant, val patchInfo: PatchInfoResult? = null) : NfcEvent
    data object Timeout : NfcEvent
    data class Failure(val kind: String) : NfcEvent
}

/**
 * Pure state machine for one-shot passive tag discovery. Reader mode is enabled only while
 * the state is [NfcDiscoveryState.Waiting]; any tag found ends the wait so the phone stops
 * intercepting taps (and the official app gets them again).
 */
object NfcDiscoveryMachine {
    fun reduce(state: NfcDiscoveryState, event: NfcEvent): NfcDiscoveryState = when (event) {
        is NfcEvent.Availability -> when {
            !event.hasHardware -> NfcDiscoveryState.NoHardware
            !event.enabled -> NfcDiscoveryState.Disabled
            state is NfcDiscoveryState.NoHardware || state is NfcDiscoveryState.Disabled -> NfcDiscoveryState.Idle
            else -> state
        }
        is NfcEvent.Arm -> when (state) {
            NfcDiscoveryState.NoHardware, NfcDiscoveryState.Disabled -> state
            else -> NfcDiscoveryState.Waiting(event.until)
        }
        NfcEvent.Disarm -> if (state is NfcDiscoveryState.Waiting) NfcDiscoveryState.Idle else state
        is NfcEvent.TagFound -> if (state is NfcDiscoveryState.Waiting) {
            NfcDiscoveryState.Detected(event.snapshot, TagClassifier.classify(event.snapshot), event.at, event.patchInfo)
        } else {
            state
        }
        NfcEvent.Timeout -> if (state is NfcDiscoveryState.Waiting) NfcDiscoveryState.TimedOut else state
        is NfcEvent.Failure -> if (state is NfcDiscoveryState.Waiting) NfcDiscoveryState.Failed(event.kind) else state
    }
}
