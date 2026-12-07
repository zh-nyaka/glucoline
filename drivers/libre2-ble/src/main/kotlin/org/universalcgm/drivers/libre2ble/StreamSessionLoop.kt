package org.universalcgm.drivers.libre2ble

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import org.universalcgm.core.model.ConnectionState
import org.universalcgm.core.model.DiagnosticSeverity
import java.time.Clock
import java.time.Duration

/**
 * Runs one streaming session loop: collect the transport's events, feed every frame to
 * [onFrame], track phase transitions (status + connection state + diagnostics) and decide
 * the reconnect cadence when the flow ends. Juggluco-style behaviour:
 *  - transient link failures retry with exponential backoff, then forever every
 *    [StreamReconnectPolicy.SLOW_RETRY] (owner report 2026-11-26: "bluetooth оборвался" —
 *    a 24/7 receiver must never give up);
 *  - Bluetooth off / missing permission wait calmly at 5 s — a retry succeeds once the
 *    radio or the grant is back;
 *  - a genuine failure (crypto rejection, missing service) calls [onFatalFailure] and stops;
 *  - poll mode: one frame is enough, then sleep [pollIntervalMinutes].
 */
internal class StreamSessionLoop(
    private val streamSource: Libre2StreamSource,
    private val clock: Clock,
    private val status: MutableStateFlow<StreamStatus>,
    private val connectionState: MutableStateFlow<ConnectionState>,
    private val pollIntervalMinutes: () -> Int,
    private val onFrame: (BleFrame, ByteArray) -> Unit,
    private val onFatalFailure: (String) -> Unit,
    private val logger: DriverEventLogger,
) {
    /** Reconnect attempt counter: reset on every successful STREAMING phase. */
    private var reconnectAttempt = 0

    /** Last logged phase/detail — the report logs transitions, not every event. */
    private var lastLoggedPhase: Libre2StreamEvent.Phase? = null
    private var lastLoggedDetail: String? = null

    /**
     * Bumped by [kick]. Owner report 2026-12-07: a successful NFC read wakes the sensor's
     * advertising for only a short window, and the loop's backoff (up to 5 minutes between
     * attempts) regularly slept straight through it — the tap value arrived, but the
     * stream never reconnected. The kick interrupts the sleep and retries immediately.
     */
    private val kicks = MutableStateFlow(0)

    /** The sensor was just awake (an NFC tap talked to it): retry the connection NOW. */
    fun kick() {
        kicks.value += 1
    }

    suspend fun run(provisioning: SensorProvisioning, sensorKey: ByteArray) {
        logger.info("ble.stream_started", mapOf("root_slot" to provisioning.rootSlot.toString()))
        while (true) {
            var failure: Libre2StreamEvent.State? = null
            var pollFrameReceived = false
            try {
                streamSource.openStream(provisioning, sensorKey).collect { event ->
                    when (event) {
                        is Libre2StreamEvent.Frame -> {
                            onFrame(event.frame, event.packet)
                            if (pollIntervalMinutes() > 0) pollFrameReceived = true
                        }
                        is Libre2StreamEvent.State -> onStateEvent(event)
                    }
                    if (event is Libre2StreamEvent.State && event.phase == Libre2StreamEvent.Phase.FAILED) {
                        failure = event
                    }
                }
                if (pollFrameReceived) {
                    // Poll mode: one frame is enough — stop collecting; awaitClose
                    // disconnects, then we sleep for the interval below.
                    throw kotlinx.coroutines.CancellationException("poll frame received")
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                if (!currentCoroutineContext().isActive) throw e // real cancellation
                // Our own poll stop: fall through to the sleep below.
            }
            failure?.let { fail ->
                if (!StreamReconnectPolicy.retryableDetail(fail.detail)) {
                    onFatalFailure(fail.detail ?: "stream_failed")
                    return
                }
            }
            if (pollFrameReceived && pollIntervalMinutes() > 0) {
                delay(pollIntervalMinutes() * 60_000L)
                continue
            }
            status.value = status.value.copy(phase = Libre2StreamEvent.Phase.CONNECTING, phaseDetail = null)
            awaitRetry(provisioning, failure?.detail)
        }
    }

    /**
     * Waits the backoff, unless an NFC read kicks the loop awake mid-sleep: then the
     * sensor is advertising RIGHT NOW and the next attempt happens immediately with a
     * fresh attempt budget (its window is short).
     */
    private suspend fun awaitRetry(provisioning: SensorProvisioning, failureDetail: String?) {
        val backoff = backoffBeforeRetry(provisioning, failureDetail)
        val seen = kicks.value
        val kicked = withTimeoutOrNull(backoff.toMillis()) { kicks.first { it > seen } }
        if (kicked != null) {
            reconnectAttempt = 0
            logger.info("ble.stream_kick", mapOf("reason" to "nfc_read"))
        }
    }

    private fun backoffBeforeRetry(provisioning: SensorProvisioning, failureDetail: String?): Duration {
        // Prefix match: the transport appends diagnostic context after the colon.
        val calmRetry = failureDetail?.startsWith(StreamReconnectPolicy.BLUETOOTH_OFF) == true ||
            failureDetail?.startsWith(StreamReconnectPolicy.BLUETOOTH_PERMISSION) == true
        if (calmRetry) return Duration.ofSeconds(5)
        // Fresh NFC enable (< 2 min): retry fast — the sensor's pairing window may be open
        // only now; do not waste it on growing backoff.
        val freshEnable = Duration.between(provisioning.enabledAt, clock.instant()).seconds <
            StreamReconnectPolicy.FRESH_ENABLE_SECONDS
        reconnectAttempt = if (freshEnable) 0 else reconnectAttempt + 1
        return StreamReconnectPolicy.reconnectDelay(reconnectAttempt) ?: StreamReconnectPolicy.SLOW_RETRY
    }

    /** Tracks phase transitions into the status, the connection failures and the log. */
    private fun onStateEvent(event: Libre2StreamEvent.State) {
        if (event.phase == Libre2StreamEvent.Phase.STREAMING) reconnectAttempt = 0
        if (event.phase == Libre2StreamEvent.Phase.STREAMING && event.detail == "bad_frame") {
            status.value = status.value.copy(badFrames = status.value.badFrames + 1)
            logger.warning("ble.bad_frame")
        }
        // Track persistent connection failures: the sensor may have stopped advertising
        // (hours without a receiver) — the UI then offers an NFC re-enable, the documented
        // remedy (Juggluco does the same).
        val connectionFailed = (event.phase == Libre2StreamEvent.Phase.CLOSED &&
            (event.detail?.startsWith("status_") == true || event.detail == "connect_wait_timeout")) ||
            (event.phase == Libre2StreamEvent.Phase.CONNECTING && event.detail == "scan_no_device")
        val reset = event.phase == Libre2StreamEvent.Phase.STREAMING ||
            event.phase == Libre2StreamEvent.Phase.CONNECTED
        if (connectionFailed || reset) {
            status.value = status.value.copy(
                connectionFailures = if (reset) 0 else status.value.connectionFailures + 1,
            )
        }
        status.value = status.value.copy(phase = event.phase, phaseDetail = event.detail)
        if (event.phase != Libre2StreamEvent.Phase.FAILED) {
            connectionState.value = ConnectionState.Streaming(event.detail)
        }
        if (event.phase != lastLoggedPhase || event.detail != lastLoggedDetail) {
            lastLoggedPhase = event.phase
            lastLoggedDetail = event.detail
            val severity = if (event.phase == Libre2StreamEvent.Phase.FAILED) {
                DiagnosticSeverity.WARNING
            } else {
                DiagnosticSeverity.INFO
            }
            logger.record(severity, "ble.stream_phase", buildMap {
                put("phase", event.phase.name.lowercase())
                event.detail?.let { put("detail", it) }
            })
        }
    }
}
