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

    private val attempted = AtomicBoolean(false)
    private val installed = AtomicBoolean(false)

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
     * Idempotent: extracts the library from the installed LibreLink, opens the bridge
     * and installs the estimators. Returns true when the factory path is live. Called
     * from [Libre2Wiring.driver] (app start) and after every successful NFC session
     * (the patch info only exists after the first tap).
     */
    fun install(container: AppContainer, driver: Libre2BleDriver): Boolean {
        if (installed.get()) return true
        if (!attempted.compareAndSet(false, true)) return false
        val app = Libre2Wiring.application ?: return false
        val sink = container.diagnosticLog
        val clock = container.clock

        val lib: File = LibreLinkLibrarySource.extract(app)
            ?: run {
                sink.record(
                    DiagnosticEvent(
                        clock.instant(), DiagnosticCategory.BLE, DiagnosticSeverity.WARNING,
                        "ble.abbott_no_librelink",
                        mapOf("detail" to "libDataProcessing.so not found in any installed LibreLink APK"),
                    ),
                )
                attempted.set(false) // a later LibreLink install should retry
                return false
            }
        val rc = AbbottBridge.openLibrary(lib.absolutePath)
        if (rc != 0) {
            sink.record(
                DiagnosticEvent(
                    clock.instant(), DiagnosticCategory.BLE, DiagnosticSeverity.WARNING,
                    "ble.abbott_open_failed",
                    mapOf("code" to rc.toString()),
                ),
            )
            attempted.set(false)
            return false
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
        return true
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

    private fun estimateStream(
        driver: Libre2BleDriver,
        packet: ByteArray,
        sensorMinute: Int,
        receivedAt: Instant,
    ): PacketEstimate? {
        if (!installed.get()) return null
        synchronized(lock) {
            val inputs = inputs(driver) ?: return null
            val result = AbbottBridge.processStream(
                uid = inputs.uid,
                patchInfo = inputs.patchInfo,
                packet = packet,
                sensorStartEpochSec = receivedAt.epochSecond - 60L * sensorMinute,
                nowEpochSec = receivedAt.epochSecond,
                warmupMinutes = warmup(inputs.patchInfo),
                wearMinutes = wear(),
                state = currentState(inputs.uid),
            )
            if (result == null) return null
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
            val result = AbbottBridge.processScan(
                uid = inputs.uid,
                patchInfo = inputs.patchInfo,
                fram = fram,
                sensorStartEpochSec = now - 60L * sensorMinute,
                scanEpochSec = now,
                warmupMinutes = warmup(inputs.patchInfo),
                wearMinutes = wear(),
                state = currentState(inputs.uid),
            )
            if (result == null) return null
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

    private fun wear(): Int = warmupMinutes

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
