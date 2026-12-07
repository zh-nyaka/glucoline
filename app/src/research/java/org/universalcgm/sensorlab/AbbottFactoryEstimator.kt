package org.universalcgm.sensorlab

import android.content.Context
import org.universalcgm.core.model.DiagnosticCategory
import org.universalcgm.core.model.DiagnosticEvent
import org.universalcgm.core.model.DiagnosticSeverity
import org.universalcgm.drivers.libre2abbott.AbbottBridge
import org.universalcgm.drivers.libre2abbott.LibreLinkLibrarySource
import org.universalcgm.drivers.libre2ble.Libre2BleDriver
import org.universalcgm.drivers.libre2ble.PacketEstimate
import java.io.File
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.launch

/**
 * Installs the Abbott factory-calibration estimator (drivers/libre2-abbott) into the
 * Libre 2 driver: with it, every decrypted stream packet / NFC FRAM scan is also fed to
 * Abbott's own `libDataProcessing.so`, and the resulting value (the same number
 * LibreLink displays) REPLACES the finger-stick estimate. When the bridge yields
 * nothing — not installed, no LibreLink, warm-up, rejected packet — the driver silently
 * falls back to the finger-stick path (the documented fallback order,
 * docs/KNOWN_LIMITATIONS.md).
 *
 * Inputs the bridge needs beyond the packet itself:
 * - the sensor UID — from the driver's provisioning record;
 * - the 6-byte patch info — read by the NFC sessions (`02 A1 07`) and persisted
 *   in SharedPreferences as hex (a new sensor's enable overwrites it);
 * - warm-up / wear — asked from the library once per patch info;
 * - the opaque algorithm state — persisted in filesDir, reset when the sensor
 *   (provisioning UID) changes.
 *
 * Calls happen on the GATT thread (per-minute packets): everything here is
 * fast, locked, and never throws — an exception in the estimator would only
 * cost one minute of finger-stick values, not the stream.
 */
object AbbottFactoryEstimator {

    private const val PREFS = "abbott_factory"
    private const val KEY_PATCH_INFO = "patch_info_hex"

    /**
     * Crash guard (owner report 2026-12-07): set to the app's versionName right BEFORE
     * the native open, cleared right after. A leftover value for THIS build means the
     * process died INSIDE `openLibrary` — a SIGSEGV no Kotlin catch can intercept — so
     * further installs in this build are skipped (a new build retries once). The app
     * then always opens and runs on the finger-stick fallback.
     */
    private const val KEY_OPEN_IN_PROGRESS = "open_in_progress"

    private val attempted = AtomicBoolean(false)
    private val installed = AtomicBoolean(false)

    /** Logged once: the estimators' native call failed (not every packet). */
    private val estimatorFailureLogged = AtomicBoolean(false)

    /** The diagnostic sink, captured at install time for the estimators' failure log. */
    @Volatile
    private var logEvent: ((org.universalcgm.core.model.DiagnosticEvent) -> Unit)? = null

    /** Single lock: the state blob is touched from the GATT and the NFC threads. */
    private val lock = Any()

    /** The algorithm state blob of the CURRENT sensor (null until the first packet). */
    private var state: ByteArray? = null

    /** The provisioning UID the [state] belongs to; a mismatch resets it. */
    private var stateUid: ByteArray? = null

    /** Patch info the warm-up/wear pair below was asked for. */
    private var timesPatchInfo: ByteArray? = null
    private var warmupMinutes: Int = Libre2BleDriver.WARMUP_MINUTES
    private var wearMinutes: Int = Libre2BleDriver.WEAR_LIMIT_MINUTES

    /**
     * Owner report 2026-12-07: the whole native chain was debugged live with adb —
     * the null JNIEnv (fixed), the mismatched RegisterNatives order (fixed: capture
     * by name), the PATH/libus.so anti-tamper requirement (fixed) — the library now
     * loads and initializes fully. ONE crash remains: SIGBUS at a deterministic
     * libDataProcessing+0x4e2991 inside processStream (an anti-tamper jump into a
     * mid-instruction address), which no Kotlin catch can intercept — the app crash-
     * loops on every stream packet. The factory path stays OFF (finger-stick
     * calibration, like the builds before 2026-12-02) until that last trap is
     * located. The version-keyed crash guard below then limits any repeat to ONE
     * crash per build.
     */
    private const val NATIVE_OPEN_ENABLED = false

    /**
     * Idempotent: extracts the library from the installed LibreLink, opens the bridge
     * and installs the estimators. Returns true when the factory path is already live.
     * Called from [Libre2Wiring.driver] (app start) and after every successful NFC
     * session (the patch info only exists after the first tap).
     *
     * Owner report 2026-12-07 (morning, «приложение не открывается»): the first build
     * whose manifest could SEE LibreLink reached Abbott's native init (unzip + dlopen +
     * JNI_OnLoad) on the MAIN thread inside Application.onCreate — a fault or a hang
     * there killed/froze every launch. Since then the app-start call runs the install
     * on a background dispatcher, and every Java-level failure is caught, logged as
     * `ble.abbott_install_failed` and retried at the next NFC tap.
     *
     * [synchronous] keeps the OLD behavior for the NFC-session callers (binder thread):
     * the scan that follows immediately wants the factory value, and that thread is
     * already off the UI.
     */
    fun install(container: AppContainer, driver: Libre2BleDriver, synchronous: Boolean = false): Boolean {
        if (installed.get()) return true
        if (!attempted.compareAndSet(false, true)) return false
        val app = Libre2Wiring.application ?: return false
        logEvent = { container.diagnosticLog.record(it) }
        if (!NATIVE_OPEN_ENABLED) {
            // One log per process, then silence: the report answers «почему заводских
            // значений нет» without spamming every NFC tap.
            container.diagnosticLog.record(
                DiagnosticEvent(
                    container.clock.instant(), DiagnosticCategory.BLE, DiagnosticSeverity.INFO,
                    "ble.abbott_disabled",
                    mapOf("reason" to "native_open_crash_2026_12_07"),
                ),
            )
            return false
        }
        if (synchronous) {
            installNow(container, driver)
            return installed.get()
        }
        container.appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            installNow(container, driver)
        }
        return false // not live yet; the estimators engage once installNow flips [installed]
    }

    /**
     * True when the last native open never finished IN THIS BUILD — the process died
     * mid-open (a leftover marker from an older build does not count: a new build
     * gets one fresh attempt). Checked by BOTH the async and the NFC-tap path: the
     * 11:46 build guarded only the async one, which is why every tap still crashed.
     *
     * The 2026-12-07 crash markers were written as BOOLEAN before the version-keyed
     * string existed; reading those threw ClassCastException and silently disabled
     * the whole path — any unreadable value is treated as "not stuck" and wiped.
     */
    private fun openCrashedInThisBuild(app: android.content.Context): Boolean =
        runCatching {
            app.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .getString(KEY_OPEN_IN_PROGRESS, null) == BuildConfig.VERSION_NAME
        }.getOrElse {
            app.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).edit()
                .remove(KEY_OPEN_IN_PROGRESS).apply()
            false
        }

    /** The actual extraction + native open; every path logs why it gave up. */
    private fun installNow(container: AppContainer, driver: Libre2BleDriver) {
        val app = Libre2Wiring.application ?: return
        val sink = container.diagnosticLog
        val clock = container.clock
        // BEFORE the try/finally that manages the marker: a skip must leave it intact.
        if (openCrashedInThisBuild(app)) {
            attempted.set(true) // no more retries in this build; a new build retries once
            sink.record(
                DiagnosticEvent(
                    clock.instant(), DiagnosticCategory.BLE, DiagnosticSeverity.WARNING,
                    "ble.abbott_install_skipped",
                    mapOf("reason" to "previous_open_crashed"),
                ),
            )
            return
        }
        try {
            val lib: File = LibreLinkLibrarySource.extract(app)
                ?: run {
                    // «visible» tells a visibility problem (empty — the manifest's <queries>
                    // is missing/not applied, so the package manager hides LibreLink) apart
                    // from a genuine missing library (packages seen, no .so inside).
                    sink.record(
                        DiagnosticEvent(
                            clock.instant(), DiagnosticCategory.BLE, DiagnosticSeverity.WARNING,
                            "ble.abbott_no_librelink",
                            mapOf(
                                "detail" to "libDataProcessing.so not found in any installed LibreLink APK",
                                "visible" to LibreLinkLibrarySource.visibleLibreLinkPackages(app)
                                    .joinToString(",") { it.packageName ?: "?" }.ifEmpty { "none" },
                            ),
                        ),
                    )
                    attempted.set(false) // a later LibreLink install should retry
                    return
                }
            val rc = run {
                // The marker is set INSIDE run so the finally-clear below can tell a
                // Java-level failure (cleared) from a process death mid-open (stuck).
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_OPEN_IN_PROGRESS, BuildConfig.VERSION_NAME).commit()
                AbbottBridge.openLibrary(lib.absolutePath)
            }
            if (rc != 0) {
                sink.record(
                    DiagnosticEvent(
                        clock.instant(), DiagnosticCategory.BLE, DiagnosticSeverity.WARNING,
                        "ble.abbott_open_failed",
                        mapOf("code" to rc.toString()),
                    ),
                )
                attempted.set(false)
                return
            }

            driver.setPacketEstimator { packet, sensorMinute, receivedAt ->
                estimateStream(driver, packet, sensorMinute, receivedAt)
            }
            driver.setScanEstimator { uid, fram, sensorMinute ->
                estimateScan(driver, uid, fram, sensorMinute)
            }
            installed.set(true)
            sink.record(
                DiagnosticEvent(
                    clock.instant(), DiagnosticCategory.BLE, DiagnosticSeverity.INFO,
                    "ble.abbott_factory_installed",
                    mapOf("lib" to lib.name),
                ),
            )
        } catch (t: Throwable) {
            // UnsatisfiedLinkError (missing/mismatched libabbottbridge.so), OOM, anything:
            // the factory path is a nice-to-have, never worth the app (owner 2026-12-07).
            attempted.set(false) // retry at the next NFC tap
            sink.record(
                DiagnosticEvent(
                    clock.instant(), DiagnosticCategory.BLE, DiagnosticSeverity.ERROR,
                    "ble.abbott_install_failed",
                    mapOf(
                        "error" to t::class.java.simpleName,
                        "detail" to (t.message ?: "").take(120),
                    ),
                ),
            )
        } finally {
            // A Java-level exit (success or caught) always clears the marker; only a
            // process death INSIDE the native open leaves it stuck for the guard above.
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .remove(KEY_OPEN_IN_PROGRESS).apply()
        }
    }

    /** Persists the patch info read during an NFC session (6 bytes, hex). */
    fun savePatchInfo(context: Context, patchInfo: ByteArray) {
        if (patchInfo.size != 6) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PATCH_INFO, patchInfo.joinToString("") { "%02x".format(it) })
            .apply()
    }

    // --------------------------------------------------------------- estimators

    /** Runs one native Abbott call; a Java-level failure = one logged fallback, never a crash. */
    private inline fun <T> guardedNative(block: () -> T?): T? =
        try {
            block()
        } catch (t: Throwable) {
            if (estimatorFailureLogged.compareAndSet(false, true)) {
                logEvent?.invoke(
                    DiagnosticEvent(
                        Instant.now(), DiagnosticCategory.BLE, DiagnosticSeverity.ERROR,
                        "ble.abbott_estimate_failed",
                        mapOf(
                            "error" to t::class.java.simpleName,
                            "detail" to (t.message ?: "").take(120),
                        ),
                    ),
                )
            }
            null
        }

    private fun estimateStream(
        driver: Libre2BleDriver,
        packet: ByteArray,
        sensorMinute: Int,
        receivedAt: Instant,
    ): PacketEstimate? {
        if (!installed.get()) return null
        synchronized(lock) {
            val inputs = inputs(driver) ?: return null
            val result = guardedNative {
                AbbottBridge.processStream(
                    uid = inputs.uid,
                    patchInfo = inputs.patchInfo,
                    packet = packet,
                    sensorStartEpochSec = receivedAt.epochSecond - 60L * sensorMinute,
                    nowEpochSec = receivedAt.epochSecond,
                    warmupMinutes = warmup(inputs.patchInfo),
                    wearMinutes = wear(),
                    state = currentState(inputs.uid),
                )
            } ?: return null
            acceptState(inputs.uid, result.newState)
            return result.toEstimate()
        }
    }

    private fun estimateScan(
        driver: Libre2BleDriver,
        uid: ByteArray,
        fram: ByteArray,
        sensorMinute: Int,
    ): PacketEstimate? {
        if (!installed.get()) return null
        synchronized(lock) {
            val inputs = inputs(driver, uid) ?: return null
            val now = Instant.now().epochSecond
            val result = guardedNative {
                AbbottBridge.processScan(
                    uid = inputs.uid,
                    patchInfo = inputs.patchInfo,
                    fram = fram,
                    sensorStartEpochSec = now - 60L * sensorMinute,
                    scanEpochSec = now,
                    warmupMinutes = warmup(inputs.patchInfo),
                    wearMinutes = wear(),
                    state = currentState(inputs.uid),
                )
            } ?: return null
            acceptState(inputs.uid, result.newState)
            return result.toEstimate()
        }
    }

    // --------------------------------------------------------------- inputs/state

    private class Inputs(val uid: ByteArray, val patchInfo: ByteArray)

    /** UID + patch info of the CURRENT sensor, or null when either is missing. */
    private fun inputs(driver: Libre2BleDriver, explicitUid: ByteArray? = null): Inputs? {
        val provisioningUid = driver.provisioningSnapshot()?.uid ?: explicitUid ?: return null
        val uid = explicitUid ?: provisioningUid
        val patchInfo = loadPatchInfo(driverContext()) ?: return null
        return Inputs(uid, patchInfo)
    }

    private fun driverContext(): Context? = Libre2Wiring.application

    private fun loadPatchInfo(context: Context?): ByteArray? {
        if (context == null) return null
        val hex = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PATCH_INFO, null) ?: return null
        if (hex.length != 12) return null
        return ByteArray(6) { i -> ((Character.digit(hex[2 * i], 16) shl 4) + Character.digit(hex[2 * i + 1], 16)).toByte() }
    }

    /** Warm-up minutes, refreshed from the library whenever the patch info changes. */
    private fun warmup(patchInfo: ByteArray): Int {
        if (!patchInfo.contentEquals(timesPatchInfo)) {
            val fromLib = AbbottBridge.patchTimeValues(patchInfo)
            if (fromLib != null && fromLib.size == 2) {
                warmupMinutes = fromLib[0]
                wearMinutes = fromLib[1]
            }
            timesPatchInfo = patchInfo.copyOf()
        }
        return warmupMinutes
    }

    private fun wear(): Int = wearMinutes

    /**
     * The current sensor's state blob: in-memory when the process already carries it,
     * otherwise restored from filesDir (process restart), null for a fresh sensor.
     */
    private fun currentState(uid: ByteArray): ByteArray? {
        if (stateUid != null && stateUid!!.contentEquals(uid)) return state
        val context = driverContext() ?: return null
        val file = stateFile(context, uid)
        state = if (file.isFile) {
            try {
                file.readBytes()
            } catch (_: java.io.IOException) {
                null
            }
        } else {
            null
        }
        stateUid = uid.copyOf()
        return state
    }

    private fun acceptState(uid: ByteArray, newState: ByteArray?) {
        stateUid = uid.copyOf()
        state = newState
        val context = driverContext() ?: return
        val file = stateFile(context, uid)
        try {
            if (newState == null) {
                file.delete()
            } else {
                file.parentFile?.mkdirs()
                file.writeBytes(newState)
            }
        } catch (_: java.io.IOException) {
            // The in-memory state stays valid for this process; only persistence failed.
        }
    }

    private fun stateFile(context: Context, uid: ByteArray): File =
        File(context.filesDir, "abbott_state_" + uid.joinToString("") { "%02x".format(it) } + ".bin")

    private fun org.universalcgm.drivers.libre2abbott.AbbottBridgeResult.toEstimate(): PacketEstimate? {
        if (!hasReading) return null
        return PacketEstimate(
            mgDl = glucoseMgDl.toDouble(),
            rateMgDlPerMin = if (rateMgDlPerMin.isNaN()) null else rateMgDlPerMin,
            source = "abbott",
        )
    }
}
