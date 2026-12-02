package org.universalcgm.drivers.libre2ble

import org.universalcgm.drivers.api.CheckStatus
import org.universalcgm.drivers.api.DiagnosticCheck
import org.universalcgm.drivers.api.DiagnosticReport
import java.time.Clock

/**
 * The driver's self-diagnosis report: the `ble.*` checks the SensorLab diagnostics screen
 * and the exportable report show. Pure function of the live status, the calibration list
 * and the alarm thresholds — no side effects.
 */
internal class DriverSelfDiagnosis(
    private val driverId: String,
    private val clock: Clock,
    private val provisioned: () -> Boolean,
    private val status: () -> StreamStatus,
    private val calibrationPairs: () -> List<RawCalibration.CalibrationPair>,
    private val alarmsEnabled: () -> Boolean,
) {
    fun build(): DiagnosticReport = DiagnosticReport(
        driverId = driverId,
        at = clock.instant(),
        checks = buildList {
            val s = status()
            add(DiagnosticCheck("ble.provisioned", if (provisioned()) CheckStatus.OK else CheckStatus.FAILED))
            add(
                DiagnosticCheck(
                    "ble.stream_phase",
                    when (s.phase) {
                        Libre2StreamEvent.Phase.STREAMING -> CheckStatus.OK
                        Libre2StreamEvent.Phase.FAILED -> CheckStatus.FAILED
                        Libre2StreamEvent.Phase.CONNECTING, Libre2StreamEvent.Phase.CONNECTED,
                        Libre2StreamEvent.Phase.AUTHENTICATING, null,
                        -> CheckStatus.WARNING
                        Libre2StreamEvent.Phase.CLOSED -> CheckStatus.WARNING
                    },
                ),
            )
            add(
                DiagnosticCheck(
                    "ble.frames",
                    when {
                        s.framesDecoded == 0L -> CheckStatus.FAILED
                        s.badFrames > s.framesDecoded -> CheckStatus.FAILED
                        else -> CheckStatus.OK
                    },
                ),
            )
            add(
                DiagnosticCheck(
                    "ble.calibration",
                    when {
                        status().estimateSource != null -> CheckStatus.OK // factory calibration answers
                        calibrationPairs().isEmpty() -> CheckStatus.WARNING // values are provisional
                        calibrationPairs().size == 1 -> CheckStatus.WARNING
                        else -> CheckStatus.OK
                    },
                ),
            )
            add(
                DiagnosticCheck(
                    "ble.alarms",
                    // Alarms run on every value (owner decision 2026-11-25), so the only
                    // failure mode is thresholds never having been configured.
                    if (!alarmsEnabled()) CheckStatus.WARNING else CheckStatus.OK,
                ),
            )
            add(DiagnosticCheck("libre2.values_unverified_by_design", CheckStatus.NOT_APPLICABLE))
        },
    )
}
