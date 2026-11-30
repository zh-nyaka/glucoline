package org.universalcgm.sensorlab

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.universalcgm.drivers.libre2ble.InMemorySensorProvisioningStore
import org.universalcgm.drivers.libre2ble.Libre2BleDriver
import org.universalcgm.drivers.libre2ble.Libre2StreamSource
import org.universalcgm.drivers.libre2ble.RawCalibration
import org.universalcgm.drivers.libre2ble.SensorProvisioning
import java.time.Clock
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The persisted-calibration format and its 2026-11-30 migration (owner report
 * «какие огромные отличия от глюкометра»): pairs are stored WITH their sensor's UID, and
 * pairs that cannot be attributed to the provisioned sensor — including the legacy
 * untagged list, which on the owner's device mixed TWO sensors — are dropped and wiped,
 * never applied to the new sensor's raw scale.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CalibrationPrefsMigrationTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val sensorUid = byteArrayOf(0x12, 0x34, 0x56, 0x78.toByte(), 0x9A.toByte(), 0xBC.toByte(), 0x07, 0xE0.toByte())

    private fun provisioning(uid: ByteArray = sensorUid) = SensorProvisioning(
        uid = uid,
        provisioning = byteArrayOf(0xDE.toByte(), 0xAD.toByte(), 0xBE.toByte(), 0xEF.toByte(), 0x91.toByte(), 0x92.toByte(), 0x93.toByte(), 0x77, 0x88.toByte(), 0x99.toByte(), 0x01, 0x00),
        bleAddress = byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55, 0x66),
        enabledAt = Instant.parse("2026-11-28T07:00:00Z"),
    )

    private fun driver(scope: kotlinx.coroutines.CoroutineScope, vararg uids: ByteArray): Libre2BleDriver {
        Libre2Wiring.init(app)
        val store = InMemorySensorProvisioningStore()
        uids.forEach { store.save(provisioning(it)) }
        return Libre2BleDriver(NoopSource(), store, scope, Clock.systemUTC())
    }

    @Test
    fun `legacy untagged pairs are dropped and wiped - the owner's poisoned state`() = runTest {
        val prefs = ResearchPrefs.prefs(app)
        // The exact pre-2026-11-30 device state: one untagged list mixing the previous
        // sensor (minute 18183) with the current one (minutes 2709/2771).
        prefs.edit().putString(ResearchPrefs.KEY_CALIBRATION, "1505,162.16,18183;2055,187.39,2709;1226,97.30,2771").apply()

        val driver = driver(this, sensorUid)
        CalibrationPrefs.restorePairs(driver)

        // The mixed list is never applied: values stay on the placeholder scale.
        assertTrue(driver.calibrationPairs().isEmpty())
        // And the wipe is one-time: the stale list is gone from the prefs.
        assertNull(prefs.getString(ResearchPrefs.KEY_CALIBRATION, null))
    }

    @Test
    fun `pairs of another sensor are dropped at restore`() = runTest {
        val prefs = ResearchPrefs.prefs(app)
        val otherSensor = byteArrayOf(0xAB.toByte(), 0xCD.toByte(), 0xEF.toByte(), 0x01, 0x23, 0x45, 0x07, 0xE0.toByte())
        CalibrationPrefs.save(
            otherSensor,
            listOf(RawCalibration.CalibrationPair(1505, 162.16, sensorMinute = 18183)),
        )

        val driver = driver(this, sensorUid)
        CalibrationPrefs.restorePairs(driver)

        assertTrue(driver.calibrationPairs().isEmpty())
        assertNull(prefs.getString(ResearchPrefs.KEY_CALIBRATION, null))
    }

    @Test
    fun `tagged pairs of the provisioned sensor survive a restart`() = runTest {
        val pairs = listOf(
            RawCalibration.CalibrationPair(2055, 187.39, sensorMinute = 2709),
            RawCalibration.CalibrationPair(1226, 97.30, sensorMinute = 2771),
        )
        CalibrationPrefs.save(sensorUid, pairs)

        val driver = driver(this, sensorUid)
        CalibrationPrefs.restorePairs(driver)

        assertEquals(2, driver.calibrationPairs().size)
        // The newest pair still anchors the fit (raw 1226 reproduces the meter value).
        assertEquals(97.30, driver.streamStatus.value.calibration!!.estimate(1226).mgDl, 1e-9)
    }

    private class NoopSource : Libre2StreamSource {
        override fun openStream(provisioning: SensorProvisioning, sensorKey: ByteArray): Flow<org.universalcgm.drivers.libre2ble.Libre2StreamEvent> =
            flow { }
    }
}
