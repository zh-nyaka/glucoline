package org.universalcgm.drivers.libre2abbott

import java.io.File

/**
 * Kotlin face of the native bridge to Abbott's `libDataProcessing.so`
 * (research build only).
 *
 * The native library `libabbottbridge.so` (built from
 * `src/main/cpp/`, an algorithmic port of Juggluco's jnisub.cpp + libre2.cpp,
 * GPL-3.0) dlopens Abbott's own binary — extracted on-device from the
 * installed LibreLink APK by [LibreLinkLibrarySource] — and calls its
 * `processScan`/`processStream` JNI entry points through a substitute JNI
 * environment, so no Abbott Java classes are needed. The output is the same
 * number LibreLink itself displays: the factory calibration of the sensor
 * (temperature-compensated, filtered, per-sensor coefficients).
 *
 * Contract:
 * - [openLibrary] once per process after [LibreLinkLibrarySource] produced
 *   the file; [closeLibrary] is optional.
 * - [state] blobs are per SENSOR: keep one, persist it, pass it to every
 *   call, replace it with [AbbottBridgeResult.newState]. Passing null starts
 *   fresh (warm-up readings until the algorithm rebuilds its state).
 * - All calls are serialized inside the bridge (the Abbott library is not
 *   thread-safe).
 * - The binary never ships with the app; the standard build has no native
 *   code at all (docs/PROTOCOL_RESEARCH.md, "Provenance log").
 */
object AbbottBridge {
    init {
        System.loadLibrary("abbottbridge")
    }

    /**
     * Opens Abbott's library. Error codes: 0 ok, 1 dlopen failed,
     * 2 symbols not resolved, 3 init failed, 4 already open, 5 out of memory.
     */
    external fun openLibrary(path: String): Int

    external fun closeLibrary()

    external fun isOpen(): Boolean

    /** Abbott's product family for the patch-info block (3 = Libre 2). */
    external fun productFamily(patchInfo: ByteArray): Int

    /** [warmupMinutes, wearMinutes] from the patch-info block, or null. */
    external fun patchTimeValues(patchInfo: ByteArray): IntArray?

    /**
     * Feeds ONE decrypted BLE stream packet (the reassembled GATT payload the
     * driver hands to its frame decoder) to the Abbott algorithm.
     *
     * @param uid sensor UID bytes (NFC UID / stream address identity)
     * @param patchInfo the sensor info block read during the NFC session
     * @param packet decrypted stream packet bytes
     * @param sensorStartEpochSec sensor activation time (sensorMinute anchors it)
     * @param nowEpochSec receive time of the packet
     * @param warmupMinutes from [patchTimeValues] (60 on Libre 2)
     * @param wearMinutes from [patchTimeValues] (14 days on Libre 2)
     * @param state the blob from the previous call for this sensor, or null
     */
    external fun processStream(
        uid: ByteArray,
        patchInfo: ByteArray,
        packet: ByteArray,
        sensorStartEpochSec: Long,
        nowEpochSec: Long,
        warmupMinutes: Int,
        wearMinutes: Int,
        state: ByteArray?,
    ): AbbottBridgeResult?

    /**
     * Feeds ONE decrypted NFC FRAM (344 bytes) to the Abbott algorithm —
     * the "instant scan" value.
     */
    external fun processScan(
        uid: ByteArray,
        patchInfo: ByteArray,
        fram: ByteArray,
        sensorStartEpochSec: Long,
        scanEpochSec: Long,
        warmupMinutes: Int,
        wearMinutes: Int,
        state: ByteArray?,
    ): AbbottBridgeResult?
}
