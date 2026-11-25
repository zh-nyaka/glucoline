package org.universalcgm.drivers.libre2ble

/**
 * Reassembles the three BLE notification fragments (20 + 18 + 8 bytes) the sensor sends for
 * each measurement frame into one 46-byte frame.
 *
 * Fragment order and sizes follow Juggluco `Libre2GattCallback.oldonCharacteristicChanged`
 * (rev 81f5968, GPL-3.0). Any out-of-order fragment resets the assembly; the result is only
 * returned when all three parts are present.
 */
class BleFrameAssembler {
    private val frame = ByteArray(BleFrame.FRAME_BYTES)
    private var havePart1 = false
    private var havePart2 = false

    /** Returns the assembled 46-byte frame, or null while incomplete. */
    fun offer(fragment: ByteArray): ByteArray? {
        return when (fragment.size) {
            20 -> {
                fragment.copyInto(frame, 0)
                havePart1 = true
                havePart2 = false
                null
            }
            18 -> {
                if (!havePart1) return null
                fragment.copyInto(frame, 20)
                havePart2 = true
                null
            }
            8 -> {
                if (!havePart1 || !havePart2) {
                    // A stray 8-byte fragment means the parts are misaligned: start over
                    // rather than risk assembling a frame from mixed cycles.
                    reset()
                    return null
                }
                fragment.copyInto(frame, 38)
                reset()
                frame.copyOf()
            }
            else -> {
                // Unexpected length: start over rather than risk a mixed-up frame.
                reset()
                null
            }
        }
    }

    fun reset() {
        havePart1 = false
        havePart2 = false
    }
}
