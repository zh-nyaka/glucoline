package org.universalcgm.drivers.libre2ble

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.universalcgm.core.model.ConnectionState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The driver's reconnect behaviour: transient link failures retry, Bluetooth-off waits
 * calmly, genuine failures stop the stream (owner report 2026-11-26: "bluetooth оборвался"
 * and the app went silent; a 24/7 receiver must keep trying for as long as it runs).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Libre2BleReconnectTest {
    @Test
    fun `transient write_133 is retried, not fatal`() = runTest {
        val store = InMemorySensorProvisioningStore()
        store.save(provisionedSensor)
        var opened = 0
        val source = object : Libre2StreamSource {
            override fun openStream(
                provisioning: SensorProvisioning,
                sensorKey: ByteArray,
            ) = kotlinx.coroutines.flow.flow {
                opened++
                emit(Libre2StreamEvent.State(Libre2StreamEvent.Phase.CONNECTED))
                emit(Libre2StreamEvent.State(Libre2StreamEvent.Phase.FAILED, "write_133"))
            }
        }
        val driver = Libre2BleDriver(source, store, this, FixedClock())

        driver.start()
        advanceTimeBy(60_000) // a minute of retries

        assertTrue(opened > 3, "expected retries, got $opened")
        // Not a terminal failure: the state stays retrying, not Failed.
        assertEquals(ConnectionState.Streaming(), driver.observeState().first())
        driver.stop()
    }

    @Test
    fun `null-detail failure before a routine close is retried, not fatal (owner report 2026-11-26)`() = runTest {
        // The overnight log: login succeeded ("failed" with no detail right before
        // "streaming"), the link then dropped with status_8 at 00:45 — and the stream
        // never reconnected until a manual NFC tap. The null-detail FAILED must not
        // turn the next routine disconnect into a permanent exit.
        val store = InMemorySensorProvisioningStore()
        store.save(provisionedSensor)
        var opened = 0
        val source = object : Libre2StreamSource {
            override fun openStream(
                provisioning: SensorProvisioning,
                sensorKey: ByteArray,
            ) = kotlinx.coroutines.flow.flow {
                opened++
                emit(Libre2StreamEvent.State(Libre2StreamEvent.Phase.CONNECTING))
                emit(Libre2StreamEvent.State(Libre2StreamEvent.Phase.FAILED, null))
                emit(Libre2StreamEvent.State(Libre2StreamEvent.Phase.STREAMING))
                emit(Libre2StreamEvent.State(Libre2StreamEvent.Phase.CLOSED, "status_8"))
            }
        }
        val driver = Libre2BleDriver(source, store, this, FixedClock())

        driver.start()
        advanceTimeBy(60_000) // a minute of reconnect cycles

        assertTrue(opened > 3, "expected reconnect attempts, got $opened")
        // Still retrying, not a terminal failure.
        assertIs<ConnectionState.Streaming>(driver.observeState().first())
        driver.stop()
    }

}
