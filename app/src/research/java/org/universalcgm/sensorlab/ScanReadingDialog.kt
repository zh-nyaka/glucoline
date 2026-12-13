package org.universalcgm.sensorlab

import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.universalcgm.core.model.GlucoseParseResult
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.parseGlucoseInput
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.ui.TimeFormat
import org.universalcgm.core.ui.unitLabel
import org.universalcgm.drivers.libre2ble.Libre2BleDriver
import org.universalcgm.drivers.libre2ble.Libre2StreamEvent
import org.universalcgm.drivers.libre2ble.StreamStatus

/** The reading + calibration screen opened by a scan. */
@Composable
internal fun ScanReadingDialog(
    driver: Libre2BleDriver,
    status: StreamStatus,
    unit: GlucoseUnit,
    nfcError: String?,
    scanning: Boolean,
    onDismiss: () -> Unit,
    /**
     * The finger-stick value just used to calibrate — saved as a meter reading too (owner
     * report 2026-12-01: «возле часов правильно, над графиком нет»: the calibration reached
     * the driver, but the dashboard never saw the meter value).
     */
    onMeterValue: (Double) -> Unit = {},
    /** Owner request 2026-12-13: retry the NFC scan from the error screen without closing. */
    onRetry: (() -> Unit)? = null,
) {
    var calibrationInput by remember { mutableStateOf("") }
    var calibrationError by remember { mutableStateOf(false) }
    val unitName = unitLabel(unit)
    val estimate = status.currentEstimateMgDl

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ble_reading_title)) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth(),
            ) {
                val lastAt = status.lastFrameAt
                val staleData = lastAt != null &&
                    java.time.Duration.between(lastAt, java.time.Instant.now()).toMinutes() >= 5
                if (scanning) {
                    // While an NFC scan is running: loading, NOT the previous value.
                    CircularProgressIndicator()
                    Text(stringResource(R.string.ble_scanning), style = MaterialTheme.typography.bodyMedium)
                } else if (nfcError != null) {
                    // Owner request 2026-11-26: a FAILED scan never shows the previous
                    // glucose value — the error alone.
                    Text(
                        if (nfcError == "estimate_implausible") {
                            stringResource(R.string.ble_estimate_implausible)
                        } else {
                            stringResource(R.string.ble_nfc_failed, nfcError)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    // Owner request 2026-12-13: retry without closing the dialog.
                    onRetry?.let { retry ->
                        Button(
                            onClick = retry,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(stringResource(R.string.ble_scan_retry)) }
                    }
                } else if (staleData && estimate == null) {
                    Text(
                        stringResource(R.string.ble_waiting_fresh, TimeFormat.time(lastAt!!)),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        stringResource(R.string.ble_phase, phaseLabel(status.phase, status.phaseDetail)),
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else if (estimate == null) {
                    Text(stringResource(R.string.ble_reading_tap_hint), style = MaterialTheme.typography.bodyMedium)
                    if (status.phase == Libre2StreamEvent.Phase.STREAMING) {
                        Text(stringResource(R.string.ble_warmup_hint), style = MaterialTheme.typography.bodySmall)
                    } else {
                        Text(
                            stringResource(R.string.ble_phase, phaseLabel(status.phase, status.phaseDetail)),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                } else {
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(GlucoseFormat.value(estimate, unit), style = MaterialTheme.typography.displayLarge)
                        status.trend?.let {
                            Text(
                                org.universalcgm.core.model.TrendDirection.arrowGlyph(it),
                                style = MaterialTheme.typography.displayMedium,
                                modifier = Modifier.padding(bottom = 8.dp),
                            )
                        }
                    }
                    Text(unitName, style = MaterialTheme.typography.titleMedium)
                }
                // Where the shown value came from: an NFC scan or the BLE stream.
                val nfcAt = status.lastNfcAt
                val frameAt = status.lastFrameAt
                if (status.lastSourceNfc && nfcAt != null) {
                    Text(stringResource(R.string.ble_reading_from_nfc, TimeFormat.time(nfcAt)), style = MaterialTheme.typography.bodySmall)
                } else if (frameAt != null) {
                    Text(stringResource(R.string.ble_reading_from_ble, TimeFormat.time(frameAt)), style = MaterialTheme.typography.bodySmall)
                }

                // Finger-stick calibration, right where the value is (owner request
                // 2026-11-26). The raw itself is NOT displayed (owner request 2026-11-26).
                val raw = status.currentRawAdc
                OutlinedTextField(
                    value = calibrationInput,
                    onValueChange = {
                        calibrationInput = it
                        calibrationError = false
                    },
                    label = { Text(stringResource(R.string.ble_calibration_value, unitName), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    isError = calibrationError,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (calibrationError) {
                    Text(stringResource(R.string.ble_calibration_invalid), style = MaterialTheme.typography.bodySmall)
                }
                Button(
                    onClick = {
                        when (val parsed = parseGlucoseInput(calibrationInput, unit)) {
                            is GlucoseParseResult.Valid -> {
                                if (raw == null || raw <= 0) {
                                    calibrationError = true
                                } else {
                                    driver.addCalibrationPair(
                                        rawAdc = raw,
                                        meterMgDl = parsed.mgDl,
                                        sensorMinute = status.sensorMinute,
                                    )
                                    onMeterValue(parsed.mgDl)
                                    calibrationInput = ""
                                }
                            }
                            else -> calibrationError = true
                        }
                    },
                    enabled = raw != null,
                ) { Text(stringResource(R.string.ble_calibration_add)) }
                Text(
                    stringResource(R.string.ble_calibration_pairs, driver.calibrationPairs().size),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.ble_reading_close)) }
        },
    )
}

