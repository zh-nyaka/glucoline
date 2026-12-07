package org.universalcgm.drivers.libre2ble

import java.time.Duration

/**
 * Which stream failures deserve another connection attempt, and how long to wait between
 * them (owner report 2026-11-26: "bluetooth оборвался" — a 24/7 CGM receiver must keep
 * trying for as long as the service runs, like Juggluco does).
 *
 * Fast exponential attempts for the first ~25 minutes, then — never give up: the cadence
 * floors at [SLOW_RETRY]. Bluetooth off / missing permission wait calmly at 5 s: a retry
 * succeeds once the radio or the grant is back, and the attempt limit must not apply.
 */
internal object StreamReconnectPolicy {
    const val MAX_RECONNECT_ATTEMPTS = 30

    /** After the fast attempts run out: retry forever at this cadence, never give up. */
    val SLOW_RETRY: Duration = Duration.ofMinutes(5)

    /** Transport detail that means "Bluetooth is off right now": retry, never give up. */
    const val BLUETOOTH_OFF = "bluetooth_off"

    /** Transport detail for a missing BLUETOOTH_CONNECT permission: retryable too. */
    const val BLUETOOTH_PERMISSION = "bluetooth_permission"

    /** Fresh NFC enable (< 2 min) — the pairing window may be open only now. */
    const val FRESH_ENABLE_SECONDS = 120L

    /**
     * Transient link-layer/handshake errors worth another connection attempt. A null
     * detail is a spurious/unknown event — bounded retries, never a permanent exit on it
     * (owner's overnight log 2026-11-26).
     */
    fun retryableDetail(detail: String?): Boolean {
        if (detail == null) return true
        // Prefix match: the transport appends diagnostic context after the colon
        // (2026-12-07: the SecurityException message on a failed background connect).
        if (detail.startsWith(BLUETOOTH_OFF) || detail.startsWith(BLUETOOTH_PERMISSION)) return true
        return detail.startsWith("write_") || detail.startsWith("cccd") || detail.endsWith("_cccd") ||
            detail.startsWith("discover_")
    }

    /** Delay before attempt [attempt] (0-based); null = the fast budget is spent → [SLOW_RETRY]. */
    fun reconnectDelay(attempt: Int): Duration? {
        if (attempt > MAX_RECONNECT_ATTEMPTS) return null
        val seconds = minOf(60L, 1L shl minOf(attempt, 6))
        return Duration.ofSeconds(seconds)
    }
}
