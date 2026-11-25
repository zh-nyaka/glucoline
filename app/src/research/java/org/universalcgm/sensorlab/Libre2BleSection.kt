package org.universalcgm.sensorlab

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.universalcgm.core.model.ConnectionState
import org.universalcgm.core.model.GlucoseParseResult
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.ui.StatusCard
import org.universalcgm.core.ui.StatusKind
import org.universalcgm.core.ui.TimeFormat
import org.universalcgm.core.ui.unitLabel
import org.universalcgm.drivers.libre2ble.Libre2BleDriver
import org.universalcgm.drivers.libre2ble.Libre2StreamEvent
import org.universalcgm.features.sensorlab.SensorLabViewModel
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * SensorLab section for the Libre 2 BLE research driver (research flavor only). Purely
 * instrumental: status, enable (NFC), start/stop, finger-stick calibration, alarms. All
 * values follow the app's glucose unit (mmol/L by default) and stay UNVERIFIED/UNCALIBRATED.
 */
@Composable
fun Libre2BleSection(container: AppContainer, viewModel: SensorLabViewModel) {
    val driver = remember(container) { FlavorBle.driver(container) }
    val status by driver.streamStatus.collectAsStateWithLifecycle()
    val state by driver.observeState()
        .collectAsStateWithLifecycle(initialValue = ConnectionState.Idle)
    val appSettings by container.settings.settings.collectAsStateWithLifecycle(initialValue = null)
    val unit = appSettings?.unit ?: GlucoseUnit.MMOL_L
    var provisioned by remember(container) { mutableStateOf(driver.provisioned) }
    val scope = rememberCoroutineScope()
    var confirmEnable by remember { mutableStateOf(false) }
    var showReading by remember { mutableStateOf(false) }
    var enableError by remember { mutableStateOf<String?>(null) }
    var nfcError by remember { mutableStateOf<String?>(null) }
    var nfcScanPending by remember { mutableStateOf(false) }

    // Safety: the NFC arm window is 60 s; after that the "scanning" state must not hang.
    androidx.compose.runtime.LaunchedEffect(nfcScanPending) {
        if (nfcScanPending) {
            kotlinx.coroutines.delay(70_000)
            nfcScanPending = false
        }
    }
    val timeFormatter = remember {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
    }


    val connectPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        Manifest.permission.BLUETOOTH_CONNECT
    } else {
        null
    }
    val notificationPermission = if (Build.VERSION.SDK_INT >= 33) {
        Manifest.permission.POST_NOTIFICATIONS
    } else {
        null
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val permissionGranted = connectPermission == null ||
        ContextCompat.checkSelfPermission(context, connectPermission) == PackageManager.PERMISSION_GRANTED
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    androidx.compose.runtime.LaunchedEffect(container) {
        FlavorBle.nfcReadResult.collect { outcome ->
            when (outcome) {
                is Libre2BleDriver.NfcOutcome.Success -> {
                    nfcError = null
                    nfcScanPending = false
                }
                is Libre2BleDriver.NfcOutcome.Failed -> {
                    nfcError = outcome.stage
                    nfcScanPending = false
                }
                null -> Unit
            }
        }
    }

    // One tap on «Сканировать датчик» → after a successful NFC enable the stream starts by
    // itself (FlavorBle) and the reading screen opens here. Failures show up visibly.
    androidx.compose.runtime.LaunchedEffect(container) {
        FlavorBle.enableResult.collect { outcome ->
            when (outcome) {
                is FlavorBle.EnableOutcome.Success -> {
                    enableError = null
                    provisioned = driver.provisioned
                    // No auto-popup (owner request 2026-11-25): the reading screen opens
                    // only by pressing «Сканировать датчик».
                    if (!permissionGranted) {
                        permissionLauncher.launch(
                            listOfNotNull(connectPermission, notificationPermission).toTypedArray(),
                        )
                    }
                }
                is FlavorBle.EnableOutcome.Failed -> enableError = outcome.stage
                null -> Unit
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(R.string.ble_research_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        StatusCard(
            title = stringResource(org.universalcgm.core.ui.R.string.status_warning),
            kind = StatusKind.WARNING,
            message = stringResource(R.string.ble_research_warning),
        )

        if (!provisioned) {
            if (enableError != null) {
                StatusCard(
                    title = stringResource(R.string.ble_enable_failed_title),
                    kind = StatusKind.ERROR,
                    message = enableFailureText(enableError),
                )
            }
            Text(stringResource(R.string.ble_enable_hint), style = MaterialTheme.typography.bodyMedium)
            if (viewModel.bleEnableSupported) {
                Button(
                    onClick = { enableError = null; confirmEnable = true },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                ) {
                    Text(stringResource(R.string.ble_scan_button), style = MaterialTheme.typography.titleMedium)
                }
            }
        } else {
            Text(
                stringResource(
                    R.string.ble_enabled_at,
                    driver.provisioningSnapshot()?.let {
                        timeFormatter.format(it.enabledAt.atZone(ZoneId.systemDefault()))
                    } ?: "?",
                ),
                style = MaterialTheme.typography.bodyMedium,
            )

            val streaming = state is ConnectionState.Streaming
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        nfcError = null
                        showReading = true
                        if (permissionGranted) {
                            // The stream keeps running in the background…
                            Libre2StreamService.start(context)
                        } else {
                            permissionLauncher.launch(
                                listOfNotNull(connectPermission, notificationPermission).toTypedArray(),
                            )
                        }
                        // …and an armed NFC tap yields the instant Juggluco-style reading.
                        if (viewModel.nfcReadSupported) {
                            nfcScanPending = true
                            FlavorBle.resetNfcReadResult()
                            viewModel.startNfcGlucoseRead()
                        }
                    },
                    enabled = true,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                ) {
                    Text(stringResource(R.string.ble_scan_button), style = MaterialTheme.typography.titleMedium)
                }
            }
            PollModeSelector(driver)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { Libre2StreamService.stop(context) }, enabled = streaming) {
                    Text(stringResource(R.string.ble_stop_button))
                }
                OutlinedButton(onClick = {
                    driver.forget()
                    provisioned = driver.provisioned
                }) { Text(stringResource(R.string.ble_forget_button)) }
            }
            if (!permissionGranted) {
                StatusCard(
                    title = stringResource(org.universalcgm.core.ui.R.string.status_warning),
                    kind = StatusKind.WARNING,
                    message = stringResource(R.string.ble_permission_rationale),
                    actions = {
                        OutlinedButton(onClick = {
                            permissionLauncher.launch(
                                listOfNotNull(connectPermission, notificationPermission).toTypedArray(),
                            )
                        }) {
                            Text(stringResource(R.string.ble_permission_button))
                        }
                    },
                )
            } else if (streaming) {
                Text(stringResource(R.string.ble_service_running_note), style = MaterialTheme.typography.bodySmall)
            }

            // The sensor stopped advertising (hours without a receiver): the documented
            // remedy is one NFC tap to re-enable streaming — offered right here.
            if (status.connectionFailures >= 2 && viewModel.bleEnableSupported) {
                StatusCard(
                    title = stringResource(R.string.ble_reenable_title),
                    kind = StatusKind.WARNING,
                    message = stringResource(R.string.ble_reenable_text),
                    actions = {
                        Button(onClick = { enableError = null; confirmEnable = true }) {
                            Text(stringResource(R.string.ble_reenable_button))
                        }
                    },
                )
            }
            StatusCard(
                title = stringResource(
                    if (status.phase == Libre2StreamEvent.Phase.STREAMING) {
                        org.universalcgm.core.ui.R.string.status_ok
                    } else {
                        org.universalcgm.core.ui.R.string.status_info
                    },
                ),
                kind = if (status.phase == Libre2StreamEvent.Phase.STREAMING) StatusKind.OK else StatusKind.INFO,
                message = buildString {
                    append(stringResource(R.string.ble_phase, phaseLabel(status.phase, status.phaseDetail)))
                    append('\n')
                    val raw = status.currentRawAdc
                    if (raw != null) {
                        append(stringResource(R.string.ble_raw, raw))
                    } else {
                        append(stringResource(R.string.ble_raw_none))
                    }
                    val estimate = status.currentEstimateMgDl
                    if (estimate != null) {
                        append('\n')
                        val valueLabel = GlucoseFormat.value(estimate, unit) + " " + unitLabel(unit)
                        if (status.estimateProvisional) {
                            append(stringResource(R.string.ble_estimate_provisional, valueLabel))
                        } else {
                            append(stringResource(R.string.ble_estimate_calibrated, valueLabel))
                        }
                    }
                    status.sensorMinute?.let {
                        append('\n')
                        append(stringResource(R.string.ble_minute, it))
                    }
                    append('\n')
                    append(stringResource(R.string.ble_frames, status.framesReceived, status.framesDecoded))
                },
            )

            CalibrationCard(driver, status, unit)

            AlarmSettings(driver, unit)
        }

        StatusCard(
            title = stringResource(org.universalcgm.core.ui.R.string.status_info),
            kind = StatusKind.INFO,
            message = stringResource(R.string.ble_note),
        )
    }

    if (confirmEnable) {
        AlertDialog(
            onDismissRequest = { confirmEnable = false },
            title = { Text(stringResource(R.string.ble_enable_confirm_title)) },
            text = { Text(stringResource(R.string.ble_enable_confirm_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmEnable = false
                    viewModel.startNfcEnableBle()
                }) { Text(stringResource(R.string.ble_enable_confirm_yes)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmEnable = false }) { Text(stringResource(R.string.ble_cancel)) }
            },
        )
    }

    if (showReading) {
        ReadingDialog(
            status = status,
            unit = unit,
            thresholds = driver.alarmThresholds(),
            nfcError = nfcError,
            scanning = nfcScanPending,
            onDismiss = { showReading = false },
        )
    }
}

/** Human-readable NFC enable failure for the section (stage codes from Gen2NfcSession). */
@Composable
private fun enableFailureText(stage: String?): String = when (stage) {
    "tag_lost", "io" -> stringResource(R.string.ble_enable_failed_tag_lost)
    "not_security_gen2" -> stringResource(R.string.ble_enable_failed_not_gen2)
    "not_ti_manufacturer" -> stringResource(R.string.ble_enable_failed_not_ti)
    "no_nfcv" -> stringResource(R.string.ble_enable_failed_no_nfcv)
    else -> stringResource(R.string.ble_enable_failed_generic, stage ?: "?")
}

/**
 * The "scan result" screen (owner-requested stable UI, 2026-11-25: do not change behaviour —
 * one tap on «Сканировать датчик» must always lead here). Shows the latest CGM value large,
 * live-updating with every frame, with quality mark, age, raw value and threshold state.
 * Alarms and breach hints work without calibration (owner decision 2026-11-25).
 */
@Composable
private fun ReadingDialog(
    status: Libre2BleDriver.StreamStatus,
    unit: GlucoseUnit,
    thresholds: Pair<Double?, Double?>,
    nfcError: String?,
    scanning: Boolean,
    onDismiss: () -> Unit,
) {
    val estimate = status.currentEstimateMgDl
    val low = thresholds.first
    val high = thresholds.second
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ble_reading_title)) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth(),
            ) {
                val lastAt = status.lastFrameAt
                val staleData = lastAt != null &&
                    java.time.Duration.between(lastAt, java.time.Instant.now()).toMinutes() >= 5
                if (scanning) {
                    // While an NFC scan is running: loading, NOT the previous value
                    // (owner request 2026-11-25 — the old number must not masquerade as fresh).
                    androidx.compose.material3.CircularProgressIndicator()
                    Text(
                        stringResource(R.string.ble_scanning),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else if (staleData) {
                    // Data stopped arriving: never show the old number as current.
                    Text(
                        stringResource(R.string.ble_waiting_fresh, TimeFormat.time(lastAt!!)),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        stringResource(R.string.ble_phase, phaseLabel(status.phase, status.phaseDetail)),
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else if (estimate == null) {
                    Text(
                        stringResource(R.string.ble_reading_tap_hint),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (status.phase == Libre2StreamEvent.Phase.STREAMING) {
                        Text(
                            stringResource(R.string.ble_warmup_hint),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    } else {
                        Text(
                            stringResource(R.string.ble_phase, phaseLabel(status.phase, status.phaseDetail)),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                } else {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            GlucoseFormat.value(estimate, unit),
                            style = MaterialTheme.typography.displayLarge,
                        )
                        status.trend?.let {
                            Text(
                                org.universalcgm.core.model.TrendDirection.arrowGlyph(it),
                                style = MaterialTheme.typography.displayMedium,
                                modifier = Modifier.padding(bottom = 8.dp),
                            )
                        }
                    }
                    Text(unitLabel(unit), style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(
                            if (status.estimateProvisional) {
                                org.universalcgm.core.ui.R.string.quality_uncalibrated
                            } else {
                                org.universalcgm.core.ui.R.string.quality_unverified
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    readingBreach(estimate, low, high)?.let { breach ->
                        // Out-of-range is a STATE, not an error (owner request 2026-11-25).
                        val isLow = breach == R.string.ble_reading_below_low
                        StatusCard(
                            title = stringResource(
                                if (isLow) R.string.ble_breach_low_title else R.string.ble_breach_high_title,
                            ),
                            kind = StatusKind.WARNING,
                            message = stringResource(breach),
                        )
                    }
                }
                status.currentRawAdc?.let {
                    Text(
                        stringResource(R.string.ble_raw, it),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                // Where the shown value came from: an NFC scan or the BLE stream.
                val nfcAt = status.lastNfcAt
                val frameAt = status.lastFrameAt
                if (status.lastSourceNfc && nfcAt != null) {
                    Text(
                        stringResource(R.string.ble_reading_from_nfc, TimeFormat.time(nfcAt)),
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else if (frameAt != null) {
                    Text(
                        stringResource(R.string.ble_reading_from_ble, TimeFormat.time(frameAt)),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (nfcError != null) {
                    Text(
                        stringResource(R.string.ble_nfc_failed, nfcError),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (low == null && high == null) {
                    Text(stringResource(R.string.ble_reading_alarms_off), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.ble_reading_close)) }
        },
    )
}


/** Reading mode: continuous (every minute, the sensor's own rhythm) or battery-saving poll. */
@Composable
private fun PollModeSelector(driver: Libre2BleDriver) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences(ALARM_PREFS, android.content.Context.MODE_PRIVATE) }
    var minutes by remember(context) { mutableStateOf(prefs.getInt(KEY_POLL_MINUTES, 0)) }
    Text(stringResource(R.string.ble_poll_title), style = MaterialTheme.typography.titleSmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (option in listOf(0, 5, 10, 15)) {
            androidx.compose.material3.FilterChip(
                selected = minutes == option,
                onClick = {
                    minutes = option
                    prefs.edit().putInt(KEY_POLL_MINUTES, option).apply()
                    driver.setPollIntervalMinutes(option)
                },
                label = {
                    Text(
                        if (option == 0) {
                            stringResource(R.string.ble_poll_continuous)
                        } else {
                            stringResource(R.string.ble_poll_minutes, option)
                        },
                    )
                },
            )
        }
    }
}

/** Finger-stick calibration: optional since 2026-11-25, improves the provisional values. */
@Composable
private fun CalibrationCard(
    driver: Libre2BleDriver,
    status: Libre2BleDriver.StreamStatus,
    unit: GlucoseUnit,
) {
    var calibrationInput by remember { mutableStateOf("") }
    var calibrationError by remember { mutableStateOf(false) }
    val unitName = unitLabel(unit)

    Text(stringResource(R.string.ble_calibration_title), style = MaterialTheme.typography.titleSmall)
    Text(
        stringResource(R.string.ble_calibration_hint_optional, unitName),
        style = MaterialTheme.typography.bodySmall,
    )
    OutlinedTextField(
        value = calibrationInput,
        onValueChange = {
            calibrationInput = it
            calibrationError = false
        },
        label = { Text(stringResource(R.string.ble_calibration_value, unitName)) },
        isError = calibrationError,
        modifier = Modifier.fillMaxWidth(),
    )
    if (calibrationError) {
        Text(stringResource(R.string.ble_calibration_invalid), style = MaterialTheme.typography.bodySmall)
    }
    Button(
        onClick = {
            val raw = status.currentRawAdc
            when (val parsed = parse(calibrationInput, unit)) {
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
        enabled = status.currentRawAdc != null,
    ) { Text(stringResource(R.string.ble_calibration_add)) }
    Text(
        stringResource(R.string.ble_calibration_pairs, driver.calibrationPairs().size),
        style = MaterialTheme.typography.bodySmall,
    )
}

/**
 * Owner-requested stable UI contract (2026-11-25, amended the same day: works without
 * calibration): which threshold-breach line the «Сканировать датчик» reading shows.
 * Pinned by [ReadingBreachTest].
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

private fun parse(text: String, unit: GlucoseUnit) =
    org.universalcgm.core.model.parseGlucoseInput(text, unit)

@Composable
private fun phaseLabel(phase: Libre2StreamEvent.Phase?, detail: String? = null): String = when (phase) {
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

/** Threshold alarm settings: enable, low/high limits in the app's display unit. */
@Composable
private fun AlarmSettings(driver: Libre2BleDriver, unit: GlucoseUnit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences(ALARM_PREFS, android.content.Context.MODE_PRIVATE) }
    val unitName = unitLabel(unit)
    val initial = remember(context) { prefs.readAlarmConfig() }
    var enabled by remember(context) { mutableStateOf(initial.enabled) }
    var lowText by remember(context) {
        mutableStateOf(formatBound(initial.lowMgDl ?: 70.0, unit))
    }
    var highText by remember(context) {
        mutableStateOf(formatBound(initial.highMgDl ?: 180.0, unit))
    }
    var error by remember { mutableStateOf(false) }

    Text(stringResource(R.string.ble_alarm_settings_title), style = MaterialTheme.typography.titleSmall)
    Text(stringResource(R.string.ble_alarm_settings_hint), style = MaterialTheme.typography.bodySmall)

    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Checkbox(
            checked = enabled,
            onCheckedChange = {
                enabled = it
                applyAlarmConfig(prefs, driver, enabled, lowText, highText, unit)?.let { ok -> error = !ok }
            },
        )
        Text(stringResource(R.string.ble_alarm_enabled), style = MaterialTheme.typography.bodyMedium)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = lowText,
            onValueChange = { lowText = it; error = false },
            label = { Text(stringResource(R.string.ble_alarm_low_threshold, unitName)) },
            isError = error,
            modifier = Modifier.weight(1f),
        )
        OutlinedTextField(
            value = highText,
            onValueChange = { highText = it; error = false },
            label = { Text(stringResource(R.string.ble_alarm_high_threshold, unitName)) },
            isError = error,
            modifier = Modifier.weight(1f),
        )
    }
    if (error) {
        Text(stringResource(R.string.ble_alarm_invalid, unitName), style = MaterialTheme.typography.bodySmall)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
            val ok = applyAlarmConfig(prefs, driver, enabled, lowText, highText, unit)
            error = !ok
        }) {
            Text(stringResource(R.string.ble_alarm_save_button))
        }
    }
}

/** Bounds in mg/dL; validated in the display unit after conversion. */
private const val LOW_MIN_MG_DL = 40.0
private const val LOW_MAX_MG_DL = 150.0
private const val HIGH_MIN_MG_DL = 120.0
private const val HIGH_MAX_MG_DL = 400.0

private fun formatBound(mgDl: Double, unit: GlucoseUnit): String {
    val display = unit.fromMgDl(mgDl)
    return if (unit == GlucoseUnit.MMOL_L) {
        // One decimal, comma separator in ru locales is handled by the editable field anyway.
        String.format(java.util.Locale.getDefault(), "%.1f", display)
    } else {
        display.toInt().toString()
    }
}

/** Validates in the display unit, stores and sets in mg/dL; null return = invalid input. */
private fun applyAlarmConfig(
    prefs: android.content.SharedPreferences,
    driver: Libre2BleDriver,
    enabled: Boolean,
    lowText: String,
    highText: String,
    unit: GlucoseUnit,
): Boolean {
    val low = parseBound(lowText) ?: return false
    val high = parseBound(highText) ?: return false
    val lowMg = unit.toMgDl(low)
    val highMg = unit.toMgDl(high)
    if (lowMg !in LOW_MIN_MG_DL..LOW_MAX_MG_DL ||
        highMg !in HIGH_MIN_MG_DL..HIGH_MAX_MG_DL ||
        lowMg >= highMg
    ) {
        return false
    }
    prefs.edit()
        .putBoolean(KEY_ALARM_ENABLED, enabled)
        .putFloat(KEY_ALARM_LOW, lowMg.toFloat())
        .putFloat(KEY_ALARM_HIGH, highMg.toFloat())
        .apply()
    driver.setAlarmThresholds(
        if (enabled) lowMg else null,
        if (enabled) highMg else null,
    )
    return true
}

/** Accepts "5,6" and "5.6"; returns the value in the DISPLAY unit. */
private fun parseBound(text: String): Double? =
    text.trim().replace(',', '.').toDoubleOrNull()

private data class AlarmConfig(val enabled: Boolean, val lowMgDl: Double?, val highMgDl: Double?)

private fun android.content.SharedPreferences.readAlarmConfig(): AlarmConfig {
    val hasLow = contains(KEY_ALARM_LOW)
    return AlarmConfig(
        enabled = getBoolean(KEY_ALARM_ENABLED, false),
        lowMgDl = if (hasLow) getFloat(KEY_ALARM_LOW, 70f).toDouble() else null,
        highMgDl = if (hasLow) getFloat(KEY_ALARM_HIGH, 180f).toDouble() else null,
    )
}

private const val ALARM_PREFS = "libre2_ble_research"
private const val KEY_ALARM_ENABLED = "alarm_enabled"
private const val KEY_ALARM_LOW = "alarm_low"
private const val KEY_ALARM_HIGH = "alarm_high"
private const val KEY_POLL_MINUTES = "poll_minutes"
