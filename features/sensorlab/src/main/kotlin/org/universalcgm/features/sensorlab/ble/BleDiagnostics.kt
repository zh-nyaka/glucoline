package org.universalcgm.features.sensorlab.ble

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.universalcgm.core.model.DiagnosticCategory
import org.universalcgm.core.model.DiagnosticEvent
import org.universalcgm.core.model.DiagnosticSeverity
import org.universalcgm.core.model.DiagnosticSink
import java.time.Clock
import java.time.Duration

/**
 * User-initiated, time-boxed BLE discovery. Never connects, bonds or subscribes; results
 * are sanitised before they reach state or logs.
 */
class BleDiagnostics(
    private val scanner: BleScanner,
    private val environment: BleEnvironment,
    private val sanitizer: BleSanitizer,
    private val clock: Clock,
    private val sink: DiagnosticSink,
    private val limiter: ScanRateLimiter = ScanRateLimiter(),
    private val scanDuration: Duration = Duration.ofSeconds(20),
) {
    private val _state = MutableStateFlow<BleScanState>(BleScanState.Ready)
    val state: StateFlow<BleScanState> = _state.asStateFlow()

    private val _devices = MutableStateFlow<List<SanitizedBleDevice>>(emptyList())
    val devices: StateFlow<List<SanitizedBleDevice>> = _devices.asStateFlow()

    private var job: Job? = null

    init {
        refresh()
    }

    /** Re-evaluates hardware/permission/toggle state; never interrupts a running scan. */
    fun refresh() {
        if (_state.value is BleScanState.Scanning) return
        val blocking = blockingState()
        _state.value = when {
            blocking != null -> blocking
            _state.value.canStart -> _state.value
            else -> BleScanState.Ready
        }
    }

    private fun blockingState(): BleScanState? = when {
        !environment.isSupported -> BleScanState.Unsupported
        environment.missingPermissions.isNotEmpty() -> BleScanState.PermissionRequired(environment.missingPermissions)
        !environment.isEnabled -> BleScanState.BluetoothOff
        environment.locationServicesRequiredButOff -> BleScanState.LocationServicesOff
        else -> null
    }

    fun start(scope: CoroutineScope) {
        if (_state.value is BleScanState.Scanning) return
        blockingState()?.let {
            _state.value = it
            log(DiagnosticSeverity.WARNING, "ble.blocked", mapOf("reason" to it.javaClass.simpleName))
            return
        }
        val now = clock.instant()
        limiter.tryAcquire(now)?.let { wait ->
            val seconds = maxOf(1, (wait.toMillis() + 999) / 1000)
            _state.value = BleScanState.Throttled(seconds)
            log(DiagnosticSeverity.WARNING, "ble.throttled", mapOf("retry_after_s" to seconds.toString()))
            return
        }
        _devices.value = emptyList()
        _state.value = BleScanState.Scanning(now.plus(scanDuration))
        log(DiagnosticSeverity.INFO, "ble.scan_started", mapOf("duration_s" to scanDuration.seconds.toString()))
        job = scope.launch {
            try {
                withTimeoutOrNull(scanDuration.toMillis()) {
                    scanner.scan().collect { raw -> upsert(sanitizer.sanitize(raw, clock.instant())) }
                }
                finish(stoppedByUser = false)
            } catch (e: BleScanFailed) {
                _state.value = BleScanState.Failed(e.code)
                log(DiagnosticSeverity.ERROR, "ble.scan_failed", mapOf("code" to e.code.toString()))
            } catch (e: SecurityException) {
                _state.value = blockingState() ?: BleScanState.Failed(BleScanFailedCodes.PERMISSION)
                log(DiagnosticSeverity.ERROR, "ble.permission_revoked")
            }
        }
    }

    /** Stops a running scan (user action, screen leaving foreground, ViewModel cleared). */
    fun stop() {
        val running = job ?: return
        job = null
        if (_state.value is BleScanState.Scanning) finish(stoppedByUser = true)
        running.cancel(CancellationException("stopped"))
    }

    private fun finish(stoppedByUser: Boolean) {
        if (_state.value !is BleScanState.Scanning) return
        val count = _devices.value.size
        _state.value = BleScanState.Completed(count, stoppedByUser)
        log(
            DiagnosticSeverity.INFO,
            "ble.scan_finished",
            mapOf("devices" to count.toString(), "stopped_by_user" to stoppedByUser.toString()),
        )
        job = null
    }

    private fun upsert(device: SanitizedBleDevice) {
        val list = _devices.value
        val idx = list.indexOfFirst { it.pseudonym == device.pseudonym }
        _devices.value = (if (idx >= 0) list.toMutableList().also { it[idx] = device } else list + device)
            .sortedByDescending { it.rssi }
    }

    private fun log(severity: DiagnosticSeverity, code: String, details: Map<String, String> = emptyMap()) {
        sink.record(DiagnosticEvent(clock.instant(), DiagnosticCategory.BLE, severity, code, details))
    }
}

object BleScanFailedCodes {
    const val NO_SCANNER = -1
    const val PERMISSION = -2
}
