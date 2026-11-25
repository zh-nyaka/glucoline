package org.universalcgm.features.sensorlab.ble

import kotlinx.coroutines.flow.Flow
import org.universalcgm.core.model.Pseudonymizer
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** What the platform hands us. Lives only in memory long enough to be sanitised. */
data class RawAdvertisement(
    val address: String,
    val name: String?,
    val rssi: Int,
    val serviceUuids: List<UUID>,
    val manufacturerIds: List<Int>,
)

/** What the UI and logs may see. */
data class SanitizedBleDevice(
    val pseudonym: String,
    /** Allow-listed vendor prefix (e.g. "ABBOTT…") or null when the name is hidden/absent. */
    val displayName: String?,
    val hadName: Boolean,
    val rssi: Int,
    val services: List<String>,
    val manufacturerIds: List<String>,
    val lastSeen: Instant,
)

class BleSanitizer(private val pseudonymizer: Pseudonymizer) {
    fun sanitize(raw: RawAdvertisement, at: Instant) = SanitizedBleDevice(
        pseudonym = pseudonymizer.pseudonym("ble", raw.address.uppercase().toByteArray()),
        displayName = raw.name?.let(::maskName),
        hadName = !raw.name.isNullOrBlank(),
        rssi = raw.rssi,
        services = raw.serviceUuids.map(::formatUuid).distinct().sorted(),
        manufacturerIds = raw.manufacturerIds.distinct().sorted().map { "0x%04X".format(it) },
        lastSeen = at,
    )

    companion object {
        /**
         * Device names can contain personal names ("Ivan's phone") or sensor serial numbers.
         * Only an allow-listed vendor prefix is shown; everything after it is masked. Being on
         * this list does NOT mean a device is supported.
         */
        val VENDOR_PREFIXES = listOf("ABBOTT", "DXCM", "Dexcom", "Ottai", "OTTAI")

        fun maskName(name: String): String? {
            val prefix = VENDOR_PREFIXES.firstOrNull { name.startsWith(it, ignoreCase = true) } ?: return null
            return if (name.length > prefix.length) "$prefix…" else prefix
        }

        private val BASE_SUFFIX = "-0000-1000-8000-00805f9b34fb"

        /** 16-bit SIG-assigned UUIDs shown short ("0xFDE3"), vendor UUIDs in full. */
        fun formatUuid(u: UUID): String {
            val s = u.toString().lowercase()
            return if (s.startsWith("0000") && s.endsWith(BASE_SUFFIX)) "0x" + s.substring(4, 8).uppercase() else s
        }
    }
}

/**
 * Android silently returns no results if an app starts more than 5 scans in 30 s. We stay
 * below that limit and tell the user how long to wait instead of failing silently.
 */
class ScanRateLimiter(
    private val maxStarts: Int = 4,
    private val window: Duration = Duration.ofSeconds(30),
) {
    private val starts = ArrayDeque<Instant>()

    /** Returns null if allowed (and records the start), otherwise how long to wait. */
    fun tryAcquire(now: Instant): Duration? {
        while (starts.isNotEmpty() && Duration.between(starts.first(), now) >= window) starts.removeFirst()
        if (starts.size >= maxStarts) return Duration.between(now, starts.first().plus(window))
        starts.addLast(now)
        return null
    }
}

sealed interface BleScanState {
    data object Unsupported : BleScanState
    data class PermissionRequired(val permissions: List<String>) : BleScanState
    data object BluetoothOff : BleScanState

    /** Android 8–11 return no scan results while system location is off. */
    data object LocationServicesOff : BleScanState
    data object Ready : BleScanState
    data class Scanning(val until: Instant) : BleScanState
    data class Throttled(val retryAfterSeconds: Long) : BleScanState
    data class Completed(val deviceCount: Int, val stoppedByUser: Boolean) : BleScanState
    data class Failed(val code: Int) : BleScanState

    val canStart: Boolean get() = this is Ready || this is Completed || this is Throttled || this is Failed
}

interface BleEnvironment {
    val isSupported: Boolean
    val isEnabled: Boolean
    val missingPermissions: List<String>
    val locationServicesRequiredButOff: Boolean
}

class BleScanFailed(val code: Int) : Exception("BLE scan failed: $code")

/** Cold flow: collecting starts a scan, cancelling stops it. */
interface BleScanner {
    fun scan(): Flow<RawAdvertisement>
}
