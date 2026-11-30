package org.universalcgm.sensorlab

import android.app.Activity
import android.content.Context
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.universalcgm.core.model.DiagnosticCategory
import org.universalcgm.core.model.DiagnosticEvent
import org.universalcgm.core.model.DiagnosticSeverity
import org.universalcgm.core.model.DiagnosticSink
import java.lang.ref.WeakReference
import java.time.Clock

/**
 * Ottai (and any other vendor) sensor probe — READ-ONLY research (owner request 2026-11-27).
 *
 * The vendor manuals (Syai/Ottai share one stack) describe the activation flow as: NFC NDEF
 * hands the transmitter MAC to the app, then a GATT stream carries glucose. This tool
 * replicates the READ halves of that flow without the vendor app or any account:
 *  1. NFC: reads the sensor's NDEF records (plus tech list / UID) — a passive tag read;
 *  2. BLE: scans (optionally filtered by the discovered MAC) and dumps raw advertisements;
 *  3. GATT: connects and dumps the full service/characteristic table + every readable
 *     characteristic value.
 * NOTHING is ever written — not to NFC, not to any characteristic. The reader-mode
 * registration is exclusive with the Libre controller's, so the two scans are armed one at
 * a time (the last armed wins; each disarms itself on tap/timeout).
 *
 * This object is the coordinator ([SRP]): state, the NFC reader-mode lifecycle and the
 * shared log; the read/dump/scan/connect engines live in [OttaiTagReader], [OttaiNdefDump],
 * [OttaiBleScanner] and [OttaiGattDumper]; the UI in [OttaiResearchSection].
 */
@android.annotation.SuppressLint("MissingPermission") // entry points check BLUETOOTH_SCAN/CONNECT before any call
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

    internal const val MAX_DUMP_CHARS = 8_000
    private const val NFC_TIMEOUT_MS = 30_000L

    internal val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val main = Handler(Looper.getMainLooper())
    private var appContext: Context? = null
    private var sink: DiagnosticSink? = null
    private var clock: Clock = Clock.systemUTC()

    private var bleScanner: OttaiBleScanner? = null
    private var gattDumper: OttaiGattDumper? = null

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

    /** Idempotent wiring from the first composition (or any FlavorBle entry point). */
    fun ensure(container: AppContainer) {
        if (appContext != null) return
        appContext = container.appContext
        sink = container.diagnosticLog
        clock = container.clock
        nfcAdapter = NfcAdapter.getDefaultAdapter(container.appContext)
        bleScanner = OttaiBleScanner(container.appContext, _state, main, ::log, ::normalizeMac)
        gattDumper = OttaiGattDumper(container.appContext, _state, main, ::log, ::normalizeMac)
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
        val r = OttaiTagReader.read(tag, MAX_DUMP_CHARS)
        main.post {
            _state.update { s -> s.copy(busy = null, ndef = r.text, mac = r.mac ?: s.mac, error = null) }
        }
        log(
            DiagnosticSeverity.INFO,
            "ottai.ndef_read",
            mapOf(
                "techs" to r.techs,
                "records" to r.records.toString(),
                "mac" to (r.mac ?: "-"),
                "uid" to r.uid,
                "dump" to r.text,
            ),
            sensitiveKeys = setOf("uid", "mac", "dump"),
        )
    }

    // ---------------------------------------------------------------- BLE & GATT

    /** 15-second scan — see [OttaiBleScanner.start]. */
    fun startBleScan() {
        bleScanner?.start()
    }

    /** Connect and dump the GATT table — see [OttaiGattDumper.dump]. */
    fun dumpGatt() {
        gattDumper?.dump()
    }

    // ---------------------------------------------------------------- shared

    fun setMac(value: String) {
        _state.update { it.copy(mac = value.trim()) }
    }

    private fun normalizeMac(raw: String?): String? {
        val cleaned = raw?.replace(Regex("[:\\s\\-]"), "") ?: return null
        if (cleaned.length != 12) return null
        if (!cleaned.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) return null
        return Regex("([0-9A-Fa-f]{2})").findAll(cleaned)
            .joinToString(":") { it.value.uppercase() }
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
