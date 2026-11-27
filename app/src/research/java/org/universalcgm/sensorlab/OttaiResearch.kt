package org.universalcgm.sensorlab

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.annotation.SuppressLint
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.Ndef
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.universalcgm.core.model.DiagnosticCategory
import org.universalcgm.core.model.DiagnosticEvent
import org.universalcgm.core.model.DiagnosticSeverity
import org.universalcgm.core.model.DiagnosticSink
import java.lang.ref.WeakReference
import java.nio.charset.StandardCharsets
import java.time.Clock

/**
 * Ottai (and any other vendor) sensor probe — READ-ONLY research (owner request 2026-11-27).
 *
 * The vendor manuals (Syai/Ottai share one stack) describe the activation flow as:
 * NFC NDEF hands the transmitter MAC to the app, then a GATT stream carries glucose.
 * This tool replicates the READ halves of that flow without the vendor app or any account:
 *  1. NFC: reads the sensor's NDEF records (plus tech list / UID) — a passive tag read;
 *  2. BLE: scans (optionally filtered by the discovered MAC) and dumps raw advertisements;
 *  3. GATT: connects and dumps the full service/characteristic table + every readable
 *     characteristic value.
 * NOTHING is ever written — not to NFC, not to any characteristic. The reader-mode
 * registration is exclusive with the Libre controller's, so the two scans are armed one
 * at a time (the last armed wins; each disarms itself on tap/timeout).
 */
@SuppressLint("MissingPermission") // entry points check BLUETOOTH_SCAN/CONNECT before any call
internal object OttaiResearch {
    /** UI state. Dumps are raw technical text (hex); labels live in string resources. */
    data class State(
        /** Which probe is running: "ndef" | "ble" | "gatt". */
        val busy: String? = null,
        val ndef: String? = null,
        val mac: String? = null,
        val ble: String? = null,
        val gatt: String? = null,
        val error: String? = null,
    )

    private const val NFC_TIMEOUT_MS = 30_000L
    private const val BLE_TIMEOUT_MS = 15_000L
    private const val GATT_TIMEOUT_MS = 40_000L
    private const val MAX_DUMP_CHARS = 8_000

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val main = Handler(Looper.getMainLooper())
    private var appContext: Context? = null
    private var sink: DiagnosticSink? = null
    private var clock: Clock = Clock.systemUTC()

    // --- NFC ---
    private var nfcAdapter: NfcAdapter? = null
    private var activityRef: WeakReference<Activity>? = null
    private var readerEnabled = false
    private val nfcTimeout = Runnable {
        if (_state.value.busy == "ndef") {
            disarmReader()
            _state.update { it.copy(busy = null, error = "nfc_timeout") }
            log(DiagnosticSeverity.INFO, "ottai.ndef_timeout")
        }
    }

    // --- BLE ---
    private var scanCallback: ScanCallback? = null
    private val bleTimeout = Runnable { stopBleScan("timeout") }

    // --- GATT ---
    @Volatile
    private var gatt: BluetoothGatt? = null
    @Volatile
    private var gattDump: StringBuilder? = null
    private val gattTimeout = Runnable { finishGatt("gatt_timeout") }

    /** Idempotent wiring from the first composition (or any FlavorBle entry point). */
    fun ensure(container: AppContainer) {
        if (appContext != null) return
        appContext = container.appContext
        sink = container.diagnosticLog
        clock = container.clock
        nfcAdapter = NfcAdapter.getDefaultAdapter(container.appContext)
    }

    // ---------------------------------------------------------------- NFC

    fun onNfcResume(activity: Activity) {
        activityRef = WeakReference(activity)
    }

    fun onNfcPause(activity: Activity) {
        if (readerEnabled) {
            try {
                nfcAdapter?.disableReaderMode(activity)
            } catch (_: IllegalStateException) {
                // Activity already paused; the platform drops reader mode anyway.
            }
            readerEnabled = false
        }
        activityRef = null
    }

    /** Arm a 30-second window: hold the phone to ANY tag; the NDEF dump lands in [State.ndef]. */
    fun armNdef() {
        val a = nfcAdapter
        if (a == null || !a.isEnabled) {
            _state.update { it.copy(error = "nfc_off") }
            return
        }
        val activity = activityRef?.get()
        if (activity == null) {
            _state.update { it.copy(error = "no_activity") }
            return
        }
        _state.update { it.copy(busy = "ndef", ndef = null, error = null) }
        // No SKIP_NDEF_CHECK: the platform pre-reads NDEF, so cachedNdefMessage works
        // without ever connecting to the tag; the connected read below is the fallback.
        val flags = NfcAdapter.FLAG_READER_NFC_A or
            NfcAdapter.FLAG_READER_NFC_B or
            NfcAdapter.FLAG_READER_NFC_F or
            NfcAdapter.FLAG_READER_NFC_V
        try {
            a.enableReaderMode(activity, ::onTagDiscovered, flags, null)
            readerEnabled = true
            main.postDelayed(nfcTimeout, NFC_TIMEOUT_MS)
            log(DiagnosticSeverity.INFO, "ottai.ndef_armed", mapOf("timeout_s" to (NFC_TIMEOUT_MS / 1000).toString()))
        } catch (e: IllegalStateException) {
            _state.update { it.copy(busy = null, error = "enable_reader_failed") }
            log(DiagnosticSeverity.ERROR, "ottai.ndef_armed_failed", mapOf("error" to e.javaClass.simpleName))
        }
    }

    private fun disarmReader() {
        val activity = activityRef?.get() ?: return
        if (readerEnabled) {
            try {
                nfcAdapter?.disableReaderMode(activity)
            } catch (_: IllegalStateException) {
            }
            readerEnabled = false
        }
    }

    /** Reader-mode callback: NFC binder thread. */
    private fun onTagDiscovered(tag: Tag) {
        main.removeCallbacks(nfcTimeout)
        disarmReader()
        val techs = tag.techList.joinToString("+")
        val uid = tag.id?.let(::hex) ?: "-"
        val dump = StringBuilder()
        dump.appendLine("techs: $techs")
        dump.appendLine("uid: $uid")
        var mac: String? = null
        var recordCount = 0
        val ndef = Ndef.get(tag)
        if (ndef == null) {
            dump.appendLine("NDEF: no NDEF tech")
        } else {
            try {
                dump.appendLine("NDEF type=${ndef.type} max=${ndef.maxSize}B writable=${ndef.isWritable}")
                var msg: NdefMessage? = null
                try {
                    // Zero-connection path: the message cached by the NFC stack at discovery.
                    msg = ndef.cachedNdefMessage
                } catch (_: Exception) {
                }
                if (msg == null || msg.records.isEmpty()) {
                    try {
                        ndef.connect()
                        msg = ndef.ndefMessage
                        ndef.close()
                    } catch (e: Exception) {
                        dump.appendLine("connected read failed: ${e.javaClass.simpleName}")
                    }
                }
                if (msg == null || msg.records.isEmpty()) {
                    dump.appendLine("NDEF: empty")
                } else {
                    recordCount = msg.records.size
                    mac = dumpRecords(msg, dump)
                }
            } catch (e: Exception) {
                dump.appendLine("NDEF error: ${e.javaClass.simpleName}")
            }
        }
        val text = dump.toString().take(MAX_DUMP_CHARS)
        val foundMac = mac
        val count = recordCount
        main.post {
            _state.update { s -> s.copy(busy = null, ndef = text, mac = foundMac ?: s.mac, error = null) }
        }
        log(
            DiagnosticSeverity.INFO,
            "ottai.ndef_read",
            mapOf(
                "techs" to techs,
                "records" to count.toString(),
                "mac" to (foundMac ?: "-"),
                "uid" to uid,
                "dump" to text,
            ),
            sensitiveKeys = setOf("uid", "mac", "dump"),
        )
    }

    /** Human-readable + hex dump of every record; returns a MAC candidate if any. */
    private fun dumpRecords(msg: NdefMessage, out: StringBuilder): String? {
        var mac: String? = null
        out.appendLine("records: ${msg.records.size}")
        for ((i, r) in msg.records.withIndex()) {
            val type = r.type?.toString(StandardCharsets.ISO_8859_1) ?: ""
            out.appendLine("[$i] tnf=${r.tnf} type=\"$type\" len=${r.payload?.size ?: 0}")
            val payload = r.payload
            if (payload != null) {
                out.appendLine("[$i] hex: ${hex(payload)}")
                decodeText(r)?.let { text ->
                    out.appendLine("[$i] text: $text")
                    if (mac == null) mac = extractMac(text)
                }
                if (mac == null && payload.size == 6) {
                    // A bare 6-byte payload is a plausible raw MAC.
                    val candidate = payload.joinToString(":") { "%02X".format(it) }
                    out.appendLine("[$i] mac?: $candidate")
                    mac = candidate
                }
            }
        }
        return mac
    }

    private fun decodeText(r: NdefRecord): String? {
        val p = r.payload ?: return null
        if (p.isEmpty()) return null
        if (r.tnf == NdefRecord.TNF_WELL_KNOWN && r.type.contentEquals("T".toByteArray())) {
            val status = p[0].toInt() and 0xFF
            val langLen = status and 0x3F
            val charset = if (status and 0x80 != 0) StandardCharsets.UTF_16 else StandardCharsets.UTF_8
            if (p.size <= 1 + langLen) return null
            return String(p, 1 + langLen, p.size - 1 - langLen, charset)
        }
        if (r.tnf == NdefRecord.TNF_WELL_KNOWN && r.type.contentEquals("U".toByteArray())) {
            return String(p, 1, p.size - 1, StandardCharsets.UTF_8)
        }
        if (r.tnf == NdefRecord.TNF_MIME_MEDIA || r.tnf == NdefRecord.TNF_ABSOLUTE_URI) {
            val s = p.toString(StandardCharsets.ISO_8859_1)
            return if (s.chars().allMatch { it in 32..126 }) s else null
        }
        return null
    }

    private val macRegex = Regex("(?:[0-9A-Fa-f]{2}[:\\- ]){5}[0-9A-Fa-f]{2}")

    private fun extractMac(text: String): String? =
        macRegex.find(text)?.value?.replace(Regex("[:\\- ]"), ":")

    // ---------------------------------------------------------------- BLE

    /** 15-second scan. Filtered by [State.mac] when present; otherwise dumps everything found. */
    fun startBleScan() {
        val ctx = appContext ?: return
        val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        val scanner = adapter?.bluetoothLeScanner
        if (adapter == null || !adapter.isEnabled || scanner == null) {
            _state.update { it.copy(error = "bluetooth_off") }
            return
        }
        if (Build.VERSION.SDK_INT >= 31 && !granted(ctx, Manifest.permission.BLUETOOTH_SCAN)) {
            _state.update { it.copy(error = "no_permission") }
            return
        }
        val mac = normalizeMac(_state.value.mac)
        _state.update { it.copy(busy = "ble", ble = null, error = null) }
        val filters = mac?.let { listOf(ScanFilter.Builder().setDeviceAddress(it).build()) } ?: emptyList()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        val lines = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                @Suppress("DEPRECATION")
                val adv = result.scanRecord?.bytes?.let(::hex)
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
                    _state.update { it.copy(ble = lines.joinToString("\n")) }
                }
            }

            override fun onScanFailed(errorCode: Int) {
                scanCallback = null
                _state.update { it.copy(busy = null, error = "scan_failed_$errorCode") }
                log(DiagnosticSeverity.WARNING, "ottai.ble_scan_failed", mapOf("error_code" to errorCode.toString()))
            }
        }
        scanCallback = cb
        try {
            scanner.startScan(filters, settings, cb)
        } catch (_: SecurityException) {
            scanCallback = null
            _state.update { it.copy(busy = null, error = "no_permission") }
            return
        }
        main.postDelayed(bleTimeout, BLE_TIMEOUT_MS)
        log(DiagnosticSeverity.INFO, "ottai.ble_scan_started", mapOf("mac_filter" to (mac ?: "any")))
    }

    private fun stopBleScan(reason: String) {
        main.removeCallbacks(bleTimeout)
        val cb = scanCallback ?: return
        scanCallback = null
        val ctx = appContext ?: return
        val scanner = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)
            ?.adapter?.bluetoothLeScanner
        try {
            scanner?.stopScan(cb)
        } catch (_: Exception) {
        }
        if (_state.value.busy == "ble") {
            val found = _state.value.ble?.lines()?.size ?: 0
            val dump = _state.value.ble ?: ""
            _state.update { it.copy(busy = null) }
            log(
                DiagnosticSeverity.INFO,
                "ottai.ble_scan_stopped",
                mapOf(
                    "reason" to reason,
                    "found" to found.toString(),
                    "dump" to dump.take(MAX_DUMP_CHARS),
                ),
                sensitiveKeys = setOf("dump"),
            )
        }
    }

    // ---------------------------------------------------------------- GATT

    /** Connects to [State.mac], dumps the service table and reads every READ-able value. */
    fun dumpGatt() {
        val ctx = appContext ?: return
        val mac = normalizeMac(_state.value.mac)
        if (mac == null) {
            _state.update { it.copy(error = "no_mac") }
            return
        }
        if (Build.VERSION.SDK_INT >= 31 && !granted(ctx, Manifest.permission.BLUETOOTH_CONNECT)) {
            _state.update { it.copy(error = "no_permission") }
            return
        }
        val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (adapter == null || !adapter.isEnabled) {
            _state.update { it.copy(error = "bluetooth_off") }
            return
        }
        val device = try {
            adapter.getRemoteDevice(mac)
        } catch (_: IllegalArgumentException) {
            _state.update { it.copy(error = "bad_mac") }
            return
        }
        _state.update { it.copy(busy = "gatt", gatt = "connect $mac…", error = null) }
        log(DiagnosticSeverity.INFO, "ottai.gatt_started", mapOf("mac" to mac), sensitiveKeys = setOf("mac"))

        val dump = StringBuilder()
        gattDump = dump
        val readQueue = ArrayDeque<BluetoothGattCharacteristic>()
        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        dump.appendLine("connected (status=$status)")
                        postGatt(dump)
                        g.discoverServices()
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        dump.appendLine("disconnected (status=$status)")
                        finishGatt(null)
                    }
                }
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    dump.appendLine("service discovery failed: status=$status")
                    finishGatt("discover_$status")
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
                postGatt(dump)
                readNext(g)
            }

            // API 33+: the value arrives as a parameter (gatt, characteristic, VALUE, status).
            override fun onCharacteristicRead(
                g: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray,
                status: Int,
            ) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    dump.appendLine("  read ${characteristic.uuid} = ${hex(value)}")
                } else {
                    dump.appendLine("  read ${characteristic.uuid} failed: status=$status")
                }
                postGatt(dump)
                readNext(g)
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
                    dump.appendLine("  read ${characteristic.uuid} = ${v?.let(::hex) ?: "-"}")
                } else {
                    dump.appendLine("  read ${characteristic.uuid} failed: status=$status")
                }
                postGatt(dump)
                readNext(g)
            }

            private fun readNext(g: BluetoothGatt) {
                val next = readQueue.removeFirstOrNull()
                if (next == null) {
                    dump.appendLine("done")
                    postGatt(dump)
                    g.disconnect()
                    return
                }
                val ok = g.readCharacteristic(next)
                if (!ok) {
                    dump.appendLine("  read ${next.uuid} failed: request not issued")
                    postGatt(dump)
                    readNext(g)
                }
            }
        }
        gatt = try {
            device.connectGatt(ctx, false, callback, BluetoothDevice.TRANSPORT_LE)
        } catch (_: SecurityException) {
            gattDump = null
            _state.update { it.copy(busy = null, error = "no_permission") }
            log(DiagnosticSeverity.WARNING, "ottai.gatt_failed", mapOf("stage" to "no_permission"))
            return
        } catch (_: IllegalArgumentException) {
            gattDump = null
            _state.update { it.copy(busy = null, error = "bad_mac") }
            log(DiagnosticSeverity.WARNING, "ottai.gatt_failed", mapOf("stage" to "bad_mac"))
            return
        }
        main.postDelayed(gattTimeout, GATT_TIMEOUT_MS)
    }

    /**
     * Close and finalize: called from the disconnect callback, the timeout or a hard error.
     * Idempotent ([gatt] guards); the final dump is logged once, under sensitiveKeys.
     */
    @Synchronized
    private fun finishGatt(stage: String?) {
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
        main.post { _state.update { it.copy(busy = null, gatt = text.take(MAX_DUMP_CHARS)) } }
        log(
            if (stage == null) DiagnosticSeverity.INFO else DiagnosticSeverity.WARNING,
            if (stage == null) "ottai.gatt_done" else "ottai.gatt_failed",
            mapOf(
                "stage" to (stage ?: "ok"),
                "services" to services,
                "dump" to text.take(MAX_DUMP_CHARS),
            ),
            sensitiveKeys = setOf("dump"),
        )
    }

    private fun postGatt(dump: StringBuilder) {
        val text = dump.toString().take(MAX_DUMP_CHARS)
        main.post { _state.update { s -> if (s.busy == "gatt") s.copy(gatt = text) else s } }
    }

    // ---------------------------------------------------------------- shared

    fun setMac(value: String) {
        _state.update { it.copy(mac = value.trim()) }
    }

    /** Lowercase hex — one place for the stdlib opt-in. */
    @OptIn(kotlin.ExperimentalStdlibApi::class)
    private fun hex(bytes: ByteArray): String = bytes.toHexString()

    private fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun normalizeMac(raw: String?): String? {
        val cleaned = raw?.replace(Regex("[:\\s\\-]"), "") ?: return null
        if (cleaned.length != 12) return null
        if (!cleaned.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) return null
        return Regex("([0-9A-Fa-f]{2})").findAll(cleaned)
            .joinToString(":") { it.value.uppercase() }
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

    private fun log(
        severity: DiagnosticSeverity,
        code: String,
        details: Map<String, String> = emptyMap(),
        sensitiveKeys: Set<String> = emptySet(),
    ) {
        val sink = this.sink ?: return
        sink.record(
            DiagnosticEvent(
                at = clock.instant(),
                category = if (code.startsWith("ottai.ndef")) DiagnosticCategory.NFC else DiagnosticCategory.BLE,
                severity = severity,
                code = code,
                details = details,
                sensitiveKeys = sensitiveKeys,
            ),
        )
    }
}

/** The «Ottai — исследование» block in Настройки → Диабет (research builds only). */
@Composable
internal fun OttaiResearchSection(container: AppContainer) {
    OttaiResearch.ensure(container)
    val state by OttaiResearch.state.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        HorizontalDivider()
        Text(
            stringResource(R.string.ottai_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        Button(
            onClick = { OttaiResearch.armNdef() },
            enabled = state.busy == null,
        ) {
            Text(stringResource(R.string.ottai_read_ndef))
        }
        if (state.busy == "ndef") {
            Text(stringResource(R.string.ottai_ndef_busy), style = MaterialTheme.typography.bodySmall)
        }
        DumpBlock(state.ndef)

        var macInput by remember { mutableStateOf("") }
        LaunchedEffect(state.mac) { macInput = state.mac ?: "" }
        OutlinedTextField(
            value = macInput,
            onValueChange = {
                macInput = it
                OttaiResearch.setMac(it)
            },
            label = { Text(stringResource(R.string.ottai_mac_label)) },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedButton(
            onClick = { OttaiResearch.startBleScan() },
            enabled = state.busy == null,
        ) {
            Text(stringResource(R.string.ottai_scan_ble))
        }
        if (state.busy == "ble") {
            Text(stringResource(R.string.ottai_ble_busy), style = MaterialTheme.typography.bodySmall)
        }
        DumpBlock(state.ble)

        OutlinedButton(
            onClick = { OttaiResearch.dumpGatt() },
            enabled = state.busy == null,
        ) {
            Text(stringResource(R.string.ottai_dump_gatt))
        }
        if (state.busy == "gatt") {
            Text(stringResource(R.string.ottai_gatt_busy), style = MaterialTheme.typography.bodySmall)
        }
        DumpBlock(state.gatt)

        state.error?.let { code ->
            Text(
                ottaiErrorText(code),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

/** Monospace, scrollable dump block — height-capped so three of them fit on one screen. */
@Composable
private fun DumpBlock(text: String?) {
    if (text == null) return
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        fontFamily = FontFamily.Monospace,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 180.dp)
            .verticalScroll(rememberScrollState()),
    )
}

@Composable
private fun ottaiErrorText(code: String): String = when (code) {
    "nfc_timeout" -> stringResource(R.string.ottai_err_nfc_timeout)
    "nfc_off", "no_activity", "enable_reader_failed" -> stringResource(R.string.ottai_err_nfc_off)
    "bluetooth_off" -> stringResource(R.string.ottai_err_bt_off)
    "no_permission" -> stringResource(R.string.ottai_err_permission)
    "no_mac" -> stringResource(R.string.ottai_err_no_mac)
    "bad_mac" -> stringResource(R.string.ottai_err_bad_mac)
    else -> code
}
