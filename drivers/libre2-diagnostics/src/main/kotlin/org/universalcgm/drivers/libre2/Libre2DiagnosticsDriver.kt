package org.universalcgm.drivers.libre2

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import org.universalcgm.core.model.Capability
import org.universalcgm.core.model.ConnectionState
import org.universalcgm.core.model.DeviceVariant
import org.universalcgm.core.model.DriverError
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
 * FreeStyle Libre 2 — passive NFC detection only. Produces no measurements, sends no
 * commands to the sensor and has no activation, reset, pairing or BLE code.
 */
class Libre2DiagnosticsDriver(
    private val controller: NfcDiscoveryController,
    private val clock: Clock,
) : BaseSensorDriver() {
    override val descriptor = SensorDescriptor(
        driverId = DRIVER_ID,
        family = "FreeStyle Libre 2",
        vendor = "Abbott",
        maturity = DriverMaturity.DIAGNOSTIC_ONLY,
        capabilities = setOf(Capability.NFC_DISCOVERY),
        variants = listOf(
            DeviceVariant(region = "RU", firmware = null, verification = VerificationStatus.UNTESTED),
            DeviceVariant(region = "*", firmware = null, verification = VerificationStatus.UNTESTED),
        ),
        producesSource = null,
    )

    override fun observeState(): Flow<ConnectionState> = controller.state.map(::toConnectionState)

    override suspend fun diagnose(): DiagnosticReport {
        controller.refreshAvailability()
        val s = controller.state.value
        return DiagnosticReport(
            driverId = DRIVER_ID,
            at = clock.instant(),
            checks = listOf(
                DiagnosticCheck("nfc.hardware", if (s == NfcDiscoveryState.NoHardware) CheckStatus.FAILED else CheckStatus.OK),
                DiagnosticCheck(
                    "nfc.enabled",
                    when (s) {
                        NfcDiscoveryState.NoHardware -> CheckStatus.NOT_APPLICABLE
                        NfcDiscoveryState.Disabled -> CheckStatus.WARNING
                        else -> CheckStatus.OK
                    },
                ),
                DiagnosticCheck("libre2.data_decoding_not_implemented", CheckStatus.NOT_APPLICABLE),
            ),
        )
    }

    override fun readings(): Flow<Measurement> = emptyFlow()

    override suspend fun start(): DriverResult<Unit> = guarded(Capability.NFC_DISCOVERY) {
        controller.arm()
        when (controller.state.value) {
            NfcDiscoveryState.NoHardware -> DriverResult.Failure(DriverError.HardwareMissing)
            NfcDiscoveryState.Disabled -> DriverResult.Failure(DriverError.Disabled)
            is NfcDiscoveryState.Waiting -> DriverResult.Success(Unit)
            else -> DriverResult.Failure(DriverError.Unexpected("not_armed"))
        }
    }

    override suspend fun stop(): DriverResult<Unit> = guarded(Capability.NFC_DISCOVERY) {
        controller.disarm()
        DriverResult.Success(Unit)
    }

    companion object {
        const val DRIVER_ID = "libre2-nfc-diagnostics"

        fun toConnectionState(s: NfcDiscoveryState): ConnectionState = when (s) {
            NfcDiscoveryState.NoHardware -> ConnectionState.Unavailable(UnavailableReason.NO_HARDWARE)
            NfcDiscoveryState.Disabled -> ConnectionState.Unavailable(UnavailableReason.DISABLED)
            NfcDiscoveryState.Idle -> ConnectionState.Idle
            is NfcDiscoveryState.Waiting -> ConnectionState.WaitingForTag
            is NfcDiscoveryState.Detected -> ConnectionState.TagDetected(s.compatibility)
            NfcDiscoveryState.TimedOut -> ConnectionState.Failed(DriverError.Timeout)
            is NfcDiscoveryState.Failed -> ConnectionState.Failed(DriverError.Unexpected(s.kind))
        }
    }
}
