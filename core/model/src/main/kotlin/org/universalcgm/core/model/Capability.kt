package org.universalcgm.core.model

/** Driver capabilities. A driver advertises only what is implemented and tested. */
enum class Capability {
    NFC_DISCOVERY,
    NFC_READ,
    ACTIVATION,
    BLE_STREAM,
    HISTORY,
    IMPORT,
    ALERTS,
}

enum class DriverMaturity {
    /** Nothing implemented; the entry exists to document research status. */
    RESEARCH_PLACEHOLDER,

    /** Passive detection only, produces no measurements. */
    DIAGNOSTIC_ONLY,

    /** Generates synthetic demo data only. */
    SYNTHETIC,

    /** Produces measurements that are not yet validated against a reference. */
    EXPERIMENTAL,

    /** Produces measurements validated on the listed variants. */
    VERIFIED,
}

enum class VerificationStatus { UNTESTED, PARTIALLY_TESTED, VERIFIED }

/** A regional/firmware variant of a sensor family. */
data class DeviceVariant(
    /** ISO 3166-1 alpha-2 market code, or "*" when unknown. */
    val region: String,
    val firmware: String?,
    val verification: VerificationStatus,
)

data class SensorDescriptor(
    val driverId: String,
    val family: String,
    val vendor: String,
    val maturity: DriverMaturity,
    val capabilities: Set<Capability>,
    val variants: List<DeviceVariant>,
    val producesSource: MeasurementSource?,
)
