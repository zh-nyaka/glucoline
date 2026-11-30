package org.universalcgm.sensorlab

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import org.universalcgm.drivers.libre2ble.Libre2StreamEvent

/** Human-readable NFC enable failure (stage codes from Gen2NfcSession). */
@Composable
internal fun enableFailureText(stage: String?): String = when (stage) {
    "tag_lost", "io" -> stringResource(R.string.ble_enable_failed_tag_lost)
    "not_security_gen2" -> stringResource(R.string.ble_enable_failed_not_gen2)
    "not_ti_manufacturer" -> stringResource(R.string.ble_enable_failed_not_ti)
    "no_nfcv" -> stringResource(R.string.ble_enable_failed_no_nfcv)
    else -> stringResource(R.string.ble_enable_failed_generic, stage ?: "?")
}

@Composable
internal fun phaseLabel(phase: Libre2StreamEvent.Phase?, detail: String? = null): String = when (phase) {
    Libre2StreamEvent.Phase.CONNECTED -> stringResource(R.string.ble_phase_connected)
    Libre2StreamEvent.Phase.AUTHENTICATING -> stringResource(R.string.ble_phase_authenticating)
    Libre2StreamEvent.Phase.STREAMING -> stringResource(R.string.ble_phase_streaming)
    Libre2StreamEvent.Phase.CONNECTING -> when (detail) {
        "bonding" -> stringResource(R.string.ble_phase_bonding)
        else -> stringResource(R.string.ble_phase_connecting)
    }
    Libre2StreamEvent.Phase.CLOSED -> when (detail) {
        // GATT_CONN_FAIL_ESTABLISH / GATT_ERROR while another app (Juggluco on the same
        // phone!) holds the sensor's single connection.
        "status_147", "status_133" -> stringResource(R.string.ble_phase_busy)
        "bond_failed" -> stringResource(R.string.ble_phase_bond_failed)
        else -> stringResource(R.string.ble_phase_closed)
    }
    Libre2StreamEvent.Phase.FAILED -> when (detail) {
        "bluetooth_permission" -> stringResource(R.string.ble_phase_no_permission)
        "bluetooth_off" -> stringResource(R.string.ble_phase_bt_off)
        "bad_address" -> stringResource(R.string.ble_phase_bad_address)
        "write_133" -> stringResource(R.string.ble_phase_write_retry)
        else -> stringResource(R.string.ble_phase_failed, detail ?: "?")
    }
    null -> stringResource(R.string.ble_phase_connecting)
}

/**
 * Owner-requested stable UI contract (2026-11-25, amended the same day: works without
 * calibration): which threshold-breach line a reading shows. Pinned by [ReadingBreachTest].
 */
internal fun readingBreach(
    estimateMgDl: Double?,
    lowMgDl: Double?,
    highMgDl: Double?,
): Int? = when {
    estimateMgDl == null -> null
    lowMgDl != null && estimateMgDl <= lowMgDl -> R.string.ble_reading_below_low
    highMgDl != null && estimateMgDl >= highMgDl -> R.string.ble_reading_above_high
    else -> null
}
