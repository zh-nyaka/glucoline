package org.universalcgm.drivers.libre2ble

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Short BLE scan that finds the Libre 2 sensor: matches the stored ADDRESS first (works even
 * when the sensor advertises without a name), or any "ABBOTT…"-named device otherwise — the
 * Juggluco `SuperGattCallback.getCallback` recipe.
 *
 * Returns null on timeout/permission/stack failure — the caller then falls back to the
 * stored address via [BluetoothAdapter.getRemoteDevice]. Needs BLUETOOTH_SCAN;
 * SecurityException is swallowed deliberately.
 */
internal object BleSensorScanner {
    /** Scan window: matches the sensor's intermittent advertising cadence. */
    private const val SCAN_TIMEOUT_MILLIS = 20_000L

    internal suspend fun scanForSensorDevice(adapter: BluetoothAdapter, storedAddress: String): BluetoothDevice? {
        return try {
            val scanner = adapter.bluetoothLeScanner ?: return null
            val found = CompletableDeferred<BluetoothDevice?>()
            val callback = object : android.bluetooth.le.ScanCallback() {
                override fun onScanResult(callbackType: Int, result: android.bluetooth.le.ScanResult) {
                    val address = result.device.address
                    if (address.equals(storedAddress, ignoreCase = true) && !found.isCompleted) {
                        found.complete(result.device)
                        return
                    }
                    val name = try {
                        result.device.name
                    } catch (_: SecurityException) {
                        null
                    }
                    if (name != null && name.startsWith("ABBOTT", ignoreCase = true) && !found.isCompleted) {
                        found.complete(result.device)
                    }
                }

                override fun onScanFailed(errorCode: Int) {
                    if (!found.isCompleted) found.complete(null)
                }
            }
            val settings = android.bluetooth.le.ScanSettings.Builder()
                .setScanMode(android.bluetooth.le.ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build()
            scanner.startScan(null, settings, callback)
            try {
                withTimeoutOrNull(SCAN_TIMEOUT_MILLIS) { found.await() }
            } finally {
                try {
                    scanner.stopScan(callback)
                } catch (_: SecurityException) {
                } catch (_: IllegalStateException) {
                } catch (_: RuntimeException) {
                }
            }
        } catch (_: SecurityException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }
}
