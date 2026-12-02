package org.universalcgm.drivers.libre2abbott

/**
 * One Abbott algorithm result: the factory-calibrated glucose estimate for a
 * BLE stream packet or an NFC scan, plus the opaque state the algorithm needs
 * on the next call.
 *
 * [glucoseMgDl] is 0 and [quality] is -1 for a "state-only" result: the packet
 * advanced the algorithm state (warm-up, duplicate minute) but produced no
 * reading to display.
 *
 * [newState] must be persisted and passed to the next call for the same
 * sensor; it is null only when the algorithm kept the previous state.
 */
class AbbottBridgeResult(
    /** Factory-calibrated glucose, mg/dL. 0 when no reading was produced. */
    val glucoseMgDl: Int,
    /** 0 = good (Abbott's dataQuality); -1 = "state-only" wrapper. */
    val quality: Int,
    /** Abbott's minute id of the reading (ids divisible by 15 are history slots). */
    val minuteId: Int,
    /** Trend arrow 0..5: 0 not determined, 1 falling fast … 5 rising fast. */
    val trend: Int,
    /** Rate of change in mg/dL/min (NaN when not determined). */
    val rateMgDlPerMin: Double,
    val alarm: Int,
    val esaMinutesToWait: Int,
    val lsaDetected: Boolean,
    /** History ids (minutes) parallel to [historyMgDl]. */
    val historyMinutes: IntArray,
    val historyMgDl: IntArray,
    val historyQuality: IntArray,
    val newState: ByteArray?,
) {
    /** True when this result carries a displayable reading. */
    val hasReading: Boolean get() = glucoseMgDl != 0 && quality == 0
}
