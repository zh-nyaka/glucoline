package org.universalcgm.drivers.api

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.universalcgm.core.model.Capability
import org.universalcgm.core.model.ConnectionState
import org.universalcgm.core.model.DiagnosticCategory
import org.universalcgm.core.model.DiagnosticEvent
import org.universalcgm.core.model.DiagnosticSeverity
import org.universalcgm.core.model.DriverMaturity
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.SensorDescriptor
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DriverApiTest {
    private class FakeDriver(override val descriptor: SensorDescriptor) : BaseSensorDriver() {
        var started = false
        override fun observeState(): Flow<ConnectionState> = flowOf(ConnectionState.Idle)
        override suspend fun diagnose() = DiagnosticReport(descriptor.driverId, Instant.EPOCH, emptyList())
        override fun readings(): Flow<Measurement> = emptyFlow()
        override suspend fun start() = guarded(Capability.NFC_DISCOVERY) { started = true; DriverResult.Success(Unit) }
        override suspend fun stop() = guarded(Capability.NFC_DISCOVERY) { started = false; DriverResult.Success(Unit) }
    }

    private fun descriptor(
        id: String = "d",
        maturity: DriverMaturity = DriverMaturity.DIAGNOSTIC_ONLY,
        caps: Set<Capability> = setOf(Capability.NFC_DISCOVERY),
        source: MeasurementSource? = null,
    ) = SensorDescriptor(id, "fam", "vendor", maturity, caps, emptyList(), source)

    @Test
    fun unadvertisedOperationsAreUnsupported() = runTest {
        val driver = FakeDriver(descriptor(caps = emptySet(), maturity = DriverMaturity.RESEARCH_PLACEHOLDER))
        assertEquals(DriverResult.Unsupported(Capability.NFC_DISCOVERY), driver.start())
        assertEquals(false, driver.started)
        assertEquals(DriverResult.Unsupported(Capability.ACTIVATION), driver.activate())
        assertEquals(DriverResult.Unsupported(Capability.HISTORY), driver.readHistory())
    }

    @Test
    fun advertisedOperationsRun() = runTest {
        val driver = FakeDriver(descriptor())
        assertEquals(DriverResult.Success(Unit), driver.start())
        assertEquals(true, driver.started)
    }

    @Test
    fun registryRejectsForbiddenAndUnverifiedCapabilities() {
        assertFailsWith<IllegalArgumentException> {
            DriverRegistry(listOf(FakeDriver(descriptor(caps = setOf(Capability.ACTIVATION)))))
        }
        assertFailsWith<IllegalArgumentException> {
            DriverRegistry(listOf(FakeDriver(descriptor(caps = setOf(Capability.ALERTS)))))
        }
        assertFailsWith<IllegalArgumentException> {
            DriverRegistry(listOf(FakeDriver(descriptor(caps = setOf(Capability.BLE_STREAM)))))
        }
        assertFailsWith<IllegalArgumentException> {
            DriverRegistry(listOf(FakeDriver(descriptor(source = MeasurementSource.CGM))))
        }
        assertFailsWith<IllegalArgumentException> {
            DriverRegistry(
                listOf(FakeDriver(descriptor(maturity = DriverMaturity.SYNTHETIC, source = MeasurementSource.CGM))),
            )
        }
        assertFailsWith<IllegalArgumentException> {
            DriverRegistry(listOf(FakeDriver(descriptor()), FakeDriver(descriptor())))
        }
    }

    @Test
    fun researchRegistryAllowsExperimentalDataStreamAndAlertsButNotActivation() {
        // Research builds may register the experimental Libre 2 BLE driver, alarms included...
        val experimental = FakeDriver(
            descriptor(
                maturity = DriverMaturity.EXPERIMENTAL,
                caps = setOf(Capability.BLE_STREAM, Capability.HISTORY, Capability.ALERTS),
                source = MeasurementSource.CGM,
            ),
        )
        DriverRegistry(listOf(experimental), researchMode = true)

        // ...but activation is forbidden in any build, and the structural rules still apply.
        assertFailsWith<IllegalArgumentException> {
            DriverRegistry(
                listOf(
                    FakeDriver(
                        descriptor(
                            maturity = DriverMaturity.EXPERIMENTAL,
                            caps = setOf(Capability.BLE_STREAM, Capability.ACTIVATION),
                            source = MeasurementSource.CGM,
                        ),
                    ),
                ),
                researchMode = true,
            )
        }
        // Alerts remain forbidden in standard builds.
        assertFailsWith<IllegalArgumentException> {
            DriverRegistry(
                listOf(
                    FakeDriver(
                        descriptor(
                            maturity = DriverMaturity.EXPERIMENTAL,
                            caps = setOf(Capability.ALERTS),
                            source = MeasurementSource.CGM,
                        ),
                    ),
                ),
                researchMode = false,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            // An experimental stream driver that produces nothing is still a contradiction.
            DriverRegistry(
                listOf(FakeDriver(descriptor(maturity = DriverMaturity.EXPERIMENTAL, caps = setOf(Capability.BLE_STREAM)))),
                researchMode = true,
            )
        }
    }

    @Test
    fun registryAcceptsValidDrivers() {
        val registry = DriverRegistry(listOf(FakeDriver(descriptor("a")), FakeDriver(descriptor("b"))))
        assertEquals("b", registry.byId("b")?.descriptor?.driverId)
    }

    @Test
    fun logIsBounded() {
        val log = InMemoryDiagnosticLog(capacity = 3)
        repeat(5) {
            log.record(DiagnosticEvent(Instant.ofEpochSecond(it.toLong()), DiagnosticCategory.SYSTEM, DiagnosticSeverity.INFO, "e$it"))
        }
        assertEquals(listOf("e2", "e3", "e4"), log.events.value.map { it.code })
    }
}
