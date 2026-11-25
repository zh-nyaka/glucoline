package org.universalcgm.core.model

/**
 * Driver state. Research builds add [Streaming]: the Libre 2 BLE driver (research flavor only)
 * holds a live data connection while the stream is open. The standard build never sees it.
 */
sealed interface ConnectionState {
    data object Idle : ConnectionState
    data class Unavailable(val reason: UnavailableReason) : ConnectionState
    data object WaitingForTag : ConnectionState
    data class TagDetected(val compatibility: TagCompatibility) : ConnectionState

    /** Synthetic generator running (demo driver only). */
    data object GeneratingSynthetic : ConnectionState

    /** A live sensor data connection is open (Libre 2 BLE research driver only). */
    data class Streaming(val detail: String? = null) : ConnectionState

    data class Failed(val error: DriverError) : ConnectionState
}

enum class UnavailableReason { NO_HARDWARE, DISABLED, PERMISSION_DENIED, NOT_IMPLEMENTED }

/** Result of passive tag classification. Never a model or compatibility guarantee. */
enum class TagCompatibility {
    /** ISO 15693 (NfcV) tag with a UID format consistent with the Libre family. */
    ISO15693_LIBRE_LIKE,

    /** ISO 15693 tag, but UID does not match the expected manufacturer. */
    ISO15693_OTHER,

    /** Not an ISO 15693 tag (e.g. bank card, transit card). */
    NOT_ISO15693,
}

sealed interface DriverError {
    data object Timeout : DriverError
    data object HardwareMissing : DriverError
    data object Disabled : DriverError
    data class PermissionDenied(val permissions: List<String>) : DriverError
    data class Platform(val code: Int) : DriverError
    data class Unexpected(val kind: String) : DriverError
}
