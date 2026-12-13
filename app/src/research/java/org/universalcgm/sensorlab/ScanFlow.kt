package org.universalcgm.sensorlab

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.drivers.libre2ble.NfcScanOutcome
import kotlinx.coroutines.launch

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
                    is NfcScanOutcome.Success -> {
                        error = null
                        pending = false
                    }
                    is NfcScanOutcome.Failed -> {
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
                    is Libre2Wiring.EnableOutcome.Success -> {
                        error = null
                        pending = false
                        onEnabled()
                    }
                    is Libre2Wiring.EnableOutcome.Failed -> {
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
    // Observable (owner report 2026-12-07: «забыть датчик не работает»): a plain
    // snapshot never recomposed after forget()/enable, so the card kept offering
    // READ scans to an already-forgotten sensor — the re-enable flow never showed.
    val provisioned by driver.provisionedState.collectAsStateWithLifecycle()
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
            // Owner request 2026-12-13: retry from the error dialog without closing.
            onRetry = { scanArming.start(context, container) },
            // The meter value is the truth: stored like a Журнал finger-stick, so the dashboard
            // shows it at once and the history is recalibrated onto it. Not via onMeterSaved —
            // the pair was just added above, a second one would duplicate it.
            onMeterValue = { mgDl ->
                val now = container.clock.instant()
                container.appScope.launch {
                    container.measurements.save(
                        org.universalcgm.core.model.Measurement(
                            id = java.util.UUID.randomUUID(),
                            measuredAt = now,
                            measuredAtOffset = java.time.ZoneId.systemDefault().rules.getOffset(now),
                            receivedAt = now,
                            valueMgDl = mgDl,
                            sourceType = org.universalcgm.core.model.MeasurementSource.MANUAL_METER,
                            sourceDriverId = org.universalcgm.core.model.Measurement.MANUAL_DRIVER_ID,
                            qualityStatus = org.universalcgm.core.model.QualityStatus.UNVERIFIED,
                        ),
                    )
                }
            },
        )
    }
}

/** «Забыть датчик» under the dashboard cards (research builds only). */
@Composable
internal fun DashboardForgetSensor(container: AppContainer) {
    val driver = remember(container) { FlavorBle.driver(container) }
    // Observable (owner report 2026-12-07): the button must disappear the moment the
    // provisioning is dropped, proving the press worked.
    val provisioned by driver.provisionedState.collectAsStateWithLifecycle()
    if (!provisioned) return
    OutlinedButton(onClick = { driver.forget() }) {
        Text(stringResource(R.string.ble_forget_button))
    }
}
