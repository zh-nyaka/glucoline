package org.universalcgm.drivers.libre2ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/**
 * Android GATT client for the Libre 2 Gen2 stream. Produces decrypted, parsed frames while
 * collected; cancelling the flow disconnects.
 *
 * The connection is made to the BLE address the sensor reported when streaming was enabled
 * (this project never scans for "ABBOTT…" device names, because matching them would require
 * storing the serial number). The session is assembled from single-purpose collaborators
 * ([SRP]): [BleSensorScanner] finds the device, [StreamPhaseReporter] dedups events,
 * [GattWatchdog] unwedges silent OEM stacks, [GattConnectionCoordinator] owns the
 * connect/discovery/priority bookkeeping, [Gen2GattSessionCallbacks] drives the handshake
 * and the frames.
 *
 * Only reachable from research builds: the module is on the classpath of the "research"
 * flavor alone (docs/PROTOCOL_RESEARCH.md, Stage B).
 */
@SuppressLint("MissingPermission") // the caller checks BLUETOOTH_CONNECT before collecting
class Libre2BleTransport(
    private val context: Context,
) : Libre2StreamSource {
    override fun openStream(
        provisioning: SensorProvisioning,
        sensorKey: ByteArray,
    ): Flow<Libre2StreamEvent> = callbackFlow {
        val adapter: BluetoothAdapter? =
            (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (adapter == null || !adapter.isEnabled) {
            trySend(Libre2StreamEvent.State(Libre2StreamEvent.Phase.FAILED, "bluetooth_off"))
            close()
            return@callbackFlow
        }

        val phases = StreamPhaseReporter { trySend(it) }
        val watchdog = GattWatchdog { detail ->
            phases.emit(Libre2StreamEvent.State(Libre2StreamEvent.Phase.CLOSED, detail))
            close()
        }
        val connection = GattConnectionCoordinator(
            context = context,
            sensorAddress = provisioning.bleAddressString,
            phases = phases,
            closeStream = { close() },
        )
        val callbacks = Gen2GattSessionCallbacks(
            provisioning = provisioning,
            sensorKey = sensorKey,
            phases = phases,
            watchdog = watchdog,
            connection = connection,
            closeStream = { close() },
        )
        connection.register()

        phases.phase(Libre2StreamEvent.Phase.CONNECTING, "scan")
        // Juggluco-style (SuperGattCallback.getCallback): find the sensor by its advertised
        // "ABBOTT…" name OR by the stored address (some sensors advertise without a name)
        // and connect to the fresh device object.
        val scanned = BleSensorScanner.scanForSensorDevice(adapter, provisioning.bleAddressString)
        val device: BluetoothDevice = if (scanned != null) {
            val stored = provisioning.bleAddressString
            val detail = if (scanned.address.equals(stored, ignoreCase = true)) {
                "scan_found_match"
            } else {
                "scan_found_new"
            }
            phases.phase(Libre2StreamEvent.Phase.CONNECTING, detail)
            scanned
        } else {
            phases.phase(Libre2StreamEvent.Phase.CONNECTING, "scan_no_device")
            try {
                adapter.getRemoteDevice(provisioning.bleAddressString)
            } catch (e: IllegalArgumentException) {
                phases.phase(Libre2StreamEvent.Phase.FAILED, "bad_address")
                close()
                return@callbackFlow
            }
        }
        // Seen in the scan → it is advertising now: a direct connect is fastest. Not seen →
        // a background (autoConnect) connect: the controller waits for the sensor's next
        // advertisement with no timeout. A direct connect gave up after 30 s (status_147),
        // then the loop slept up to 60 s and missed the sensor's short connectable windows
        // — 5–20 min holes after every drop (owner's log 2026-12-04).
        val autoConnect = scanned == null
        if (autoConnect) watchdog.waitForConnection() else watchdog.pat()
        val gatt = try {
            device.connectGatt(context, autoConnect, callbacks, BluetoothDevice.TRANSPORT_LE)
        } catch (e: SecurityException) {
            // Missing BLUETOOTH_CONNECT: report instead of crashing the stream silently.
            // 2026-12-07 (live debugging): the HONOR stack throws here with autoConnect
            // right after scan_no_device — the message says which permission it wants.
            phases.phase(
                Libre2StreamEvent.Phase.FAILED,
                "bluetooth_permission:" + (e.message ?: "?") + ":auto=$autoConnect",
            )
            close()
            return@callbackFlow
        }
        if (gatt == null) {
            phases.phase(Libre2StreamEvent.Phase.FAILED, "connect_gatt_null")
            close()
            return@callbackFlow
        }

        awaitClose {
            watchdog.stop()
            connection.unregister()
            try {
                gatt.disconnect()
                gatt.close()
            } catch (_: SecurityException) {
                // permission revoked while closing; nothing left to do
            }
        }
    }
}
