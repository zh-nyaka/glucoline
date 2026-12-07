package org.universalcgm.drivers.libre2ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothProfile
import java.util.concurrent.atomic.AtomicReference

/**
 * The Gen2 session's [BluetoothGattCallback]: drives the login handshake
 * ([Gen2BleHandshake]) over the login characteristic, then reassembles and decrypts the
 * composite-data frames. The connection/discovery/priority bookkeeping lives in
 * [GattConnectionCoordinator]; the watchdog in [GattWatchdog]; the phase reporting in
 * [StreamPhaseReporter].
 */
@SuppressLint("MissingPermission") // the caller checks BLUETOOTH_CONNECT before collecting
internal class Gen2GattSessionCallbacks(
    private val provisioning: SensorProvisioning,
    private val sensorKey: ByteArray,
    private val phases: StreamPhaseReporter,
    private val watchdog: GattWatchdog,
    private val connection: GattConnectionCoordinator,
    private val closeStream: () -> Unit,
) : BluetoothGattCallback() {
    private val handshake = AtomicReference<Gen2BleHandshake?>(null)
    private val assembler = BleFrameAssembler()
    private var gaveUpReconnect = false

    override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
        watchdog.pat()
        when (newState) {
            BluetoothProfile.STATE_CONNECTED -> connection.noteConnected(gatt)
            BluetoothProfile.STATE_DISCONNECTED -> {
                connection.noteDisconnected()
                // status 8 (supervision timeout — the sensor stopped responding at the
                // link level) is the owner's most common drop (2026-12-07 log); 19 (remote
                // terminated) is routine between frames; 147/133 are link failures.
                // Juggluco reconnects via gatt.connect(); we try it once (background
                // semantics suit the sensor's intermittent advertising), bounded by the
                // connect wait, then give the flow back to the driver's retry loop.
                if (!gaveUpReconnect && (status == 8 || status == 19 || status == 133 || status == 147)) {
                    gaveUpReconnect = true
                    val queued = try {
                        gatt.connect()
                    } catch (_: SecurityException) {
                        false
                    } catch (_: RuntimeException) {
                        false
                    }
                    if (queued) {
                        // 2026-12-07 (BLE retention debugging): the status code travels in
                        // the detail — the sensor's drop reason is the key datum.
                        phases.phase(Libre2StreamEvent.Phase.CLOSED, "reconnecting_status_$status")
                        // gatt.connect() is a background connect: silent until the
                        // sensor advertises again.
                        watchdog.waitForConnection()
                        return
                    }
                }
                phases.phase(Libre2StreamEvent.Phase.CLOSED, "status_$status")
                closeStream()
            }
        }
    }

    override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
        watchdog.pat()
        if (status != BluetoothGatt.GATT_SUCCESS) {
            phases.phase(Libre2StreamEvent.Phase.FAILED, "discover_$status")
            return
        }
        val login = GattCharacteristicIo.loginCharacteristic(gatt) ?: run {
            phases.phase(Libre2StreamEvent.Phase.FAILED, "login_characteristic_missing")
            return
        }
        val data = GattCharacteristicIo.dataCharacteristic(gatt) ?: run {
            phases.phase(Libre2StreamEvent.Phase.FAILED, "data_characteristic_missing")
            return
        }
        // Trace the declared capabilities: NOTIFY vs INDICATE decides the CCCD value,
        // WRITE vs WRITE_NO_RESPONSE decides the write type. Also list every other
        // characteristic of the service — a hidden one would change the protocol.
        val allChars = GattCharacteristicIo.service(gatt)?.characteristics.orEmpty().joinToString(",") {
            it.uuid.toString().substring(4, 8) + ":0x%02x".format(it.properties and 0xFF)
        }
        phases.phase(
            Libre2StreamEvent.Phase.AUTHENTICATING,
            "props_0x%02x_0x%02x[$allChars]".format(login.properties and 0xFF, data.properties and 0xFF),
        )
        handshake.set(
            Gen2BleHandshake(
                sensorKey = sensorKey,
                rootSlot = provisioning.rootSlot,
                provisioning = provisioning.provisioning,
            ),
        )
        phases.phase(Libre2StreamEvent.Phase.AUTHENTICATING, "subscribe_login")
        if (!gatt.setCharacteristicNotification(login, true) ||
            !GattCharacteristicIo.enableNotifications(gatt, login)
        ) {
            phases.phase(Libre2StreamEvent.Phase.FAILED, "login_cccd")
        } else {
            phases.phase(Libre2StreamEvent.Phase.AUTHENTICATING, "cccd_write")
        }
    }

    override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: android.bluetooth.BluetoothGattDescriptor, status: Int) {
        watchdog.pat()
        val session = handshake.get() ?: return
        if (status != BluetoothGatt.GATT_SUCCESS) {
            phases.phase(Libre2StreamEvent.Phase.FAILED, "cccd_$status")
            return
        }
        if (session.phase == Gen2BleHandshake.Phase.AWAIT_CHALLENGE) {
            val login = GattCharacteristicIo.loginCharacteristic(gatt) ?: return
            if (!GattCharacteristicIo.writeCharacteristic(gatt, login, session.startRequest())) {
                phases.phase(Libre2StreamEvent.Phase.FAILED, "write_challenge_request")
            }
        }
    }

    override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
        watchdog.pat()
        if (status != BluetoothGatt.GATT_SUCCESS) {
            phases.phase(Libre2StreamEvent.Phase.FAILED, "write_$status")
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
        watchdog.pat()
        val session = handshake.get() ?: return
        when {
            characteristic.uuid == GattCharacteristicIo.BLE_LOGIN_UUID -> onLoginNotification(gatt, session, value)
            characteristic.uuid == GattCharacteristicIo.COMPOSITE_DATA_UUID -> onDataNotification(session, value)
            else -> Unit
        }
    }

    private fun onLoginNotification(gatt: BluetoothGatt, session: Gen2BleHandshake, value: ByteArray) {
        when (session.phase) {
            Gen2BleHandshake.Phase.AWAIT_CHALLENGE -> {
                val request = session.onChallenge(value) ?: run {
                    phases.phase(Libre2StreamEvent.Phase.FAILED, session.failureReason)
                    return
                }
                val login = GattCharacteristicIo.loginCharacteristic(gatt) ?: return
                if (!GattCharacteristicIo.writeCharacteristic(gatt, login, request)) {
                    phases.phase(Libre2StreamEvent.Phase.FAILED, "write_auth_request")
                }
            }
            Gen2BleHandshake.Phase.AWAIT_RESPONSE -> {
                if (!session.onResponseFragment(value)) {
                    // false means "not authenticated (yet)": either a real
                    // failure (phase FAILED, reason set) or simply the FIRST of
                    // the 7+18 response fragments not completing the response.
                    // Only the former is a failure — emitting FAILED for the
                    // incomplete case poisoned the driver's retry loop after any
                    // routine disconnect (owner's overnight log 2026-11-26:
                    // status_8 at 00:45, then NO reconnect until a manual tap).
                    if (session.phase == Gen2BleHandshake.Phase.FAILED) {
                        phases.phase(Libre2StreamEvent.Phase.FAILED, session.failureReason)
                    }
                    return
                }
                phases.phase(Libre2StreamEvent.Phase.STREAMING)
                val data = GattCharacteristicIo.dataCharacteristic(gatt) ?: return
                if (!gatt.setCharacteristicNotification(data, true) ||
                    !GattCharacteristicIo.enableNotifications(gatt, data)
                ) {
                    phases.phase(Libre2StreamEvent.Phase.FAILED, "data_cccd")
                }
            }
            else -> Unit
        }
    }

    private fun onDataNotification(session: Gen2BleHandshake, value: ByteArray) {
        if (session.phase != Gen2BleHandshake.Phase.AUTHENTICATED) return
        val frame = assembler.offer(value) ?: return
        val plain = session.decryptPacket(frame)
        if (plain == null) {
            // Undecryptable frames are dropped; the count surfaces in
            // diagnostics, never as a measurement.
            phases.emit(Libre2StreamEvent.State(Libre2StreamEvent.Phase.STREAMING, "bad_frame"))
            return
        }
        val parsed = BleFrame.parse(plain)
        if (parsed == null) {
            // Decryption succeeded but the length/CRC check failed: same treatment —
            // the packet is not partially trusted.
            phases.emit(Libre2StreamEvent.State(Libre2StreamEvent.Phase.STREAMING, "bad_frame"))
            return
        }
        phases.emit(Libre2StreamEvent.Frame(parsed, plain))
    }
}
