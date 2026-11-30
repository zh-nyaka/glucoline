package org.universalcgm.drivers.libre2ble

/**
 * Emits stream phase events with deduplication: a phase change OR a detail change OR any
 * FAILED event is emitted; identical repeats are not (owner's diagnostic reports would drown
 * in per-minute repeats otherwise). The detail matters — "scan" → "scan_found_match" → … is
 * exactly WHY a connection went where it went.
 */
internal class StreamPhaseReporter(
    private val emitEvent: (Libre2StreamEvent) -> Unit,
) {
    private var lastPhase: Libre2StreamEvent.Phase? = null
    private var lastDetail: String? = null

    fun phase(p: Libre2StreamEvent.Phase, detail: String? = null) {
        if (p != lastPhase || p == Libre2StreamEvent.Phase.FAILED || detail != lastDetail) {
            lastPhase = p
            lastDetail = detail
            emitEvent(Libre2StreamEvent.State(p, detail))
        }
    }

    /** Pass-through for events that must ALWAYS be emitted (frames, bad_frame counters). */
    fun emit(event: Libre2StreamEvent) {
        emitEvent(event)
    }
}
