package org.universalcgm.drivers.ottai

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import org.universalcgm.core.model.Capability
import org.universalcgm.core.model.ConnectionState
import org.universalcgm.core.model.DeviceVariant
import org.universalcgm.core.model.DriverMaturity
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.SensorDescriptor
import org.universalcgm.core.model.UnavailableReason
import org.universalcgm.core.model.VerificationStatus
import org.universalcgm.drivers.api.BaseSensorDriver
import org.universalcgm.drivers.api.CheckStatus
import org.universalcgm.drivers.api.DiagnosticCheck
import org.universalcgm.drivers.api.DiagnosticReport
import org.universalcgm.drivers.api.DriverResult
import java.time.Clock

/**
 * Research placeholder for Ottai sensors. The exact model, transport and protocol are not
 * yet identified (docs/PROTOCOL_RESEARCH.md), so the driver advertises no capabilities and
 * performs no I/O. There is intentionally no pairing or scanning code here.
 */
class OttaiResearchDriver(private val clock: Clock) : BaseSensorDriver() {
    override val descriptor = SensorDescriptor(
        driverId = DRIVER_ID,
        family = "Ottai",
        vendor = "Ottai",
        maturity = DriverMaturity.RESEARCH_PLACEHOLDER,
        capabilities = emptySet(),
        variants = listOf(DeviceVariant(region = "RU", firmware = null, verification = VerificationStatus.UNTESTED)),
        producesSource = null,
    )

    override fun observeState(): Flow<ConnectionState> =
        flowOf(ConnectionState.Unavailable(UnavailableReason.NOT_IMPLEMENTED))

    override suspend fun diagnose() = DiagnosticReport(
        driverId = DRIVER_ID,
        at = clock.instant(),
        checks = listOf(DiagnosticCheck("ottai.protocol_not_researched", CheckStatus.NOT_APPLICABLE)),
    )

    override fun readings(): Flow<Measurement> = emptyFlow()

    override suspend fun start(): DriverResult<Unit> = DriverResult.Unsupported(Capability.BLE_STREAM)

    override suspend fun stop(): DriverResult<Unit> = DriverResult.Unsupported(Capability.BLE_STREAM)

    companion object {
        const val DRIVER_ID = "ottai-research"
    }
}
