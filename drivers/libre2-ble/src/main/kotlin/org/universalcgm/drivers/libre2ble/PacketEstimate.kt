package org.universalcgm.drivers.libre2ble

/**
 * One glucose estimate produced OUTSIDE the finger-stick calibration: the research
 * flavor's Abbott factory-calibration bridge (drivers/libre2-abbott) turns a decrypted
 * sensor reading into the same number LibreLink would display.
 *
 * The driver treats it as the AUTHORITATIVE value while present: the measurement is
 * marked [org.universalcgm.core.model.QualityStatus.FACTORY], the trend arrow comes
 * from [rateMgDlPerMin] (the algorithm's own rate, when it reports one) and the status
 * shows [source]. When the bridge returns no value for a reading, the driver silently
 * falls back to the finger-stick [RawCalibration] estimate — the bridge failing must
 * never stop the stream.
 *
 * @param mgDl glucose in mg/dL (the Abbott algorithm's unit)
 * @param rateMgDlPerMin the algorithm's rate of change, or null when not determined
 * @param source short identifier for status/diagnostics, e.g. "abbott"
 */
data class PacketEstimate(
    val mgDl: Double,
    val rateMgDlPerMin: Double?,
    val source: String,
)
