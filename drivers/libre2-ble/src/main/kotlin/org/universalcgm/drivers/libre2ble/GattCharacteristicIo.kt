package org.universalcgm.drivers.libre2ble

import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import java.util.UUID

/**
 * Raw GATT byte movement for the Gen2 stream: the service/characteristic/descriptor UUIDs
 * and the write helpers whose quirks matter on real sensors.
 *
 * The write type is picked from the characteristic's DECLARED capabilities: writing with a
 * response to a write-without-response characteristic (or vice versa) makes these sensors
 * terminate the link. Juggluco uses the deprecated 2-arg writeCharacteristic on ALL API
 * levels; the 3-arg replacement has OEM-specific quirks — the proven behaviour is matched
 * here. SecurityException (permission revoked) reads as failure, never as a crash.
 */
internal object GattCharacteristicIo {
    val ADC_SERVICE_UUID: UUID = UUID.fromString("0000fde3-0000-1000-8000-00805f9b34fb")
    val BLE_LOGIN_UUID: UUID = UUID.fromString("0000f001-0000-1000-8000-00805f9b34fb")
    val COMPOSITE_DATA_UUID: UUID = UUID.fromString("0000f002-0000-1000-8000-00805f9b34fb")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    fun service(gatt: BluetoothGatt): android.bluetooth.BluetoothGattService? =
        gatt.getService(ADC_SERVICE_UUID)

    fun loginCharacteristic(gatt: BluetoothGatt): BluetoothGattCharacteristic? =
        service(gatt)?.getCharacteristic(BLE_LOGIN_UUID)

    fun dataCharacteristic(gatt: BluetoothGatt): BluetoothGattCharacteristic? =
        service(gatt)?.getCharacteristic(COMPOSITE_DATA_UUID)

    /** Subscribes to [characteristic] notifications by writing the CCCD descriptor. */
    fun enableNotifications(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic): Boolean {
        val descriptor = characteristic.getDescriptor(CCCD_UUID) ?: return false
        return try {
            @Suppress("DEPRECATION")
            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            gatt.writeDescriptor(descriptor)
        } catch (_: SecurityException) {
            false
        }
    }

    /** Writes [value] to [characteristic] with the write type its properties declare. */
    fun writeCharacteristic(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray,
    ): Boolean = try {
        val writeType = if (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        } else if (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }
        @Suppress("DEPRECATION")
        characteristic.setValue(value)
        @Suppress("DEPRECATION")
        characteristic.writeType = writeType
        @Suppress("DEPRECATION")
        gatt.writeCharacteristic(characteristic)
    } catch (_: SecurityException) {
        false
    }
}
