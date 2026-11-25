package org.universalcgm.drivers.demo

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.takeWhile
import org.universalcgm.core.model.Capability
import org.universalcgm.core.model.ConnectionState
import org.universalcgm.core.model.DeviceVariant
import org.universalcgm.core.model.DriverMaturity
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.SensorDescriptor
import org.universalcgm.core.model.VerificationStatus
import org.universalcgm.drivers.api.BaseSensorDriver
import org.universalcgm.drivers.api.CheckStatus
import org.universalcgm.drivers.api.DiagnosticCheck
import org.universalcgm.drivers.api.DiagnosticReport
import org.universalcgm.drivers.api.DriverResult
import java.time.Clock
import java.time.Duration

/** Synthetic data source. Only active while the user has demo mode switched on. */
class DemoDriver(
    private val clock: Clock,
    private val generator: DemoGlucoseGenerator = DemoGlucoseGenerator(),
    private val historyWindow: Duration = Duration.ofDays(7),
) : BaseSensorDriver() {
    override val descriptor = SensorDescriptor(
        driverId = DRIVER_ID,
        family = "Demo",
        vendor = "—",
        maturity = DriverMaturity.SYNTHETIC,
        capabilities = setOf(Capability.HISTORY),
        variants = listOf(DeviceVariant(region = "*", firmware = null, verification = VerificationStatus.VERIFIED)),
        producesSource = MeasurementSource.DEMO,
    )

    private val state = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    val currentState: StateFlow<ConnectionState> = state.asStateFlow()

    override fun observeState(): Flow<ConnectionState> = currentState

    override suspend fun diagnose() = DiagnosticReport(
        driverId = DRIVER_ID,
        at = clock.instant(),
        checks = listOf(DiagnosticCheck("demo.synthetic_only", CheckStatus.OK)),
    )

    override suspend fun start(): DriverResult<Unit> {
        state.value = ConnectionState.GeneratingSynthetic
        return DriverResult.Success(Unit)
    }

    override suspend fun stop(): DriverResult<Unit> {
        state.value = ConnectionState.Idle
        return DriverResult.Success(Unit)
    }

    override suspend fun readHistory(): DriverResult<List<Measurement>> {
        if (state.value != ConnectionState.GeneratingSynthetic) return DriverResult.Success(emptyList())
        val now = clock.instant()
        return DriverResult.Success(generator.series(now.minus(historyWindow), now, now))
    }

    /** Emits a new synthetic sample at each interval boundary while started. */
    override fun readings(): Flow<Measurement> = flow {
        val step = generator.interval.seconds
        while (state.value == ConnectionState.GeneratingSynthetic) {
            val now = clock.instant()
            val next = (Math.floorDiv(now.epochSecond, step) + 1) * step
            delay((next - now.epochSecond) * 1000)
            val t = java.time.Instant.ofEpochSecond(next)
            if (!generator.isInSignalLoss(t)) emit(generator.sampleAt(t, clock.instant()))
        }
    }.takeWhile { state.value == ConnectionState.GeneratingSynthetic }

    companion object {
        const val DRIVER_ID = "demo"
    }
}
