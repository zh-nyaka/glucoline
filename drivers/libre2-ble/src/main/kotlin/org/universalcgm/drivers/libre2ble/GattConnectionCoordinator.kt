package org.universalcgm.drivers.libre2ble

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build

/**
 * Connect/disconnect bookkeeping around service discovery:
 *  - discovery starts once per connection ([noteConnected]), whether the platform reports
 *    the service list directly or via a bond-state broadcast (some OEMs bond spontaneously
 *    even though this app never requests it);
 *  - HIGH connection priority is requested right after connect — Juggluco
 *    SuperGattCallback ~675/714 — because the sensor drops "slow" links (status 19 ~100 ms
 *    after discovery, seen in the logs).
 *
 * Bonding is deliberately NOT requested: the sensor REFUSES SMP pairing and drops the link
 * even earlier when asked (owner's log 2026-11-25 19:31: bonding_fresh → status_19 in
 * 163 ms); Juggluco never calls createBond for Libre 2.
 */
internal class GattConnectionCoordinator(
    private val context: Context,
    private val sensorAddress: String,
    private val phases: StreamPhaseReporter,
    private val closeStream: () -> Unit,
) {
    private val bondedGatt = arrayOfNulls<BluetoothGatt>(1)
    private var discoveryStarted = false

    private val bondReceiver = object : BroadcastReceiver() {
        override fun onReceive(receiverContext: Context, intent: Intent) {
            if (intent.action != BluetoothDevice.ACTION_BOND_STATE_CHANGED) return
            val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
            }
            if (device == null || !device.address.equals(sensorAddress, ignoreCase = true)) return
            // Bonded or explicitly failed — either way continue the flow once.
            startDiscovery()
        }
    }

    /** Registers the bond-state receiver; called once per flow. */
    fun register() {
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(
                    bondReceiver,
                    IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED),
                    Context.RECEIVER_EXPORTED,
                )
            } else {
                context.registerReceiver(bondReceiver, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED))
            }
        } catch (_: RuntimeException) {
        }
    }

    /** Unregisters the receiver (awaitClose). */
    fun unregister() {
        try {
            context.unregisterReceiver(bondReceiver)
        } catch (_: RuntimeException) {
        }
    }

    /** A GATT connection exists: request HIGH priority and start service discovery once. */
    fun noteConnected(gatt: BluetoothGatt) {
        bondedGatt[0] = gatt
        startDiscovery()
        try {
            gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
        } catch (_: SecurityException) {
        } catch (_: RuntimeException) {
        }
    }

    /** The link dropped: discovery may start again on the next connection. */
    fun noteDisconnected() {
        discoveryStarted = false
    }

    private fun startDiscovery() {
        if (discoveryStarted) return
        discoveryStarted = true
        val gatt = bondedGatt[0] ?: return
        phases.phase(Libre2StreamEvent.Phase.CONNECTED)
        try {
            if (!gatt.discoverServices()) {
                phases.phase(Libre2StreamEvent.Phase.FAILED, "discover_services_failed")
                closeStream()
            }
        } catch (_: SecurityException) {
            phases.phase(Libre2StreamEvent.Phase.FAILED, "bluetooth_permission")
            closeStream()
        }
    }
}
