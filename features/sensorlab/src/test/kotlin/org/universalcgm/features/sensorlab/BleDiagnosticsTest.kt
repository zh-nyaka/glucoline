package org.universalcgm.features.sensorlab

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.universalcgm.core.model.DiagnosticEvent
import org.universalcgm.core.model.Pseudonymizer
import org.universalcgm.features.sensorlab.ble.BleDiagnostics
import org.universalcgm.features.sensorlab.ble.BleEnvironment
import org.universalcgm.features.sensorlab.ble.BlePermissions
import org.universalcgm.features.sensorlab.ble.BleSanitizer
import org.universalcgm.features.sensorlab.ble.BleScanFailed
import org.universalcgm.features.sensorlab.ble.BleScanState
import org.universalcgm.features.sensorlab.ble.BleScanner
import org.universalcgm.features.sensorlab.ble.RawAdvertisement
import org.universalcgm.features.sensorlab.ble.ScanRateLimiter
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val T0 = Instant.parse("2026-11-24T12:00:00Z")
private val sanitizer = BleSanitizer(Pseudonymizer { ByteArray(32) { 3 } })

private class FakeEnv(
    override var isSupported: Boolean = true,
    override var isEnabled: Boolean = true,
    override var missingPermissions: List<String> = emptyList(),
    override var locationServicesRequiredButOff: Boolean = false,
) : BleEnvironment

private class FakeScanner(private val ads: List<RawAdvertisement>, private val failWith: Int? = null) : BleScanner {
    var active = 0
    var collections = 0
    override fun scan(): Flow<RawAdvertisement> = flow {
        collections++
        active++
        try {
            failWith?.let { throw BleScanFailed(it) }
            ads.forEach { emit(it) }
            awaitCancellation()
        } finally {
            active--
        }
    }
}

private fun ad(address: String, name: String?, rssi: Int = -60) =
    RawAdvertisement(address, name, rssi, listOf(UUID.fromString("0000fde3-0000-1000-8000-00805f9b34fb")), listOf(0x0059))

@OptIn(ExperimentalCoroutinesApi::class)
class BleDiagnosticsTest {
    private val events = mutableListOf<DiagnosticEvent>()
    private val clock = Clock.fixed(T0, ZoneOffset.UTC)

    private fun diag(env: BleEnvironment, scanner: BleScanner, limiter: ScanRateLimiter = ScanRateLimiter()) =
        BleDiagnostics(scanner, env, sanitizer, clock, { events += it }, limiter, Duration.ofSeconds(20))

    @Test
    fun blockingStatesInPriorityOrder() {
        val env = FakeEnv(isSupported = false)
        val d = diag(env, FakeScanner(emptyList()))
        assertEquals(BleScanState.Unsupported, d.state.value)
        env.isSupported = true; env.missingPermissions = listOf("p"); d.refresh()
        assertEquals(BleScanState.PermissionRequired(listOf("p")), d.state.value)
        env.missingPermissions = emptyList(); env.isEnabled = false; d.refresh()
        assertEquals(BleScanState.BluetoothOff, d.state.value)
        env.isEnabled = true; env.locationServicesRequiredButOff = true; d.refresh()
        assertEquals(BleScanState.LocationServicesOff, d.state.value)
        env.locationServicesRequiredButOff = false; d.refresh()
        assertEquals(BleScanState.Ready, d.state.value)
    }

    @Test
    fun startDoesNothingWhenBlocked() = runTest {
        val scanner = FakeScanner(emptyList())
        val d = diag(FakeEnv(isEnabled = false), scanner)
        d.start(this)
        runCurrent()
        assertEquals(BleScanState.BluetoothOff, d.state.value)
        assertEquals(0, scanner.collections)
    }

    @Test
    fun scanCollectsSanitisedDevicesAndStopsAtTimeout() = runTest {
        val scanner = FakeScanner(listOf(ad("AA:BB:CC:DD:EE:01", "ABBOTT3MH0123456", -70), ad("AA:BB:CC:DD:EE:02", "Ivan's phone", -40), ad("AA:BB:CC:DD:EE:01", "ABBOTT3MH0123456", -65)))
        val d = diag(FakeEnv(), scanner)
        d.start(backgroundScope)
        runCurrent()
        assertIs<BleScanState.Scanning>(d.state.value)
        assertEquals(1, scanner.active)
        val devices = d.devices.value
        assertEquals(2, devices.size)
        assertEquals(-40, devices[0].rssi)
        assertNull(devices[0].displayName)
        assertTrue(devices[0].hadName)
        assertEquals("ABBOTT…", devices[1].displayName)
        assertEquals(-65, devices[1].rssi)
        assertEquals(listOf("0xFDE3"), devices[1].services)
        assertEquals(listOf("0x0059"), devices[1].manufacturerIds)
        assertFalse(devices.toString().contains("AA:BB"))
        assertFalse(devices.toString().contains("3MH0"))
        assertFalse(devices.toString().contains("Ivan"))

        advanceTimeBy(20_001)
        runCurrent()
        assertEquals(BleScanState.Completed(2, stoppedByUser = false), d.state.value)
        assertEquals(0, scanner.active)
    }

    @Test
    fun userStopCancelsScan() = runTest {
        val scanner = FakeScanner(listOf(ad("AA:BB:CC:DD:EE:01", null)))
        val d = diag(FakeEnv(), scanner)
        d.start(backgroundScope)
        runCurrent()
        d.stop()
        runCurrent()
        assertEquals(BleScanState.Completed(1, stoppedByUser = true), d.state.value)
        assertEquals(0, scanner.active)
        assertTrue(events.any { it.code == "ble.scan_finished" && it.details["stopped_by_user"] == "true" })
    }

    @Test
    fun platformFailureIsReported() = runTest {
        val d = diag(FakeEnv(), FakeScanner(emptyList(), failWith = 2))
        d.start(backgroundScope)
        runCurrent()
        assertEquals(BleScanState.Failed(2), d.state.value)
    }

    @Test
    fun throttlesBeforeAndroidSilentlyDoes() = runTest {
        val scanner = FakeScanner(emptyList())
        val d = diag(FakeEnv(), scanner, ScanRateLimiter(maxStarts = 2, window = Duration.ofSeconds(30)))
        repeat(2) {
            d.start(backgroundScope); runCurrent(); d.stop(); runCurrent()
        }
        d.start(backgroundScope)
        runCurrent()
        assertEquals(BleScanState.Throttled(30), d.state.value)
        assertEquals(2, scanner.collections)
    }

    @Test
    fun rateLimiterWindowSlides() {
        val l = ScanRateLimiter(maxStarts = 2, window = Duration.ofSeconds(30))
        assertNull(l.tryAcquire(T0))
        assertNull(l.tryAcquire(T0.plusSeconds(10)))
        assertEquals(Duration.ofSeconds(10), l.tryAcquire(T0.plusSeconds(20)))
        assertNull(l.tryAcquire(T0.plusSeconds(30)))
    }

    @Test
    fun permissionsPerApiLevel() {
        assertEquals(listOf("android.permission.BLUETOOTH_SCAN"), BlePermissions.required(31))
        assertEquals(listOf("android.permission.BLUETOOTH_SCAN"), BlePermissions.required(36))
        assertEquals(listOf("android.permission.ACCESS_FINE_LOCATION"), BlePermissions.required(30))
        assertEquals(listOf("android.permission.ACCESS_FINE_LOCATION"), BlePermissions.required(26))
    }

    @Test
    fun nameMaskingAndUuidFormatting() {
        assertEquals("ABBOTT…", BleSanitizer.maskName("ABBOTT3MH0123456"))
        assertEquals("ABBOTT", BleSanitizer.maskName("ABBOTT"))
        assertNull(BleSanitizer.maskName("Galaxy Buds"))
        assertEquals("0x180A", BleSanitizer.formatUuid(UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb")))
        assertEquals("6e400001-b5a3-f393-e0a9-e50e24dcca9e", BleSanitizer.formatUuid(UUID.fromString("6E400001-B5A3-F393-E0A9-E50E24DCCA9E")))
    }
}
