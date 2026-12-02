package org.universalcgm.drivers.libre2ble

import kotlinx.coroutines.flow.Flow

/** Events produced while a Libre 2 BLE stream is open. */
sealed interface Libre2StreamEvent {
    /**
     * A complete, decrypted and CRC-checked frame. [packet] is the raw decrypted
     * 46 bytes — the research flavor feeds them to the Abbott factory-calibration
     * bridge (drivers/libre2-abbott), which wants the packet, not the decoded records.
     */
    data class Frame(val frame: BleFrame, val packet: ByteArray) : Libre2StreamEvent

    /** Progress/failure of the connection and login handshake. */
    data class State(val phase: Phase, val detail: String? = null) : Libre2StreamEvent

    enum class Phase { CONNECTING, CONNECTED, AUTHENTICATING, STREAMING, CLOSED, FAILED }
}

/**
 * Opens the BLE stream for a provisioned sensor. [Libre2BleTransport] is the Android
 * implementation; tests use fakes. Cancelling the returned flow must disconnect.
 */
fun interface Libre2StreamSource {
    fun openStream(provisioning: SensorProvisioning, sensorKey: ByteArray): Flow<Libre2StreamEvent>
}
