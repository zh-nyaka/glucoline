package org.universalcgm.sensorlab

import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** The «Ottai — исследование» block in Настройки → Диабет (research builds only). */
@Composable
internal fun OttaiResearchSection(container: AppContainer) {
    OttaiResearch.ensure(container)
    val state by OttaiResearch.state.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        HorizontalDivider()
        Text(
            stringResource(R.string.ottai_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        Button(
            onClick = { OttaiResearch.armNdef() },
            enabled = state.busy == null,
        ) {
            Text(stringResource(R.string.ottai_read_ndef))
        }
        if (state.busy == "ndef") {
            Text(stringResource(R.string.ottai_ndef_busy), style = MaterialTheme.typography.bodySmall)
        }
        DumpBlock(state.ndef)

        var macInput by remember { mutableStateOf("") }
        LaunchedEffect(state.mac) { macInput = state.mac ?: "" }
        OutlinedTextField(
            value = macInput,
            onValueChange = {
                macInput = it
                OttaiResearch.setMac(it)
            },
            label = { Text(stringResource(R.string.ottai_mac_label), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedButton(
            onClick = { OttaiResearch.startBleScan() },
            enabled = state.busy == null,
        ) {
            Text(stringResource(R.string.ottai_scan_ble))
        }
        if (state.busy == "ble") {
            Text(stringResource(R.string.ottai_ble_busy), style = MaterialTheme.typography.bodySmall)
        }
        DumpBlock(state.ble)

        OutlinedButton(
            onClick = { OttaiResearch.dumpGatt() },
            enabled = state.busy == null,
        ) {
            Text(stringResource(R.string.ottai_dump_gatt))
        }
        if (state.busy == "gatt") {
            Text(stringResource(R.string.ottai_gatt_busy), style = MaterialTheme.typography.bodySmall)
        }
        DumpBlock(state.gatt)

        state.error?.let { code ->
            Text(
                ottaiErrorText(code),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

/** Monospace, scrollable dump block — height-capped so three of them fit on one screen. */
@Composable
private fun DumpBlock(text: String?) {
    if (text == null) return
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        fontFamily = FontFamily.Monospace,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 180.dp)
            .verticalScroll(rememberScrollState()),
    )
}

@Composable
private fun ottaiErrorText(code: String): String = when (code) {
    "nfc_timeout" -> stringResource(R.string.ottai_err_nfc_timeout)
    "nfc_off", "no_activity", "enable_reader_failed" -> stringResource(R.string.ottai_err_nfc_off)
    "bluetooth_off" -> stringResource(R.string.ottai_err_bt_off)
    "no_permission" -> stringResource(R.string.ottai_err_permission)
    "no_mac" -> stringResource(R.string.ottai_err_no_mac)
    "bad_mac" -> stringResource(R.string.ottai_err_bad_mac)
    else -> code
}
