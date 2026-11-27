package org.universalcgm.sensorlab

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import org.universalcgm.core.model.GlucoseParseResult
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.parseGlucoseInput
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.ui.TimeFormat
import org.universalcgm.core.ui.unitLabel
import org.universalcgm.drivers.libre2ble.Libre2BleDriver
import org.universalcgm.drivers.libre2ble.Libre2StreamEvent

/**
 * The «Сканировать датчик» flow used by the dashboard card (owner redesign 2026-11-26):
 * one tap arms an NFC glucose read; a tap on an UNPROVISIONED sensor goes through the
 * enable-streaming confirmation first. The reading dialog carries the finger-stick
 * calibration input — no raw values, no quality remarks (owner requests 2026-11-26).
 */
internal class NfcScanArming {
    var pending by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    /** Observes scan outcomes into [error]/[pending]; call once per screen. */
    @Composable
    fun observe(container: AppContainer) {
        LaunchedEffect(container) {
            FlavorBle.nfcReadResult.collect { outcome ->
                when (outcome) {
                    is Libre2BleDriver.NfcOutcome.Success -> {
                        error = null
                        pending = false
                    }
                    is Libre2BleDriver.NfcOutcome.Failed -> {
                        error = outcome.stage
                        pending = false
                    }
                    null -> Unit
                }
            }
        }
    }

    /** The arm window is 60 s; the spinner must not hang beyond it. */
    @Composable
    fun timeoutWatch() {
        LaunchedEffect(pending) {
            if (pending) {
                delay(70_000)
                pending = false
            }
        }
    }

    fun start(context: android.content.Context, container: AppContainer) {
        error = null
        pending = true
        FlavorBle.resetNfcReadResult()
        if (FlavorBle.driver(container).provisioned) {
            try {
                Libre2StreamService.start(context)
            } catch (_: RuntimeException) {
            }
        }
        container.nfc.arm(readGlucose = true)
    }
}

/** Enable-streaming state for a sensor that is not provisioned yet. */
internal class EnableArming {
    var pending by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    @Composable
    fun observe(container: AppContainer, onEnabled: () -> Unit) {
        LaunchedEffect(container) {
            FlavorBle.enableResult.collect { outcome ->
                when (outcome) {
                    is FlavorBle.EnableOutcome.Success -> {
                        error = null
                        pending = false
                        onEnabled()
                    }
                    is FlavorBle.EnableOutcome.Failed -> {
                        error = outcome.stage
                        pending = false
                    }
                    null -> Unit
                }
            }
        }
    }

    @Composable
    fun timeoutWatch() {
        LaunchedEffect(pending) {
            if (pending) {
                delay(70_000)
                pending = false
            }
        }
    }

    fun start(context: android.content.Context, container: AppContainer) {
        error = null
        pending = true
        container.nfc.arm(enableBleStreaming = true)
    }

    fun dismissError() {
        error = null
    }
}

/** Card-styled «Сканировать датчик» for the dashboard row (research builds only). */
@Composable
internal fun DashboardScanCard(container: AppContainer, modifier: Modifier = Modifier) {
    val driver = remember(container) { FlavorBle.driver(container) }
    var provisioned by remember(container) { mutableStateOf(driver.provisioned) }
    val appSettings by container.settings.settings.collectAsStateWithLifecycle(initialValue = null)
    val unit = appSettings?.unit ?: GlucoseUnit.MMOL_L
    val status by driver.streamStatus.collectAsStateWithLifecycle()
    var showReading by remember { mutableStateOf(false) }
    var confirmEnable by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val scanArming = remember { NfcScanArming() }
    val enableArming = remember { EnableArming() }
    scanArming.observe(container)
    scanArming.timeoutWatch()
    enableArming.observe(container) {
        provisioned = true
        showReading = true
    }
    enableArming.timeoutWatch()

    Card(
        onClick = {
            if (provisioned) {
                scanArming.start(context, container)
                showReading = true
            } else {
                confirmEnable = true
            }
        },
        modifier = modifier,
        colors = androidx.compose.material3.CardDefaults.cardColors(
            // Owner request 2026-11-27: the SAME green as the rest of the app —
            // the theme primary (teal green) used by the glucose line and TIR ring,
            // not a standalone dark-green shade.
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
        ),
    ) {
        Column(
            Modifier.fillMaxWidth().fillMaxHeight().padding(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            if (enableArming.pending) {
                CircularProgressIndicator(Modifier.heightIn(max = 28.dp))
            } else {
                Text(stringResource(R.string.ble_scan_button), style = MaterialTheme.typography.titleSmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
            Text(stringResource(R.string.ble_scan_card_hint), style = MaterialTheme.typography.labelSmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }

    if (confirmEnable) {
        AlertDialog(
            onDismissRequest = { confirmEnable = false },
            title = { Text(stringResource(R.string.ble_enable_confirm_title)) },
            text = { Text(stringResource(R.string.ble_enable_confirm_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmEnable = false
                    enableArming.start(context, container)
                }) { Text(stringResource(R.string.ble_enable_confirm_yes)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmEnable = false }) { Text(stringResource(R.string.ble_cancel)) }
            },
        )
    }
    enableArming.error?.let { stage ->
        AlertDialog(
            onDismissRequest = enableArming::dismissError,
            title = { Text(stringResource(R.string.ble_enable_failed_title)) },
            text = { Text(enableFailureText(stage)) },
            confirmButton = {
                TextButton(onClick = enableArming::dismissError) { Text(stringResource(R.string.ble_reading_close)) }
            },
        )
    }

    if (showReading) {
        ScanReadingDialog(
            driver = driver,
            status = status,
            unit = unit,
            nfcError = scanArming.error,
            scanning = scanArming.pending,
            onDismiss = { showReading = false },
        )
    }
}

/** «Забыть датчик» under the dashboard cards (research builds only). */
@Composable
internal fun DashboardForgetSensor(container: AppContainer) {
    val driver = remember(container) { FlavorBle.driver(container) }
    if (!driver.provisioned) return
    OutlinedButton(onClick = { driver.forget() }) {
        Text(stringResource(R.string.ble_forget_button))
    }
}

/** The reading + calibration screen opened by a scan. */
@Composable
internal fun ScanReadingDialog(
    driver: Libre2BleDriver,
    status: Libre2BleDriver.StreamStatus,
    unit: GlucoseUnit,
    nfcError: String?,
    scanning: Boolean,
    onDismiss: () -> Unit,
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
                    label = { Text(stringResource(R.string.ble_calibration_value, unitName)) },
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
