package org.universalcgm.drivers.libre2ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * Android GATT client for the Libre 2 Gen2 stream. Produces decrypted, parsed frames while
 * collected; cancelling the flow disconnects.
 *
 * The connection is made to the BLE address the sensor reported when streaming was enabled
 * (this project never scans for "ABBOTT…" device names, because matching them would require
 * storing the serial number). The handshake logic lives in [Gen2BleHandshake]; this class only
 * moves bytes between the GATT callbacks and it.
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

        val events = AtomicReference<Gen2BleHandshake?>(null)
        val assembler = BleFrameAssembler()
        var lastPhase: Libre2StreamEvent.Phase? = null
        var lastDetail: String? = null

        fun phase(p: Libre2StreamEvent.Phase, detail: String? = null) {
            // Detail changes matter too (scan → scan_found_match → …), otherwise the
            // report never shows WHY a connection went where it went.
            if (p != lastPhase || p == Libre2StreamEvent.Phase.FAILED || detail != lastDetail) {
                lastPhase = p
                lastDetail = detail
                trySend(Libre2StreamEvent.State(p, detail))
            }
        }

        fun service(gatt: BluetoothGatt): BluetoothGattService? =
            gatt.getService(ADC_SERVICE_UUID)

        fun loginCharacteristic(gatt: BluetoothGatt): BluetoothGattCharacteristic? =
            service(gatt)?.getCharacteristic(BLE_LOGIN_UUID)

        fun dataCharacteristic(gatt: BluetoothGatt): BluetoothGattCharacteristic? =
            service(gatt)?.getCharacteristic(COMPOSITE_DATA_UUID)

        // Watchdog: some OEM stacks wedge silently (no callback at all) — without this the
        // stream hangs forever with a dead GATT object (seen in the owner's log 2026-11-25).
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val watchdog = Runnable {
            trySend(Libre2StreamEvent.State(Libre2StreamEvent.Phase.CLOSED, "watchdog"))
            close()
        }

        fun pat() {
            handler.removeCallbacks(watchdog)
            handler.postDelayed(watchdog, WATCHDOG_MILLIS)
        }

        var gaveUpReconnect = false
        var bondDiscoveryStarted = false
        var bondAttemptedThisFlow = false

        val gattForBond = arrayOfNulls<BluetoothGatt>(1)
        fun discoverAfterBond() {
            if (bondDiscoveryStarted) return
            bondDiscoveryStarted = true
            val gatt = gattForBond[0] ?: return
            phase(Libre2StreamEvent.Phase.CONNECTED)
            try {
                if (!gatt.discoverServices()) {
                    phase(Libre2StreamEvent.Phase.FAILED, "discover_services_failed")
                    close()
                }
            } catch (_: SecurityException) {
                phase(Libre2StreamEvent.Phase.FAILED, "bluetooth_permission")
                close()
            }
        }

        val bondReceiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(receiverContext: Context, intent: Intent) {
                if (intent.action != BluetoothDevice.ACTION_BOND_STATE_CHANGED) return
                val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                }
                if (device == null || !device.address.equals(provisioning.bleAddressString, ignoreCase = true)) return
                // Bonded or explicitly failed — either way continue the flow once.
                discoverAfterBond()
            }
        }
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

        val gattHolder = gattForBond
        fun tryFreshBond(gatt: BluetoothGatt) {
            // Only within 2 minutes after a fresh NFC enable; one attempt per flow; never
            // blocks: a 10 s fallback continues the plain handshake regardless.
            val fresh = java.time.Duration.between(provisioning.enabledAt, java.time.Instant.now()).seconds < 120
            if (!fresh || bondAttemptedThisFlow) return
            bondAttemptedThisFlow = true
            phase(Libre2StreamEvent.Phase.CONNECTING, "bonding_fresh")
            val queued = try {
                gatt.device.createBond()
            } catch (_: SecurityException) {
                false
            } catch (_: RuntimeException) {
                false
            }
            if (queued) {
                handler.postDelayed({ discoverAfterBond() }, 10_000)
            }
        }
        // Juggluco requests HIGH connection priority right after connect (SuperGattCallback
        // line ~675/714, use_priority = CONNECTION_PRIORITY_HIGH) — without it the sensor
        // drops "slow" links (status 19 ~100 ms after service discovery, seen in the logs).
        // Pairing/bonding is deliberately NOT used: the sensor refuses standard SMP pairing.
        fun requestHighPriority(gatt: BluetoothGatt) {
            try {
                gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
            } catch (_: SecurityException) {
            } catch (_: RuntimeException) {
            }
        }

        val callback: BluetoothGattCallback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                pat()
                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        gattForBond[0] = gatt
                        // No bonding: the sensor REFUSES SMP pairing and drops the link even
                        // earlier when asked (owner's log 2026-11-25 19:31: bonding_fresh →
                        // status_19 in 163 ms). Juggluco never calls createBond for Libre 2.
                        discoverAfterBond()
                        requestHighPriority(gatt)
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        bondDiscoveryStarted = false
                        // status 19 (remote terminated) is routine between frames; 147/133
                        // are link-level failures. Juggluco reconnects via gatt.connect();
                        // we try it once (background semantics suit the sensor's
                        // intermittent advertising), bounded by the watchdog, then give
                        // the flow back to the driver's retry loop.
                        if (!gaveUpReconnect && (status == 19 || status == 133 || status == 147)) {
                            gaveUpReconnect = true
                            val queued = try {
                                gatt.connect()
                            } catch (_: SecurityException) {
                                false
                            } catch (_: RuntimeException) {
                                false
                            }
                            if (queued) {
                                phase(Libre2StreamEvent.Phase.CLOSED, "reconnecting")
                                pat()
                                return
                            }
                        }
                        phase(Libre2StreamEvent.Phase.CLOSED, "status_$status")
                        close()
                    }
                }
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                pat()
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    phase(Libre2StreamEvent.Phase.FAILED, "discover_$status")
                    return
                }
                val login = loginCharacteristic(gatt) ?: run {
                    phase(Libre2StreamEvent.Phase.FAILED, "login_characteristic_missing")
                    return
                }
                val data = dataCharacteristic(gatt) ?: run {
                    phase(Libre2StreamEvent.Phase.FAILED, "data_characteristic_missing")
                    return
                }
                // Trace the declared capabilities: NOTIFY vs INDICATE decides the CCCD value,
                // WRITE vs WRITE_NO_RESPONSE decides the write type. Also list every other
                // characteristic of the service — a hidden one would change the protocol.
                val svc = gatt.getService(ADC_SERVICE_UUID)
                val allChars = svc?.characteristics.orEmpty().joinToString(",") {
                    it.uuid.toString().substring(4, 8) + ":0x%02x".format(it.properties and 0xFF)
                }
                phase(
                    Libre2StreamEvent.Phase.AUTHENTICATING,
                    "props_0x%02x_0x%02x[$allChars]".format(login.properties and 0xFF, data.properties and 0xFF),
                )
                val handshake = Gen2BleHandshake(
                    sensorKey = sensorKey,
                    rootSlot = provisioning.rootSlot,
                    provisioning = provisioning.provisioning,
                )
                events.set(handshake)
                phase(Libre2StreamEvent.Phase.AUTHENTICATING, "subscribe_login")
                if (!gatt.setCharacteristicNotification(login, true) || !writeDescriptor(gatt, login)) {
                    phase(Libre2StreamEvent.Phase.FAILED, "login_cccd")
                } else {
                    phase(Libre2StreamEvent.Phase.AUTHENTICATING, "cccd_write")
                }
            }

            override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
                pat()
                val handshake = events.get() ?: return
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    phase(Libre2StreamEvent.Phase.FAILED, "cccd_$status")
                    return
                }
                if (handshake.phase == Gen2BleHandshake.Phase.AWAIT_CHALLENGE) {
                    val login = loginCharacteristic(gatt) ?: return
                    if (!writeCharacteristic(gatt, login, handshake.startRequest())) {
                        phase(Libre2StreamEvent.Phase.FAILED, "write_challenge_request")
                    }
                }
            }

            override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
                pat()
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    phase(Libre2StreamEvent.Phase.FAILED, "write_$status")
                }
            }

            @Deprecated("Deprecated in Java")
            @Suppress("DEPRECATION")
            override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
                @Suppress("DEPRECATION")
                val value = characteristic.value ?: return
                onCharacteristicChanged(gatt, characteristic, value)
            }

            override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
                pat()
                val handshake = events.get() ?: return
                when {
                    characteristic.uuid == BLE_LOGIN_UUID -> when (handshake.phase) {
                        Gen2BleHandshake.Phase.AWAIT_CHALLENGE -> {
                            val request = handshake.onChallenge(value) ?: run {
                                phase(Libre2StreamEvent.Phase.FAILED, handshake.failureReason)
                                return
                            }
                            val login = loginCharacteristic(gatt) ?: return
                            if (!writeCharacteristic(gatt, login, request)) {
                                phase(Libre2StreamEvent.Phase.FAILED, "write_auth_request")
                            }
                        }
                        Gen2BleHandshake.Phase.AWAIT_RESPONSE -> {
                            if (!handshake.onResponseFragment(value)) {
                                // false means "not authenticated (yet)": either a real
                                // failure (phase FAILED, reason set) or simply the FIRST of
                                // the 7+18 response fragments not completing the response.
                                // Only the former is a failure — emitting FAILED for the
                                // incomplete case poisoned the driver's retry loop after any
                                // routine disconnect (owner's overnight log 2026-11-26:
                                // status_8 at 00:45, then NO reconnect until a manual tap).
                                if (handshake.phase == Gen2BleHandshake.Phase.FAILED) {
                                    phase(Libre2StreamEvent.Phase.FAILED, handshake.failureReason)
                                }
                                return
                            }
                            phase(Libre2StreamEvent.Phase.STREAMING)
                            val data = dataCharacteristic(gatt) ?: return
                            if (!gatt.setCharacteristicNotification(data, true) || !writeDescriptor(gatt, data)) {
                                phase(Libre2StreamEvent.Phase.FAILED, "data_cccd")
                            }
                        }
                        else -> Unit
                    }
                    characteristic.uuid == COMPOSITE_DATA_UUID -> {
                        if (handshake.phase != Gen2BleHandshake.Phase.AUTHENTICATED) return
                        val frame = assembler.offer(value) ?: return
                        val parsed = handshake.decryptFrame(frame)
                        if (parsed == null) {
                            // Undecryptable frames are dropped; the count surfaces in
                            // diagnostics, never as a measurement.
                            trySend(Libre2StreamEvent.State(Libre2StreamEvent.Phase.STREAMING, "bad_frame"))
                            return
                        }
                        trySend(Libre2StreamEvent.Frame(parsed))
                    }
                    else -> Unit
                }
            }
        }

        phase(Libre2StreamEvent.Phase.CONNECTING, "scan")
        // Juggluco-style (SuperGattCallback.getCallback): find the sensor by its advertised
        // "ABBOTT…" name OR by the stored address (some sensors advertise without a name)
        // and connect to the fresh device object.
        var scanned = scanForSensorDevice(adapter, provisioning.bleAddressString)
        val device: BluetoothDevice = if (scanned != null) {
            val stored = provisioning.bleAddressString
            val detail = if (scanned.address.equals(stored, ignoreCase = true)) {
                "scan_found_match"
            } else {
                "scan_found_new"
            }
            phase(Libre2StreamEvent.Phase.CONNECTING, detail)
            scanned
        } else {
            phase(Libre2StreamEvent.Phase.CONNECTING, "scan_no_device")
            try {
                adapter.getRemoteDevice(provisioning.bleAddressString)
            } catch (e: IllegalArgumentException) {
                phase(Libre2StreamEvent.Phase.FAILED, "bad_address")
                close()
                return@callbackFlow
            }
        }
        pat()
        val gatt = try {
            device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        } catch (e: SecurityException) {
            // Missing BLUETOOTH_CONNECT: report instead of crashing the stream silently.
            phase(Libre2StreamEvent.Phase.FAILED, "bluetooth_permission")
            close()
            return@callbackFlow
        }
        if (gatt == null) {
            phase(Libre2StreamEvent.Phase.FAILED, "connect_gatt_null")
            close()
            return@callbackFlow
        }

        awaitClose {
            handler.removeCallbacks(watchdog)
            try {
                context.unregisterReceiver(bondReceiver)
            } catch (_: RuntimeException) {
            }
            try {
                gatt.disconnect()
                gatt.close()
            } catch (_: SecurityException) {
                // permission revoked while closing; nothing left to do
            }
        }
    }

    /**
     * Short scan for the sensor: match the stored ADDRESS first (works even when the sensor
     * advertises without a name), or any "ABBOTT…"-named device otherwise. Returns null on
     * timeout/permission/stack failure — the caller then falls back to the stored address.
     * Needs BLUETOOTH_SCAN; SecurityException is swallowed deliberately.
     */
    private suspend fun scanForSensorDevice(adapter: BluetoothAdapter, storedAddress: String): BluetoothDevice? {
        return try {
            val scanner = adapter.bluetoothLeScanner ?: return null
            val found = kotlinx.coroutines.CompletableDeferred<BluetoothDevice?>()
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
                kotlinx.coroutines.withTimeoutOrNull(20_000) { found.await() }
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

    private fun writeDescriptor(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic): Boolean {
        val descriptor = characteristic.getDescriptor(CCCD_UUID) ?: return false
        return try {
            @Suppress("DEPRECATION")
            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            gatt.writeDescriptor(descriptor)
        } catch (_: SecurityException) {
            false
        }
    }

    private fun writeCharacteristic(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray,
    ): Boolean = try {
        // Pick the write type from the characteristic's DECLARED capabilities: writing with
        // a response to a write-without-response characteristic (or vice versa) makes these
        // sensors terminate the link.
        val writeType = if (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        } else if (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }
        // Juggluco uses the deprecated 2-arg writeCharacteristic on ALL API levels; the
        // 3-arg replacement has OEM-specific quirks. Match the proven behaviour.
        @Suppress("DEPRECATION")
        characteristic.setValue(value)
        @Suppress("DEPRECATION")
        characteristic.writeType = writeType
        @Suppress("DEPRECATION")
        gatt.writeCharacteristic(characteristic)
    } catch (_: SecurityException) {
        false
    }

    companion object {
        val ADC_SERVICE_UUID: UUID = UUID.fromString("0000fde3-0000-1000-8000-00805f9b34fb")
        val BLE_LOGIN_UUID: UUID = UUID.fromString("0000f001-0000-1000-8000-00805f9b34fb")
        val COMPOSITE_DATA_UUID: UUID = UUID.fromString("0000f002-0000-1000-8000-00805f9b34fb")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        /** No GATT callback for this long → the stack wedged; restart the connection cycle. */
        const val WATCHDOG_MILLIS = 90_000L
    }
}
