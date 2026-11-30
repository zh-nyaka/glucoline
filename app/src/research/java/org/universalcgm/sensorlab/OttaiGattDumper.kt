package org.universalcgm.sensorlab

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.universalcgm.core.model.DiagnosticSeverity

/**
 * The Ottai probe's GATT half: connects to the MAC discovered over NFC, dumps the full
 * service/characteristic/descriptor table and reads every READ-able characteristic value.
 * READ-ONLY research — nothing is ever written to any characteristic. The dump streams into
 * [OttaiResearch.State.gatt] line by line; the final dump is logged once, under
 * sensitiveKeys (contains the sensor's MAC).
 */
@android.annotation.SuppressLint("MissingPermission") // entry points check BLUETOOTH_SCAN/CONNECT before any call
internal class OttaiGattDumper(
    private val appContext: Context,
    private val state: MutableStateFlow<OttaiResearch.State>,
    private val main: Handler,
    private val log: (DiagnosticSeverity, String, Map<String, String>, Set<String>) -> Unit,
    private val normalizeMac: (String?) -> String?,
) {
    @Volatile
    private var gatt: BluetoothGatt? = null

    @Volatile
    private var gattDump: StringBuilder? = null

    private val gattTimeout = Runnable { finish("gatt_timeout") }

    /** Connects to the state's MAC, dumps the service table and reads every READ-able value. */
    fun dump() {
        val ctx = appContext
        val mac = normalizeMac(state.value.mac)
        if (mac == null) {
            state.update { it.copy(error = "no_mac") }
            return
        }
        if (Build.VERSION.SDK_INT >= 31 && !granted(ctx, Manifest.permission.BLUETOOTH_CONNECT)) {
            state.update { it.copy(error = "no_permission") }
            return
        }
        val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (adapter == null || !adapter.isEnabled) {
            state.update { it.copy(error = "bluetooth_off") }
            return
        }
        val device = try {
            adapter.getRemoteDevice(mac)
        } catch (_: IllegalArgumentException) {
            state.update { it.copy(error = "bad_mac") }
            return
        }
        state.update { it.copy(busy = "gatt", gatt = "connect $mac…", error = null) }
        log(DiagnosticSeverity.INFO, "ottai.gatt_started", mapOf("mac" to mac), setOf("mac"))

        val dump = StringBuilder()
        gattDump = dump
        val readQueue = ArrayDeque<BluetoothGattCharacteristic>()
        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        dump.appendLine("connected (status=$status)")
                        post(dump)
                        g.discoverServices()
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        dump.appendLine("disconnected (status=$status)")
                        finish(null)
                    }
                }
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    dump.appendLine("service discovery failed: status=$status")
                    finish("discover_$status")
                    return
                }
                val services: List<BluetoothGattService> = g.services
                dump.appendLine("services: ${services.size}")
                for (svc in services) {
                    dump.appendLine("service ${svc.uuid}")
                    for (c in svc.characteristics) {
                        dump.appendLine("  char ${c.uuid}  props=${props(c)}")
                        for (d in c.descriptors) {
                            dump.appendLine("    desc ${d.uuid}")
                        }
                        if (c.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) {
                            readQueue.add(c)
                        }
                    }
                }
                dump.appendLine("readable characteristics: ${readQueue.size}")
                post(dump)
                readNext(g, readQueue, dump)
            }

            // API 33+: the value arrives as a parameter (gatt, characteristic, VALUE, status).
            override fun onCharacteristicRead(
                g: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray,
                status: Int,
            ) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    dump.appendLine("  read ${characteristic.uuid} = ${OttaiNdefDump.hex(value)}")
                } else {
                    dump.appendLine("  read ${characteristic.uuid} failed: status=$status")
                }
                post(dump)
                readNext(g, readQueue, dump)
            }

            // API < 33: the value sits in characteristic.value.
            @Suppress("DEPRECATION")
            @Deprecated("Deprecated in Java")
            override fun onCharacteristicRead(
                g: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int,
            ) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    @Suppress("DEPRECATION")
                    val v = characteristic.value
                    dump.appendLine("  read ${characteristic.uuid} = ${v?.let(OttaiNdefDump::hex) ?: "-"}")
                } else {
                    dump.appendLine("  read ${characteristic.uuid} failed: status=$status")
                }
                post(dump)
                readNext(g, readQueue, dump)
            }

            private fun readNext(g: BluetoothGatt, queue: ArrayDeque<BluetoothGattCharacteristic>, dump: StringBuilder) {
                val next = queue.removeFirstOrNull()
                if (next == null) {
                    dump.appendLine("done")
                    post(dump)
                    g.disconnect()
                    return
                }
                val ok = g.readCharacteristic(next)
                if (!ok) {
                    dump.appendLine("  read ${next.uuid} failed: request not issued")
                    post(dump)
                    readNext(g, queue, dump)
                }
            }
        }
        gatt = try {
            device.connectGatt(ctx, false, callback, BluetoothDevice.TRANSPORT_LE)
        } catch (_: SecurityException) {
            gattDump = null
            state.update { it.copy(busy = null, error = "no_permission") }
            log(DiagnosticSeverity.WARNING, "ottai.gatt_failed", mapOf("stage" to "no_permission"), emptySet())
            return
        } catch (_: IllegalArgumentException) {
            gattDump = null
            state.update { it.copy(busy = null, error = "bad_mac") }
            log(DiagnosticSeverity.WARNING, "ottai.gatt_failed", mapOf("stage" to "bad_mac"), emptySet())
            return
        }
        main.postDelayed(gattTimeout, GATT_TIMEOUT_MS)
    }

    /**
     * Close and finalize: called from the disconnect callback, the timeout or a hard error.
     * Idempotent ([gatt] guards); the final dump is logged once, under sensitiveKeys.
     */
    @Synchronized
    fun finish(stage: String?) {
        main.removeCallbacks(gattTimeout)
        val g = gatt ?: return
        gatt = null
        val dump = gattDump
        gattDump = null
        try {
            g.disconnect()
            g.close()
        } catch (_: Exception) {
        }
        if (dump == null) return
        val text = dump.toString()
        val services = Regex("services: (\\d+)").find(text)?.groupValues?.get(1) ?: "?"
        main.post { state.update { it.copy(busy = null, gatt = text.take(OttaiResearch.MAX_DUMP_CHARS)) } }
        log(
            if (stage == null) DiagnosticSeverity.INFO else DiagnosticSeverity.WARNING,
            if (stage == null) "ottai.gatt_done" else "ottai.gatt_failed",
            mapOf(
                "stage" to (stage ?: "ok"),
                "services" to services,
                "dump" to text.take(OttaiResearch.MAX_DUMP_CHARS),
            ),
            setOf("dump"),
        )
    }

    private fun post(dump: StringBuilder) {
        val text = dump.toString().take(OttaiResearch.MAX_DUMP_CHARS)
        main.post { state.update { s -> if (s.busy == "gatt") s.copy(gatt = text) else s } }
    }

    private fun props(c: BluetoothGattCharacteristic): String = buildString {
        if (c.properties and BluetoothGattCharacteristic.PROPERTY_BROADCAST != 0) append('B')
        if (c.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) append('R')
        if (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) append('w')
        if (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) append('W')
        if (c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) append('N')
        if (c.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) append('I')
        if (c.properties and BluetoothGattCharacteristic.PROPERTY_SIGNED_WRITE != 0) append('S')
        if (c.properties and BluetoothGattCharacteristic.PROPERTY_EXTENDED_PROPS != 0) append('E')
    }

    private fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private companion object {
        const val GATT_TIMEOUT_MS = 40_000L
    }
}
