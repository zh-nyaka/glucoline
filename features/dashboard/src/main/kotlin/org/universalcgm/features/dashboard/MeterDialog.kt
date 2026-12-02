package org.universalcgm.features.dashboard

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import org.universalcgm.core.model.GlucoseParseResult
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.parseGlucoseInput
import org.universalcgm.core.ui.DecimalField
import org.universalcgm.core.ui.DialogTitle
import org.universalcgm.core.ui.unitLabel

/**
 * «+ Замер глюкометром» on the dashboard (owner request 2026-12-01): a finger-stick value right now.
 * Saved like a Журнал meter entry — shown above the chart at once, the CGM history moved
 * onto it, and in research builds it calibrates the sensor.
 */
@Composable
internal fun MeterDialog(unit: GlucoseUnit, onSave: (mgDl: Double) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { DialogTitle(stringResource(R.string.meter_dialog_title), onDismiss) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                DecimalField(
                    value = text,
                    onValueChange = { text = it; error = false },
                    label = stringResource(R.string.meter_dialog_value, unitLabel(unit)),
                    isError = error,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (error) {
                    Text(
                        stringResource(R.string.meter_dialog_invalid),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                when (val parsed = parseGlucoseInput(text, unit)) {
                    is GlucoseParseResult.Valid -> onSave(parsed.mgDl)
                    else -> error = true
                }
            }) { Text(stringResource(R.string.meter_dialog_save)) }
        },
    )
}
