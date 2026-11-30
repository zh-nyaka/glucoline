package org.universalcgm.sensorlab

import android.Manifest
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.universalcgm.core.model.DiagnosticSeverity

/**
 * The Ottai probe's BLE half: a 15-second advertisement dump, filtered by the discovered MAC
 * when present (otherwise everything found). READ-ONLY research — nothing is ever written to
 * any device. Owns its scan callback and timeout; [stop] is called from the coordinator's
 * lifecycle and from the timeout itself.
 */
@android.annotation.SuppressLint("MissingPermission") // entry points check BLUETOOTH_SCAN/CONNECT before any call
internal class OttaiBleScanner(
    private val appContext: Context,
    private val state: MutableStateFlow<OttaiResearch.State>,
    private val main: Handler,
    private val log: (DiagnosticSeverity, String, Map<String, String>, Set<String>) -> Unit,
    private val normalizeMac: (String?) -> String?,
) {
    private var scanCallback: ScanCallback? = null
    private val bleTimeout = Runnable { stop("timeout") }

    fun start() {
        val ctx = appContext
        val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        val scanner = adapter?.bluetoothLeScanner
        if (adapter == null || !adapter.isEnabled || scanner == null) {
            state.update { it.copy(error = "bluetooth_off") }
            return
        }
        if (Build.VERSION.SDK_INT >= 31 && !granted(ctx, Manifest.permission.BLUETOOTH_SCAN)) {
            state.update { it.copy(error = "no_permission") }
            return
        }
        val mac = normalizeMac(state.value.mac)
        state.update { it.copy(busy = "ble", ble = null, error = null) }
        val filters = mac?.let { listOf(ScanFilter.Builder().setDeviceAddress(it).build()) } ?: emptyList()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        val lines = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                @Suppress("DEPRECATION")
                val adv = result.scanRecord?.bytes?.let(OttaiNdefDump::hex)
                val key = result.device.address + (adv ?: "-")
                if (!seen.add(key)) return
                val line = buildString {
                    append(result.device.address)
                    append("  rssi=").append(result.rssi)
                    if (adv != null) append("  adv=").append(adv)
                    @Suppress("DEPRECATION")
                    val uuids = result.scanRecord?.serviceUuids
                    if (!uuids.isNullOrEmpty()) {
                        append("  svc=").append(uuids.joinToString(",") { it.uuid.toString() })
                    }
                }
                if (lines.size < 40) {
                    lines.add(line)
                    state.update { it.copy(ble = lines.joinToString("\n")) }
                }
            }

            override fun onScanFailed(errorCode: Int) {
                scanCallback = null
                state.update { it.copy(busy = null, error = "scan_failed_$errorCode") }
                log(DiagnosticSeverity.WARNING, "ottai.ble_scan_failed", mapOf("error_code" to errorCode.toString()), emptySet())
            }
        }
        scanCallback = cb
        try {
            scanner.startScan(filters, settings, cb)
        } catch (_: SecurityException) {
            scanCallback = null
            state.update { it.copy(busy = null, error = "no_permission") }
            return
        }
        main.postDelayed(bleTimeout, BLE_TIMEOUT_MS)
        log(DiagnosticSeverity.INFO, "ottai.ble_scan_started", mapOf("mac_filter" to (mac ?: "any")), emptySet())
    }

    fun stop(reason: String) {
        main.removeCallbacks(bleTimeout)
        val cb = scanCallback ?: return
        scanCallback = null
        val scanner = (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)
            ?.adapter?.bluetoothLeScanner
        try {
            scanner?.stopScan(cb)
        } catch (_: Exception) {
        }
        if (state.value.busy == "ble") {
            val found = state.value.ble?.lines()?.size ?: 0
            val dump = state.value.ble ?: ""
            state.update { it.copy(busy = null) }
            log(
                DiagnosticSeverity.INFO,
                "ottai.ble_scan_stopped",
                mapOf(
                    "reason" to reason,
                    "found" to found.toString(),
                    "dump" to dump.take(OttaiResearch.MAX_DUMP_CHARS),
                ),
                setOf("dump"),
            )
        }
    }

    private fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private companion object {
        const val BLE_TIMEOUT_MS = 15_000L
    }
}
