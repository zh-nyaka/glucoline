package org.universalcgm.drivers.libre2ble

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import org.universalcgm.drivers.libre2ble.SpeckCipher
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * Shared fixtures for the driver tests: a scripted stream source, a fixed clock, a
 * provisioned-sensor record, a valid BLE frame builder and a full simulated Gen2 sensor
 * (the NFC transceive function that answers the enable/FRAM exchange).
 */
internal val provisionedSensor = SensorProvisioning(
    uid = bytes(0x12, 0x34, 0x56, 0x78, 0x9A, 0xBC, 0x07, 0xE0),
    provisioning = bytes(0xDE, 0xAD, 0xBE, 0xEF, 0x91, 0x92, 0x93, 0x77, 0x88, 0x99, 0x01, 0x00),
    bleAddress = bytes(0x11, 0x22, 0x33, 0x44, 0x55, 0x66),
    enabledAt = Instant.parse("2026-11-25T10:00:00Z"),
)

internal class FakeSource : Libre2StreamSource {
    val openCount = MutableStateFlow(0)
    var events = flowOf<Libre2StreamEvent>()

    override fun openStream(
        provisioning: SensorProvisioning,
        sensorKey: ByteArray,
    ) = flow {
        openCount.value++
        emit(Libre2StreamEvent.State(Libre2StreamEvent.Phase.CONNECTING))
        emit(Libre2StreamEvent.State(Libre2StreamEvent.Phase.AUTHENTICATING))
        emit(Libre2StreamEvent.State(Libre2StreamEvent.Phase.STREAMING))
        emitAll(events)
        // A real transport never completes on its own: stay open until cancelled,
        // so the driver's reconnect loop is not triggered by a closed flow.
        awaitCancellation()
    }
}

internal class FixedClock(var now: Instant = Instant.parse("2026-11-25T12:00:00Z")) : Clock() {
    override fun getZone(): ZoneOffset = ZoneOffset.UTC
    override fun withZone(zone: java.time.ZoneId): Clock = this
    override fun instant(): Instant = now
}

internal fun driverFrame(sensorMinute: Int, currentAdc: Int): BleFrame =
    BleFrame.parse(driverPacket(sensorMinute, currentAdc))!!

/** The decrypted 46-byte packet behind [driverFrame] — the factory estimator consumes it. */
internal fun driverPacket(sensorMinute: Int, currentAdc: Int): ByteArray {
    val plain = ByteArray(46)
    writeDriverRecord(plain, 0, currentAdc) // trend record 0 = current sample
    plain[42] = (sensorMinute and 0xFF).toByte()
    plain[43] = ((sensorMinute ushr 8) and 0xFF).toByte()
    val crc = Gen2Crypto.crc16(plain.copyOfRange(2, 44))
    plain[44] = (crc and 0xFF).toByte()
    plain[45] = ((crc ushr 8) and 0xFF).toByte()
    return plain
}

/** A Frame event with its decrypted packet, as the transport now emits them. */
internal fun driverFrameEvent(sensorMinute: Int, currentAdc: Int): Libre2StreamEvent.Frame =
    Libre2StreamEvent.Frame(driverFrame(sensorMinute, currentAdc), driverPacket(sensorMinute, currentAdc))

private fun writeDriverRecord(plain: ByteArray, index: Int, adc: Int) {
    val bits = adc and 0x3FFF
    val off = 2 + 4 * index
    plain[off] = (bits and 0xFF).toByte()
    plain[off + 1] = ((bits ushr 8) and 0xFF).toByte()
    plain[off + 2] = ((bits ushr 16) and 0xFF).toByte()
    plain[off + 3] = ((bits ushr 24) and 0xFF).toByte()
}

/** A second sensor UID: a REPLACEMENT sensor for the calibration tests. */
internal val replacementSensorUid = bytes(0xAB, 0xCD, 0xEF, 0x01, 0x23, 0x45, 0x07, 0xE0)

internal fun simulatedSensorTransceive(uid: ByteArray = provisionedSensor.uid): (ByteArray) -> ByteArray? {
    val rootSlot = 1
    val sensorRandom = bytes(0x5F, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06)
    val counterBytes = bytes(0x01, 0x02, 0x03, 0x04)
    val salt = bytes(0x91, 0x92, 0x93)
    val prefix = bytes(0xDE, 0xAD, 0xBE, 0xEF)
    val epoch = bytes(0x12, 0x34)
    val context = bytes(0x60, 0x61, 0x62, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69, 0x6A, 0x6B, 0x6C, 0x6D, 0x6E, 0x6F)
    val body = sensorRandom + counterBytes + bytes(0xF1, 0xF2, 0xF3) + salt + prefix + epoch
    val challenge = body + bytes(
        (Gen2Crypto.crc16(body) and 0xFF),
        ((Gen2Crypto.crc16(body) ushr 8) and 0xFF),
    )
    val sensorKey = Gen2Crypto.deriveSensorKey(rootSlot, uid)!!
    val sessionKey = Gen2Crypto.deriveSessionKey(rootSlot, context)

    val fram = ByteArray(Gen2NfcSession.FRAM_BYTES).also { f ->
        f[4] = 3
        f[26] = 4
        f[27] = 3
        f[316] = 100.toByte()
        val record = (0x04B0).toLong() or (0x234L shl 26)
        val off = NfcFram.TREND_OFFSET + 6 * 3
        for (i in 0 until 6) f[off + i] = ((record ushr (8 * i)) and 0xFF).toByte()
        val starts = intArrayOf(0, 24, 320)
        val ends = intArrayOf(24, 320, 344)
        for (i in starts.indices) {
            val crc = Gen2Crypto.crc16(f.copyOfRange(starts[i] + 2, ends[i]))
            f[starts[i]] = (crc and 0xFF).toByte()
            f[starts[i] + 1] = ((crc ushr 8) and 0xFF).toByte()
        }
    }
    val exchange = Gen2Crypto.newExchange()
    prefix.copyInto(exchange.streamPrefix)
    salt.copyInto(exchange.salt)
    epoch.copyInto(exchange.nfcEpoch)
    val dataNonce = Gen2Crypto.makeDataNonce(exchange, Gen2Crypto.Transport.NFC)

    fun authNonce(step: Int): ByteArray {
        val counter = (counterBytes[0].toInt() and 0xFF) or
            ((counterBytes[1].toInt() and 0xFF) shl 8) or
            ((counterBytes[2].toInt() and 0xFF) shl 16) or
            ((counterBytes[3].toInt() and 0xFF) shl 24)
        return ByteArray(8).also { n ->
            n[1] = salt[0]
            n[2] = salt[1]
            n[3] = (salt[2].toInt() and 0x7F).toByte()
            val word = counter + step
            for (i in 0 until 4) n[4 + i] = (word ushr (8 * i)).toByte()
        }
    }

    return { command ->
        when {
            command.contentEquals(bytes(0x02, 0xA1, 0x07, 0x22)) ->
                byteArrayOf(0x00, 0x00, 0x00, rootSlot.toByte(), 0x00)
            command.size == 4 && command[3] == 0x20.toByte() -> byteArrayOf(0x00) + challenge
            command.size == 19 && command[3] == 0x1F.toByte() -> {
                val payload = SpeckCipher.cryptCtr(sensorKey, authNonce(0), command.copyOfRange(4, 19))
                val hostRandom = payload.copyOfRange(0, 7)
                val enc = SpeckCipher.cryptCtr(sensorKey, authNonce(1), hostRandom + context)
                val crc = Gen2Crypto.crc16(enc)
                ByteArray(9) + enc + bytes(crc and 0xFF, (crc ushr 8) and 0xFF)
            }
            command.size == 6 && command[3] == 0x21.toByte() -> {
                val firstBlock = command[4].toInt() and 0xFF
                val count = (command[5].toInt() and 0xFF) + 1
                val plain = fram.copyOfRange(firstBlock * 8, (firstBlock + count) * 8)
                val enc = Gen2Crypto.decryptNfcBlocks(sessionKey, dataNonce, firstBlock, plain)
                ByteArray(9) + enc
            }
            else -> null
        }
    }
}
