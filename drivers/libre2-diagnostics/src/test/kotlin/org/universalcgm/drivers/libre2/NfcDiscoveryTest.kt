package org.universalcgm.drivers.libre2

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.universalcgm.core.model.Capability
import org.universalcgm.core.model.ConnectionState
import org.universalcgm.core.model.DriverError
import org.universalcgm.core.model.Pseudonymizer
import org.universalcgm.core.model.TagCompatibility
import org.universalcgm.core.model.UnavailableReason
import org.universalcgm.drivers.api.DriverRegistry
import org.universalcgm.drivers.api.DriverResult
import java.time.Clock
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

private val pseudonymizer = Pseudonymizer { ByteArray(32) { 7 } }
private val T0 = Instant.parse("2026-11-24T12:00:00Z")

/** ISO 15693 UID in Android's LSB-first order: ... 0x07 (TI), 0xE0. */
private val libreLikeUid = byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55, 0x00, 0x07, 0xE0.toByte())

class TagClassifierTest {
    @Test
    fun tiIso15693IsLibreLikeAndUidIsNotRetained() {
        val s = TagClassifier.snapshot(listOf("android.nfc.tech.NfcV"), libreLikeUid, 0, pseudonymizer)
        assertEquals(listOf("NfcV"), s.techs)
        assertEquals(8, s.idLength)
        assertEquals(0x07, s.manufacturerCode)
        assertEquals(TagCompatibility.ISO15693_LIBRE_LIKE, TagClassifier.classify(s))
        assertFalse(s.toString().contains("1122334455"))
        assertEquals(8, s.pseudonym.length)
    }

    @Test
    fun msbFirstUidIsAlsoRecognised() {
        val s = TagClassifier.snapshot(listOf("android.nfc.tech.NfcV"), libreLikeUid.reversedArray(), null, pseudonymizer)
        assertEquals(TagCompatibility.ISO15693_LIBRE_LIKE, TagClassifier.classify(s))
    }

    @Test
    fun otherManufacturerOrTechIsNotLibreLike() {
        val nxp = libreLikeUid.copyOf().also { it[6] = 0x04 }
        val s = TagClassifier.snapshot(listOf("android.nfc.tech.NfcV"), nxp, null, pseudonymizer)
        assertEquals(TagCompatibility.ISO15693_OTHER, TagClassifier.classify(s))
        val card = TagClassifier.snapshot(listOf("android.nfc.tech.NfcA", "android.nfc.tech.IsoDep"), byteArrayOf(1, 2, 3, 4), null, pseudonymizer)
        assertEquals(TagCompatibility.NOT_ISO15693, TagClassifier.classify(card))
        assertFalse(card.iso15693Uid)
        val shortV = TagClassifier.snapshot(listOf("android.nfc.tech.NfcV"), byteArrayOf(1, 2), null, pseudonymizer)
        assertEquals(TagCompatibility.ISO15693_OTHER, TagClassifier.classify(shortV))
    }
}

class NfcDiscoveryMachineTest {
    private val snap = TagClassifier.snapshot(listOf("android.nfc.tech.NfcV"), libreLikeUid, 0, pseudonymizer)
    private fun run(vararg events: NfcEvent, from: NfcDiscoveryState = NfcDiscoveryState.Idle) =
        events.fold(from) { s, e -> NfcDiscoveryMachine.reduce(s, e) }

    @Test
    fun availability() {
        assertEquals(NfcDiscoveryState.NoHardware, run(NfcEvent.Availability(false, false)))
        assertEquals(NfcDiscoveryState.Disabled, run(NfcEvent.Availability(true, false)))
        assertEquals(NfcDiscoveryState.Idle, run(NfcEvent.Availability(true, true), from = NfcDiscoveryState.Disabled))
        val waiting = NfcDiscoveryState.Waiting(T0)
        assertEquals(waiting, run(NfcEvent.Availability(true, true), from = waiting))
        assertEquals(NfcDiscoveryState.Disabled, run(NfcEvent.Availability(true, false), from = waiting))
    }

    @Test
    fun cannotArmWithoutNfc() {
        assertEquals(NfcDiscoveryState.Disabled, run(NfcEvent.Arm(T0), from = NfcDiscoveryState.Disabled))
        assertEquals(NfcDiscoveryState.NoHardware, run(NfcEvent.Arm(T0), from = NfcDiscoveryState.NoHardware))
    }

    @Test
    fun armDetectIsOneShot() {
        val s = run(NfcEvent.Arm(T0), NfcEvent.TagFound(snap, T0))
        assertIs<NfcDiscoveryState.Detected>(s)
        assertEquals(TagCompatibility.ISO15693_LIBRE_LIKE, s.compatibility)
        // A second tap without re-arming is ignored.
        assertEquals(s, NfcDiscoveryMachine.reduce(s, NfcEvent.TagFound(snap, T0.plusSeconds(5))))
    }

    @Test
    fun strayCallbacksAfterDisarmAreIgnored() {
        assertEquals(NfcDiscoveryState.Idle, run(NfcEvent.Arm(T0), NfcEvent.Disarm, NfcEvent.TagFound(snap, T0)))
        assertEquals(NfcDiscoveryState.Idle, run(NfcEvent.Timeout))
    }

    @Test
    fun timeoutAndFailure() {
        assertEquals(NfcDiscoveryState.TimedOut, run(NfcEvent.Arm(T0), NfcEvent.Timeout))
        assertEquals(NfcDiscoveryState.Failed("x"), run(NfcEvent.Arm(T0), NfcEvent.Failure("x")))
        assertIs<NfcDiscoveryState.Waiting>(run(NfcEvent.Arm(T0), NfcEvent.Timeout, NfcEvent.Arm(T0)))
    }
}

private class FakeController(initial: NfcDiscoveryState) : NfcDiscoveryController {
    override val state = MutableStateFlow(initial)
    var armed = 0
    override val patchInfoSupported = false
    override val bleEnableSupported = false
    override val nfcGlucoseReadSupported = false
    override fun arm(readPatchInfo: Boolean, enableBleStreaming: Boolean, readGlucose: Boolean) {
        armed++
        state.value = NfcDiscoveryMachine.reduce(state.value, NfcEvent.Arm(T0))
    }
    override fun disarm() {
        state.value = NfcDiscoveryMachine.reduce(state.value, NfcEvent.Disarm)
    }
    override fun refreshAvailability() = Unit
}

class Libre2DiagnosticsDriverTest {
    private val clock = Clock.fixed(T0, java.time.ZoneOffset.UTC)

    @Test
    fun passesRegistryPolicyAndAdvertisesOnlyDiscovery() {
        val driver = Libre2DiagnosticsDriver(FakeController(NfcDiscoveryState.Idle), clock)
        DriverRegistry(listOf(driver))
        assertEquals(setOf(Capability.NFC_DISCOVERY), driver.descriptor.capabilities)
    }

    @Test
    fun startStopDrivesController() = runTest {
        val c = FakeController(NfcDiscoveryState.Idle)
        val driver = Libre2DiagnosticsDriver(c, clock)
        assertEquals(DriverResult.Success(Unit), driver.start())
        assertEquals(ConnectionState.WaitingForTag, driver.observeState().first())
        assertEquals(DriverResult.Success(Unit), driver.stop())
        assertEquals(ConnectionState.Idle, driver.observeState().first())
    }

    @Test
    fun startFailsWhenNfcDisabled() = runTest {
        val driver = Libre2DiagnosticsDriver(FakeController(NfcDiscoveryState.Disabled), clock)
        assertEquals(DriverResult.Failure(DriverError.Disabled), driver.start())
        assertEquals(ConnectionState.Unavailable(UnavailableReason.DISABLED), driver.observeState().first())
    }

    @Test
    fun activationAndHistoryAreUnsupportedAndNoReadings() = runTest {
        val driver = Libre2DiagnosticsDriver(FakeController(NfcDiscoveryState.Idle), clock)
        assertEquals(DriverResult.Unsupported(Capability.ACTIVATION), driver.activate())
        assertEquals(DriverResult.Unsupported(Capability.HISTORY), driver.readHistory())
        assertTrue(driver.readings().let { f -> runCatching { f.first() }.isFailure })
    }

    @Test
    fun stateMapping() {
        val snap = TagClassifier.snapshot(listOf("NfcV"), libreLikeUid, null, pseudonymizer)
        assertEquals(ConnectionState.Unavailable(UnavailableReason.NO_HARDWARE), Libre2DiagnosticsDriver.toConnectionState(NfcDiscoveryState.NoHardware))
        assertEquals(ConnectionState.Failed(DriverError.Timeout), Libre2DiagnosticsDriver.toConnectionState(NfcDiscoveryState.TimedOut))
        assertEquals(
            ConnectionState.TagDetected(TagCompatibility.ISO15693_LIBRE_LIKE),
            Libre2DiagnosticsDriver.toConnectionState(NfcDiscoveryState.Detected(snap, TagCompatibility.ISO15693_LIBRE_LIKE, T0)),
        )
    }
}
