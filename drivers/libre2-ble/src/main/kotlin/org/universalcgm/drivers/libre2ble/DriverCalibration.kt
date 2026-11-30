package org.universalcgm.drivers.libre2ble


/**
 * The driver's finger-stick calibration list: the single owner of the [RawCalibration]
 * value (the anchored fit) and of the "pair added → persist + log" rules. The driver's
 * public calibration API ([Libre2BleDriver.addCalibrationPair] and friends) delegates here.
 */
internal class DriverCalibration(
    private val sink: ((List<RawCalibration.CalibrationPair>) -> Unit)?,
    private val logger: DriverEventLogger,
) {
    var current: RawCalibration = RawCalibration()
        private set

    /** The estimate source for [SensorReadingPipeline]. */
    fun provider(): () -> RawCalibration = { current }

    /** Restores persisted pairs (e.g. after a process restart) — keeps the NEWEST pairs. */
    fun restore(pairs: List<RawCalibration.CalibrationPair>) {
        if (pairs.isEmpty()) return
        current = RawCalibration(pairs.sortedBy { it.sensorMinute }.takeLast(RawCalibration.MAX_PAIRS))
    }

    /** Drops every pair (owner request 2026-11-26: reset from Настройки). */
    fun clear() {
        current = RawCalibration()
        sink?.invoke(emptyList())
    }

    /**
     * Adds a finger-stick reference pair (a manual meter reading taken alongside the
     * current raw value). Since 2026-11-26 every NEW meter entry auto-calibrates, so the
     * list is capped to the newest [RawCalibration.MAX_PAIRS] + 2 pairs.
     */
    fun addPair(rawAdc: Int, meterMgDl: Double, sensorMinute: Int) {
        val pair = RawCalibration.CalibrationPair(rawAdc = rawAdc, meterMgDl = meterMgDl, sensorMinute = sensorMinute)
        current = RawCalibration(
            (current.pairs() + pair).sortedBy { it.sensorMinute }.takeLast(RawCalibration.MAX_PAIRS + 2),
        )
        sink?.invoke(current.pairs())
        // Logged so "калибровка не ставится" is answerable from the report alone: the pair
        // actually stored, its sensor minute and the resulting pair count (owner report
        // 2026-11-26).
        logger.info(
            "ble.calibration_pair_added",
            mapOf(
                "raw" to rawAdc.toString(),
                "meter_mgdl" to meterMgDl.toString(),
                "sensor_minute" to sensorMinute.toString(),
                "pairs" to current.pairs().size.toString(),
            ),
        )
    }
}
