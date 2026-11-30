package org.universalcgm.sensorlab

import android.util.Base64
import org.universalcgm.drivers.libre2ble.Libre2BleDriver
import org.universalcgm.drivers.libre2ble.RawCalibration

/**
 * Persistence for the Libre 2 pipeline's user settings ([ResearchPrefs] file): calibration
 * pairs as "raw,meter,minute;…" (trivial to audit, nothing fancy), the NFC UID of the
 * sensor those pairs belong to, and the alarm thresholds. Restore happens on every driver
 * construction — after a process death nothing is lost.
 *
 * Owner rule 2026-11-30: pairs are stored WITH their sensor's UID, and [restorePairs]
 * hands them to the driver, which keeps only the pairs of the provisioned sensor — a
 * replaced sensor's calibrations never apply to the new one's raw scale.
 */
internal object CalibrationPrefs {
    /** Persists the pairs together with the UID of the sensor they were measured against. */
    fun save(sensorUid: ByteArray?, pairs: List<RawCalibration.CalibrationPair>) {
        val app = Libre2Wiring.application ?: return
        val editor = ResearchPrefs.prefs(app).edit()
        if (pairs.isEmpty()) {
            editor.remove(ResearchPrefs.KEY_CALIBRATION).remove(ResearchPrefs.KEY_CALIBRATION_SENSOR).apply()
            return
        }
        val value = pairs.joinToString(";") { "${it.rawAdc},${it.meterMgDl},${it.sensorMinute}" }
        editor.putString(ResearchPrefs.KEY_CALIBRATION, value)
        if (sensorUid != null) {
            editor.putString(ResearchPrefs.KEY_CALIBRATION_SENSOR, Base64.encodeToString(sensorUid, Base64.NO_WRAP))
        } else {
            editor.remove(ResearchPrefs.KEY_CALIBRATION_SENSOR)
        }
        editor.apply()
    }

    fun restorePairs(driver: Libre2BleDriver) {
        val app = Libre2Wiring.application ?: return
        val prefs = ResearchPrefs.prefs(app)
        val value = prefs.getString(ResearchPrefs.KEY_CALIBRATION, null) ?: return
        val pairs = value.split(';').mapNotNull { entry ->
            val parts = entry.split(',')
            if (parts.size != 3) return@mapNotNull null
            val raw = parts[0].toIntOrNull() ?: return@mapNotNull null
            val meter = parts[1].toDoubleOrNull() ?: return@mapNotNull null
            val minute = parts[2].toIntOrNull() ?: return@mapNotNull null
            runCatching { RawCalibration.CalibrationPair(rawAdc = raw, meterMgDl = meter, sensorMinute = minute) }
                .getOrNull()
        }
        val sensorUid = prefs.getString(ResearchPrefs.KEY_CALIBRATION_SENSOR, null)
            ?.let { stored -> runCatching { Base64.decode(stored, Base64.NO_WRAP) }.getOrNull() }
        if (!driver.restoreCalibration(sensorUid, pairs)) {
            // Dropped: another (or unknown) sensor — wipe the stale prefs so the decision
            // is one-time and the next meter reading starts the new sensor's calibration.
            prefs.edit().remove(ResearchPrefs.KEY_CALIBRATION).remove(ResearchPrefs.KEY_CALIBRATION_SENSOR).apply()
        }
    }

    fun restoreAlarmThresholds(driver: Libre2BleDriver) {
        val app = Libre2Wiring.application ?: return
        val prefs = ResearchPrefs.prefs(app)
        if (!prefs.getBoolean(ResearchPrefs.KEY_ALARM_ENABLED, false)) return
        val low = prefs.getFloat(ResearchPrefs.KEY_ALARM_LOW, 70f).toDouble()
        val high = prefs.getFloat(ResearchPrefs.KEY_ALARM_HIGH, 180f).toDouble()
        driver.setAlarmThresholds(low, high)
    }
}
