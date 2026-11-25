package org.universalcgm.drivers.api

import kotlinx.coroutines.flow.Flow
import org.universalcgm.core.model.Capability
import org.universalcgm.core.model.ConnectionState
import org.universalcgm.core.model.DriverError
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.SensorDescriptor
import java.time.Instant

sealed interface DriverResult<out T> {
    data class Success<T>(val value: T) : DriverResult<T>

    /** The driver does not implement [capability]. Never treated as success. */
    data class Unsupported(val capability: Capability) : DriverResult<Nothing>
    data class Failure(val error: DriverError) : DriverResult<Nothing>
}

enum class CheckStatus { OK, WARNING, FAILED, NOT_APPLICABLE }

data class DiagnosticCheck(val code: String, val status: CheckStatus)

data class DiagnosticReport(val driverId: String, val at: Instant, val checks: List<DiagnosticCheck>)

/**
 * Contract for a device driver. Lifecycle operations are explicit and guarded: calling an
 * operation whose capability is not advertised returns [DriverResult.Unsupported].
 */
interface SensorDriver {
    val descriptor: SensorDescriptor

    fun observeState(): Flow<ConnectionState>

    suspend fun diagnose(): DiagnosticReport

    /** Measurements produced by this driver. Empty for diagnostic-only drivers. */
    fun readings(): Flow<Measurement>

    /** Begins user-initiated discovery/session ([Capability.NFC_DISCOVERY], [Capability.BLE_STREAM]...). */
    suspend fun start(): DriverResult<Unit>

    suspend fun stop(): DriverResult<Unit>

    suspend fun readHistory(): DriverResult<List<Measurement>>

    /** Sensor activation. Not implemented by any v0.1 driver; see docs/PROTOCOL_RESEARCH.md. */
    suspend fun activate(): DriverResult<Unit>
}

/** Default implementations return [DriverResult.Unsupported] for everything optional. */
abstract class BaseSensorDriver : SensorDriver {
    protected fun supports(capability: Capability): Boolean = capability in descriptor.capabilities

    protected suspend fun <T> guarded(capability: Capability, block: suspend () -> DriverResult<T>): DriverResult<T> =
        if (supports(capability)) block() else DriverResult.Unsupported(capability)

    override suspend fun readHistory(): DriverResult<List<Measurement>> =
        DriverResult.Unsupported(Capability.HISTORY)

    final override suspend fun activate(): DriverResult<Unit> = DriverResult.Unsupported(Capability.ACTIVATION)
}
