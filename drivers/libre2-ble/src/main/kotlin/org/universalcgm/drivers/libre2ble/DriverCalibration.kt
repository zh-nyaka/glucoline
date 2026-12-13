package org.universalcgm.drivers.libre2ble


/**
 * The driver's finger-stick calibration list: the single owner of the [RawCalibration]
 * value (the anchored fit) and of the "pair added → persist + log" rules. The driver's
 * public calibration API ([Libre2BleDriver.addCalibrationPair] and friends) delegates here.
 *
 * Owner rule 2026-11-30: «если датчик менялся, то прошлые калибровки к нему не относятся».
 * Raw ADC scales differ per physical sensor, so pairs are worthless after a replacement.
 * Every pair therefore belongs to ONE sensor, identified by its NFC UID ([sensorUid]);
 * [onSensor] drops the list whenever a different sensor is seen (NFC enable, NFC scan) or
 * [dropForSensorChange] when the stream detects a replacement ([StreamFrameHandler]).
 */
internal class DriverCalibration(
    private val sink: ((ByteArray?, List<RawCalibration.CalibrationPair>) -> Unit)?,
    private val logger: DriverEventLogger,
) {
    var current: RawCalibration = RawCalibration()
        private set

    /**
     * UID of the sensor the stored pairs were measured against; null while there are no
     * pairs. Raw values of any other sensor must never be fed through this calibration.
     */
    var sensorUid: ByteArray? = null
        private set

    /** The estimate source for [SensorReadingPipeline]. */
    fun provider(): () -> RawCalibration = { current }

    /**
     * Restores persisted pairs of ONE sensor (e.g. after a process restart) — keeps the
     * NEWEST pairs. The caller ([Libre2BleDriver.restoreCalibration]) has already checked
     * that [uid] is the provisioned sensor.
     */
    fun restore(uid: ByteArray?, pairs: List<RawCalibration.CalibrationPair>) {
        if (pairs.isEmpty()) return
        sensorUid = uid?.copyOf()
        current = RawCalibration(pairs.sortedBy { it.sensorMinute }.takeLast(RawCalibration.MAX_PAIRS))
    }

    /** Drops every pair (owner request 2026-11-26: reset from Настройки, «Диабет» tab). */
    fun clear() {
        val dropped = current.pairs().size
        current = RawCalibration()
        sensorUid = null
        sink?.invoke(null, emptyList())
        // Logged like the sensor-change drop: «почему значение стало черновым» is
        // answerable from the report alone (owner request 2026-12-07).
        if (dropped > 0) {
            logger.info("ble.calibration_cleared", mapOf("pairs_dropped" to dropped.toString()))
        }
    }

    /**
     * Drops every pair because the sensor was REPLACED (owner rule 2026-11-30). Used both
     * for an identified replacement (via [onSensor]) and a stream-detected one (minute
     * regression) — the pairs' raw scale belonged to the previous physical sensor.
     */
    fun dropForSensorChange() {
        val dropped = current.pairs().size
        current = RawCalibration()
        sensorUid = null
        sink?.invoke(null, emptyList())
        if (dropped > 0) {
            logger.info("ble.calibration_sensor_changed", mapOf("pairs_dropped" to dropped.toString()))
        }
    }

    /**
     * Records the UID of the sensor the raw values now come from (NFC enable, NFC scan).
     * A pair list that belongs to a different — or unknown — sensor is dropped: minutes
     * and raw scales are per-sensor and never comparable across sensors.
     *
     * @return true when the sensor changed and existing pairs were dropped.
     */
    fun onSensor(uid: ByteArray): Boolean {
        val known = sensorUid?.contentEquals(uid) == true
        if (current.pairs().isEmpty() || known) {
            sensorUid = uid.copyOf()
            return false
        }
        dropForSensorChange()
        sensorUid = uid.copyOf()
        return true
    }

    /**
     * Adds a finger-stick reference pair (a manual meter reading taken alongside the
     * current raw value). Since 2026-11-26 every NEW meter entry auto-calibrates, so the
     * list is capped to the newest [RawCalibration.MAX_PAIRS] + 2 pairs.
     *
     * Owner request 2026-12-13 («не принимай калибровки, если они не подходят»): a pair
     * that disagrees with the current line by more than [MAX_DEVIATION_MG_DL] is
     * rejected with a log entry, instead of silently bending the fit (the poisoned lines
     * of 2026-12-12/13: raw 914→74 while raw 932→117 — pairs taken on fast drops).
     */
    fun addPair(rawAdc: Int, meterMgDl: Double, sensorMinute: Int) {
        val pair = RawCalibration.CalibrationPair(rawAdc = rawAdc, meterMgDl = meterMgDl, sensorMinute = sensorMinute)
        // Owner request 2026-12-13 («не принимай калибровки, если они не подходят»):
        // with ≥2 pairs the line is real — a new point must land within
        // [MAX_DEVIATION_MG_DL] of it. With 0-1 pairs the slope is still the placeholder,
        // so only range sanity applies (a typo or a "LO/HI" display).
        val fittable = current.pairs().size >= 2
        val outlier = if (fittable) {
            kotlin.math.abs(current.estimate(rawAdc).mgDl - meterMgDl) > MAX_DEVIATION_MG_DL
        } else {
            meterMgDl !in PLACEHOLDER_TOLERANCE_MG_DL_RANGE
        }
        if (outlier) {
            logger.warning(
                "ble.calibration_pair_rejected",
                mapOf(
                    "raw" to rawAdc.toString(),
                    "meter_mgdl" to meterMgDl.toString(),
                    "reason" to if (fittable) "deviates_from_line" else "out_of_meter_range",
                ),
            )
            return
        }
        current = RawCalibration(
            (current.pairs() + pair).sortedBy { it.sensorMinute }.takeLast(RawCalibration.MAX_PAIRS + 2),
        )
        sink?.invoke(sensorUid, current.pairs())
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

    private companion object {
        /**
         * A new pair must land within this of the line the existing pairs already draw;
         * further away means the reading was taken on a fast move (blood vs interstitial
         * lag) or mistyped — it would poison the fit (owner report 2026-12-13: raw 914→74
         * while raw 932→117 — pairs taken on fast drops).
         */
        const val MAX_DEVIATION_MG_DL = 30.0

        /** Without any pair yet: a meter reading outside this range is a typo, not a scale. */
        val PLACEHOLDER_TOLERANCE_MG_DL_RANGE = 20.0..450.0
    }
}
