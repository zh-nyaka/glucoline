package org.universalcgm.sensorlab

import org.universalcgm.drivers.libre2ble.Libre2BleDriver
import org.universalcgm.drivers.libre2ble.RawCalibration

/**
 * Persistence for the Libre 2 pipeline's user settings ([ResearchPrefs] file): calibration
 * pairs as "raw,meter,minute;…" (trivial to audit, nothing fancy) and the alarm thresholds.
 * Restore happens on every driver construction — after a process death nothing is lost.
 */
internal object CalibrationPrefs {
    fun save(pairs: List<RawCalibration.CalibrationPair>) {
        val app = Libre2Wiring.application ?: return
        val value = pairs.joinToString(";") { "${it.rawAdc},${it.meterMgDl},${it.sensorMinute}" }
        ResearchPrefs.prefs(app).edit().putString(ResearchPrefs.KEY_CALIBRATION, value).apply()
    }

    fun restorePairs(driver: Libre2BleDriver) {
        val app = Libre2Wiring.application ?: return
        val value = ResearchPrefs.prefs(app).getString(ResearchPrefs.KEY_CALIBRATION, null) ?: return
        val pairs = value.split(';').mapNotNull { entry ->
            val parts = entry.split(',')
            if (parts.size != 3) return@mapNotNull null
            val raw = parts[0].toIntOrNull() ?: return@mapNotNull null
            val meter = parts[1].toDoubleOrNull() ?: return@mapNotNull null
            val minute = parts[2].toIntOrNull() ?: return@mapNotNull null
            runCatching { RawCalibration.CalibrationPair(rawAdc = raw, meterMgDl = meter, sensorMinute = minute) }
                .getOrNull()
        }
        driver.restoreCalibration(pairs)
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
