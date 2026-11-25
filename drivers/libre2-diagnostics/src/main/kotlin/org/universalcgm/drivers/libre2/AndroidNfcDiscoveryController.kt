package org.universalcgm.drivers.libre2

import android.app.Activity
import android.content.Context
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.TagLostException
import android.nfc.tech.NfcV
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.universalcgm.core.model.DiagnosticCategory
import org.universalcgm.core.model.DiagnosticEvent
import org.universalcgm.core.model.DiagnosticSeverity
import org.universalcgm.core.model.DiagnosticSink
import org.universalcgm.core.model.Pseudonymizer
import org.universalcgm.core.model.TagCompatibility
import java.io.IOException
import java.lang.ref.WeakReference
import java.time.Clock
import java.time.Duration

/**
 * Android reader-mode implementation.
 *
 * Safety properties (docs/SECURITY_PRIVACY.md):
 * - Reader mode is enabled only while armed AND an activity is resumed; it is disabled in
 *   onPause, on detection, on timeout and on disarm.
 * - [NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK] stops Android from issuing NDEF read commands.
 * - By default the [Tag] is never connected: only data already cached by the NFC stack (tech
 *   list, UID, DSFID) is read, then dropped.
 * - Research builds ([researchCommandsEnabled]) may, when the user ticks it for one scan, send
 *   exactly one command — `02 A1 07` (read patch info) — through [GuardedNfcTransport], and only
 *   to a TI ISO 15693 tag. Every other command is refused by [NfcCommandPolicy].
 */
class AndroidNfcDiscoveryController(
    context: Context,
    private val pseudonymizer: Pseudonymizer,
    private val clock: Clock,
    private val sink: DiagnosticSink,
    private val mainScope: CoroutineScope,
    private val timeout: Duration = Duration.ofSeconds(60),
    private val researchCommandsEnabled: Boolean = false,
    /**
     * Stage B (research builds only): receives the discovered Libre-like tag so the Gen2
     * enable-streaming exchange can run on it. The hook owns the tag connection and must send
     * only policy-guarded bytes. Null (and therefore unreachable) in standard builds.
     */
    private val gen2EnableHook: ((Tag) -> Unit)? = null,
    /**
     * Research builds only: receives the discovered Libre-like tag for the authenticated FRAM
     * read — the instant NFC glucose scan. Null in standard builds.
     */
    private val gen2ReadHook: ((Tag) -> Unit)? = null,
) : NfcDiscoveryController {
    override val patchInfoSupported: Boolean get() = researchCommandsEnabled
    override val bleEnableSupported: Boolean get() = researchCommandsEnabled && gen2EnableHook != null
    override val nfcGlucoseReadSupported: Boolean get() = researchCommandsEnabled && gen2ReadHook != null

    @Volatile
    private var readPatchInfoThisScan = false

    @Volatile
    private var enableBleStreamingThisScan = false

    @Volatile
    private var readGlucoseThisScan = false
    private val adapter: NfcAdapter? = NfcAdapter.getDefaultAdapter(context.applicationContext)
    private val _state = MutableStateFlow<NfcDiscoveryState>(NfcDiscoveryState.Idle)
    override val state: StateFlow<NfcDiscoveryState> = _state.asStateFlow()

    private var activity: WeakReference<Activity>? = null
    private var readerEnabled = false
    private var timeoutJob: Job? = null

    init {
        refreshAvailability()
    }

    /** Call from Activity.onResume. */
    fun onResume(activity: Activity) {
        this.activity = WeakReference(activity)
        refreshAvailability()
    }

    /** Call from Activity.onPause: discovery never continues in the background. */
    fun onPause(activity: Activity) {
        if (_state.value is NfcDiscoveryState.Waiting) {
            log(DiagnosticSeverity.INFO, "nfc.stopped_on_background")
            dispatch(NfcEvent.Disarm)
        }
        disableReader(activity)
        this.activity = null
    }

    override fun refreshAvailability() {
        dispatch(NfcEvent.Availability(hasHardware = adapter != null, enabled = adapter?.isEnabled == true))
    }

    override fun arm(readPatchInfo: Boolean, enableBleStreaming: Boolean, readGlucose: Boolean) {
        readPatchInfoThisScan = readPatchInfo && researchCommandsEnabled
        enableBleStreamingThisScan = enableBleStreaming && researchCommandsEnabled && gen2EnableHook != null
        readGlucoseThisScan = readGlucose && researchCommandsEnabled && gen2ReadHook != null
        refreshAvailability()
        when (_state.value) {
            NfcDiscoveryState.NoHardware -> return log(DiagnosticSeverity.WARNING, "nfc.no_hardware")
            NfcDiscoveryState.Disabled -> return log(DiagnosticSeverity.WARNING, "nfc.disabled")
            else -> Unit
        }
        val current = activity?.get() ?: return log(DiagnosticSeverity.WARNING, "nfc.no_foreground_activity")
        dispatch(NfcEvent.Arm(clock.instant().plus(timeout)))
        enableReader(current)
        log(
            DiagnosticSeverity.INFO,
            "nfc.armed",
            mapOf(
                "timeout_s" to timeout.seconds.toString(),
                "read_patch_info" to readPatchInfoThisScan.toString(),
                "enable_ble_streaming" to enableBleStreamingThisScan.toString(),
                "read_glucose" to readGlucoseThisScan.toString(),
            ),
        )
        timeoutJob?.cancel()
        timeoutJob = mainScope.launch {
            delay(timeout.toMillis())
            if (_state.value is NfcDiscoveryState.Waiting) {
                dispatch(NfcEvent.Timeout)
                activity?.get()?.let { disableReader(it) }
                log(DiagnosticSeverity.INFO, "nfc.timeout")
            }
        }
    }

    override fun disarm() {
        timeoutJob?.cancel()
        if (_state.value is NfcDiscoveryState.Waiting) log(DiagnosticSeverity.INFO, "nfc.disarmed")
        dispatch(NfcEvent.Disarm)
        activity?.get()?.let { disableReader(it) }
    }

    private fun enableReader(activity: Activity) {
        val a = adapter ?: return
        val flags = NfcAdapter.FLAG_READER_NFC_A or
            NfcAdapter.FLAG_READER_NFC_B or
            NfcAdapter.FLAG_READER_NFC_F or
            NfcAdapter.FLAG_READER_NFC_V or
            NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK
        try {
            a.enableReaderMode(activity, ::onTagDiscovered, flags, null)
            readerEnabled = true
        } catch (e: IllegalStateException) {
            dispatch(NfcEvent.Failure("enable_reader_failed"))
            log(DiagnosticSeverity.ERROR, "nfc.enable_failed", mapOf("error" to e.javaClass.simpleName))
        }
    }

    private fun disableReader(activity: Activity) {
        if (!readerEnabled) return
        try {
            adapter?.disableReaderMode(activity)
        } catch (_: IllegalStateException) {
            // Activity already paused; the platform drops reader mode on pause anyway.
        }
        readerEnabled = false
    }

    /** Called on a binder thread. Reads only cached tag metadata. */
    private fun onTagDiscovered(tag: Tag) {
        val snapshot = try {
            TagClassifier.snapshot(
                techClassNames = tag.techList.toList(),
                id = tag.id ?: ByteArray(0),
                dsfId = NfcV.get(tag)?.dsfId?.toInt()?.and(0xFF),
                pseudonymizer = pseudonymizer,
            )
        } catch (e: RuntimeException) {
            mainScope.launch {
                dispatch(NfcEvent.Failure("snapshot_failed"))
                log(DiagnosticSeverity.ERROR, "nfc.snapshot_failed", mapOf("error" to e.javaClass.simpleName))
            }
            return
        }
        val patchInfo = when {
            readGlucoseThisScan && TagClassifier.classify(snapshot) == TagCompatibility.ISO15693_LIBRE_LIKE -> {
                readGlucoseThisScan = false // one session per armed scan
                gen2ReadHook?.invoke(tag)
                null // the hook reports its own result through the driver and the log
            }
            enableBleStreamingThisScan && TagClassifier.classify(snapshot) == TagCompatibility.ISO15693_LIBRE_LIKE -> {
                enableBleStreamingThisScan = false // one session per armed scan
                gen2EnableHook?.invoke(tag)
                null // the hook reports its own result through the driver and the log
            }
            readPatchInfoThisScan && TagClassifier.classify(snapshot) == TagCompatibility.ISO15693_LIBRE_LIKE -> {
                readPatchInfoThisScan = false // one command per armed scan
                readPatchInfo(tag)
            }
            else -> null
        }
        mainScope.launch {
            timeoutJob?.cancel()
            dispatch(NfcEvent.TagFound(snapshot, clock.instant(), patchInfo))
            activity?.get()?.let { disableReader(it) }
            val detected = _state.value as? NfcDiscoveryState.Detected ?: return@launch
            sink.record(
                DiagnosticEvent(
                    at = detected.at,
                    category = DiagnosticCategory.NFC,
                    severity = DiagnosticSeverity.INFO,
                    code = "nfc.tag_detected",
                    details = buildMap {
                        put("techs", snapshot.techs.joinToString("+"))
                        put("id_len", snapshot.idLength.toString())
                        snapshot.manufacturerCode?.let { put("ic_mfr", "0x%02X".format(it)) }
                        snapshot.dsfId?.let { put("dsfid", "0x%02X".format(it)) }
                        put("class", detected.compatibility.name)
                        put("tag", snapshot.pseudonym)
                    },
                    sensitiveKeys = setOf("tag"),
                ),
            )
            detected.patchInfo?.let { logPatchInfo(it) }
        }
    }

    /** Runs on the NFC binder thread. Exactly one allowlisted command; the tag is closed afterwards. */
    private fun readPatchInfo(tag: Tag): PatchInfoResult {
        val nfcV = NfcV.get(tag) ?: return PatchInfoResult.Failed("no_nfcv")
        return try {
            nfcV.connect()
            val guarded = GuardedNfcTransport(raw = { nfcV.transceive(it) })
            PatchInfoResult.parse(guarded.send(NfcCommandPolicy.READ_PATCH_INFO.toByteArray()))
        } catch (_: TagLostException) {
            PatchInfoResult.Failed("tag_lost")
        } catch (e: NfcCommandDeniedException) {
            PatchInfoResult.Failed("denied_" + e.reason)
        } catch (_: IOException) {
            PatchInfoResult.Failed("io")
        } finally {
            try {
                nfcV.close()
            } catch (_: IOException) {
                // already gone
            }
        }
    }

    private fun logPatchInfo(result: PatchInfoResult) {
        val (severity, details, sensitive) = when (result) {
            is PatchInfoResult.Ok -> Triple(
                DiagnosticSeverity.INFO,
                mapOf(
                    "product_code" to result.info.productCodeHex,
                    "family" to result.info.family.name,
                    "generation" to result.info.generation.toString(),
                    "security_gen" to (result.info.securityGeneration?.toString() ?: "?"),
                    "region" to result.info.region.name,
                    "unit_bytes" to result.info.unitBytesHex,
                ),
                setOf("unit_bytes"),
            )
            is PatchInfoResult.Unexpected -> Triple(
                DiagnosticSeverity.WARNING,
                mapOf("length" to result.length.toString(), "error_flag" to result.errorFlag.toString()),
                emptySet(),
            )
            is PatchInfoResult.Failed -> Triple(DiagnosticSeverity.WARNING, mapOf("error" to result.kind), emptySet())
        }
        sink.record(DiagnosticEvent(clock.instant(), DiagnosticCategory.NFC, severity, "nfc.patch_info", details, sensitive))
    }

    private fun dispatch(event: NfcEvent) {
        _state.value = NfcDiscoveryMachine.reduce(_state.value, event)
    }

    private fun log(severity: DiagnosticSeverity, code: String, details: Map<String, String> = emptyMap()) {
        sink.record(DiagnosticEvent(clock.instant(), DiagnosticCategory.NFC, severity, code, details))
    }
}
