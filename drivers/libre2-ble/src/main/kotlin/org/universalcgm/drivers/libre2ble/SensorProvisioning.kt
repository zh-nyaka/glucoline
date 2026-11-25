package org.universalcgm.drivers.libre2ble

import java.time.Instant

/**
 * Everything the app must remember between "enable streaming over NFC" and every later BLE
 * reconnect: the sensor's UID, the provisioning record, the address the sensor broadcasts on
 * and when the link was established.
 */
class SensorProvisioning(
    /** ISO 15693 UID in Android's LSB-first order: [unique(6), manufacturer, 0xE0]. */
    val uid: ByteArray,
    /** The 12-byte provisioning record (prefix, salt, three reply bytes, root slot). */
    val provisioning: ByteArray,
    /** The 6-byte BLE address the sensor uses after streaming was enabled. */
    val bleAddress: ByteArray,
    val enabledAt: Instant,
) {
    val rootSlot: Int
        get() = (provisioning.getOrNull(10)?.toInt()?.and(0xFF) ?: -1) or
            ((provisioning.getOrNull(11)?.toInt()?.and(0xFF) ?: 0) shl 8)

    /**
     * `XX:XX:XX:XX:XX:XX` for [android.bluetooth.BluetoothAdapter.getRemoteDevice].
     *
     * The sensor reports its address LSB-first; Android expects the string MSB-first —
     * Juggluco writes it with `for(i=5;i>=0;i--)` (libre2.cpp:1757), so we reverse the bytes.
     */
    val bleAddressString: String
        get() = (5 downTo 0).joinToString(":") { "%02X".format(bleAddress[it]) }

    init {
        require(uid.size == 8) { "uid must be 8 bytes" }
        require(provisioning.size >= Gen2NfcSession.PROVISIONING_BYTES) { "provisioning must be 12 bytes" }
        require(bleAddress.size == 6) { "ble address must be 6 bytes" }
    }
}

/** Persistence for [SensorProvisioning]; implementations must keep the data on-device only. */
interface SensorProvisioningStore {
    fun save(provisioning: SensorProvisioning)

    fun load(): SensorProvisioning?

    fun clear()
}

/** Non-persistent default; the app layer wires a durable store where available. */
class InMemorySensorProvisioningStore : SensorProvisioningStore {
    @Volatile
    private var value: SensorProvisioning? = null

    @Synchronized
    override fun save(provisioning: SensorProvisioning) {
        value = provisioning
    }

    @Synchronized
    override fun load(): SensorProvisioning? = value

    @Synchronized
    override fun clear() {
        value = null
    }
}
