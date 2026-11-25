package org.universalcgm.drivers.api

import org.universalcgm.core.model.Capability
import org.universalcgm.core.model.DriverMaturity
import org.universalcgm.core.model.MeasurementSource

/**
 * Holds the installed drivers and enforces the v0.1 safety policy at construction time,
 * so a misconfigured driver fails fast in tests instead of reaching a user.
 *
 * @param researchMode research builds only: (1) an EXPERIMENTAL driver may advertise the
 * data-yielding capabilities ([REQUIRE_VERIFIED]) that normally require
 * [DriverMaturity.VERIFIED], and (2) `ALERTS` is permitted for the Libre 2 research driver
 * (explicit owner decision 2026-11-25 — best-effort threshold alarms, not a medical alarm
 * system; see docs/PROTOCOL_RESEARCH.md and docs/KNOWN_LIMITATIONS.md). `ACTIVATION` stays
 * forbidden in every build; the standard app keeps the strict policy.
 */
class DriverRegistry(drivers: List<SensorDriver>, private val researchMode: Boolean = false) {
    val drivers: List<SensorDriver> = drivers.toList()

    init {
        val ids = drivers.map { it.descriptor.driverId }
        require(ids.size == ids.toSet().size) { "duplicate driver ids: $ids" }
        drivers.forEach { validate(it, researchMode) }
    }

    fun byId(id: String): SensorDriver? = drivers.firstOrNull { it.descriptor.driverId == id }

    companion object {
        /** Capabilities no build may advertise; `researchMode` relaxes only [ALERTS]. */
        val FORBIDDEN_IN_V01: Set<Capability> = setOf(Capability.ACTIVATION, Capability.ALERTS)

        /** Capabilities that yield real glucose data and therefore require a verified driver. */
        val REQUIRE_VERIFIED: Set<Capability> = setOf(Capability.NFC_READ, Capability.BLE_STREAM)

        fun validate(driver: SensorDriver, researchMode: Boolean = false) {
            val d = driver.descriptor
            val forbidden = d.capabilities intersect FORBIDDEN_IN_V01 -
                if (researchMode) setOf(Capability.ALERTS) else emptySet()
            require(forbidden.isEmpty()) { "${d.driverId} advertises forbidden capabilities $forbidden" }
            if (d.maturity != DriverMaturity.VERIFIED && !researchMode) {
                val unverified = d.capabilities intersect REQUIRE_VERIFIED
                require(unverified.isEmpty()) { "${d.driverId} is ${d.maturity} but advertises $unverified" }
            }
            when (d.maturity) {
                DriverMaturity.RESEARCH_PLACEHOLDER ->
                    require(d.capabilities.isEmpty() && d.producesSource == null) { "${d.driverId}: placeholders do nothing" }
                DriverMaturity.DIAGNOSTIC_ONLY ->
                    require(d.producesSource == null) { "${d.driverId}: diagnostic drivers produce no data" }
                DriverMaturity.SYNTHETIC ->
                    require(d.producesSource == MeasurementSource.DEMO) { "${d.driverId}: synthetic data must be DEMO" }
                DriverMaturity.EXPERIMENTAL, DriverMaturity.VERIFIED ->
                    require(d.producesSource == MeasurementSource.CGM) { "${d.driverId}: sensor drivers produce CGM" }
            }
        }
    }
}
