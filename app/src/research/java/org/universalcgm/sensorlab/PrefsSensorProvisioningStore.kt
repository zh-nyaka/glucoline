package org.universalcgm.sensorlab

import android.content.Context
import android.util.Base64
import org.universalcgm.drivers.libre2ble.SensorProvisioning
import org.universalcgm.drivers.libre2ble.SensorProvisioningStore
import java.time.Instant

/**
 * Persists the Libre 2 BLE provisioning record in private preferences, base64-encoded
 * (34 bytes: UID, provisioning, BLE address, enabled-at seconds). The app has no backup and
 * no network, so this never leaves the device.
 */
class PrefsSensorProvisioningStore(context: Context) : SensorProvisioningStore {
    private val prefs = context.getSharedPreferences("libre2_ble_research", Context.MODE_PRIVATE)

    override fun save(provisioning: SensorProvisioning) {
        prefs.edit().putString(KEY, encode(provisioning)).apply()
    }

    override fun load(): SensorProvisioning? = prefs.getString(KEY, null)?.let(::decode)

    override fun clear() {
        prefs.edit().remove(KEY).apply()
    }

    companion object {
        private const val KEY = "provisioning"
        private const val BLOB_SIZE = 8 + 12 + 6 + 8

        private fun encode(p: SensorProvisioning): String {
            val blob = ByteArray(BLOB_SIZE)
            p.uid.copyInto(blob, 0)
            p.provisioning.copyInto(blob, 8, 0, 12)
            p.bleAddress.copyInto(blob, 20)
            val seconds = p.enabledAt.epochSecond
            for (i in 0 until 8) blob[26 + i] = (seconds ushr (8 * i)).toByte()
            return Base64.encodeToString(blob, Base64.NO_WRAP)
        }

        private fun decode(value: String): SensorProvisioning? = try {
            val blob = Base64.decode(value, Base64.NO_WRAP)
            if (blob.size != BLOB_SIZE) {
                null
            } else {
                var seconds = 0L
                for (i in 0 until 8) seconds = seconds or ((blob[26 + i].toLong() and 0xFF) shl (8 * i))
                SensorProvisioning(
                    uid = blob.copyOfRange(0, 8),
                    provisioning = blob.copyOfRange(8, 20),
                    bleAddress = blob.copyOfRange(20, 26),
                    enabledAt = Instant.ofEpochSecond(seconds),
                )
            }
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
