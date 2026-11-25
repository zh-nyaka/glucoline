package org.universalcgm.drivers.libre2ble

import java.time.Duration
import java.time.Instant

/**
 * Threshold alarm engine for the research Libre 2 driver — "best effort", explicitly NOT a
 * medical alarm system (docs/KNOWN_LIMITATIONS.md):
 * - it only sees values that exist: **no calibration ⇒ no values ⇒ no alarms**;
 * - delivery depends on the process being alive and on the OS not silencing the channel
 *   (Do Not Disturb, OEM battery killers);
 * - the sensor itself streams once per minute: a fastest possible reaction is minutes, not
 *   seconds.
 *
 * State machine: `IN_RANGE ↔ LOW / HIGH`. Entering LOW/HIGH raises an alarm; staying there
 * re-raises it every [refireInterval]; returning in range for [reArmDelay] re-arms. Values
 * that are stale (older than [staleAfter]) or missing do not raise anything — data loss is
 * the service's "no data" notification, not a glucose alarm.
 */
class AlarmEngine(
    var lowThresholdMgDl: Double? = null,
    var highThresholdMgDl: Double? = null,
    private val refireInterval: Duration = Duration.ofMinutes(15),
    private val reArmDelay: Duration = Duration.ofMinutes(5),
) {
    enum class AlarmKind { LOW, HIGH }

    sealed interface AlarmEvent {
        data class Raised(val kind: AlarmKind, val valueMgDl: Double, val at: Instant) : AlarmEvent

        /** Repeated reminder while still out of range. */
        data class Refired(val kind: AlarmKind, val valueMgDl: Double, val at: Instant) : AlarmEvent

        /** Back in range long enough to re-arm. */
        data class ReArmed(val valueMgDl: Double, val at: Instant) : AlarmEvent
    }

    private enum class State { IN_RANGE, ARMED_LOW, ARMED_HIGH }

    private var state = State.IN_RANGE
    private var inRangeSince: Instant? = null
    private var lastAlarmAt: Instant? = null

    val enabled: Boolean get() = lowThresholdMgDl != null || highThresholdMgDl != null

    /** Feeds one calibrated value; returns the alarm event it produced, if any. */
    fun evaluate(valueMgDl: Double, at: Instant): AlarmEvent? {
        val low = lowThresholdMgDl
        val high = highThresholdMgDl
        if (low == null && high == null) return null

        val below = low != null && valueMgDl <= low
        val above = high != null && valueMgDl >= high
        if (!below && !above) {
            // In range (or thresholds disabled): eventually re-arm.
            val since = inRangeSince
            if (since == null) {
                inRangeSince = at
                return null
            }
            if (state != State.IN_RANGE && Duration.between(since, at) >= reArmDelay) {
                state = State.IN_RANGE
                lastAlarmAt = null
                return AlarmEvent.ReArmed(valueMgDl, at)
            }
            return null
        }

        inRangeSince = null
        val kind = if (below) AlarmKind.LOW else AlarmKind.HIGH
        if (below && above) return null // contradictory thresholds: refuse to guess

        when (state) {
            State.IN_RANGE, State.ARMED_HIGH -> if (kind == AlarmKind.LOW) {
                state = State.ARMED_LOW
                lastAlarmAt = at
                return AlarmEvent.Raised(AlarmKind.LOW, valueMgDl, at)
            } else if (state == State.IN_RANGE) {
                state = State.ARMED_HIGH
                lastAlarmAt = at
                return AlarmEvent.Raised(AlarmKind.HIGH, valueMgDl, at)
            }
            State.ARMED_LOW -> if (kind == AlarmKind.HIGH) {
                state = State.ARMED_HIGH
                lastAlarmAt = at
                return AlarmEvent.Raised(AlarmKind.HIGH, valueMgDl, at)
            }
        }

        // Already in the same alarm state: re-fire on schedule.
        val last = lastAlarmAt
        if (last == null || Duration.between(last, at) >= refireInterval) {
            lastAlarmAt = at
            return AlarmEvent.Refired(kind, valueMgDl, at)
        }
        return null
    }

    fun reset() {
        state = State.IN_RANGE
        inRangeSince = null
        lastAlarmAt = null
    }

    companion object {
        const val DEFAULT_LOW_MG_DL = 70.0
        const val DEFAULT_HIGH_MG_DL = 180.0
    }
}
