package org.universalcgm.sensorlab

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import org.universalcgm.core.ui.R as CoreUiR
import org.universalcgm.core.ui.StatusCard
import org.universalcgm.core.ui.StatusKind

/**
 * «Подготовка телефона» — one button per system setting that round-the-clock collection
 * depends on (owner request 2026-11-26 after the first overnight log: the stream froze in
 * Doze, the clock digits disappeared, and the fixes lived in different corners of the
 * phone's settings). Every row reads its live state and offers a button that opens the
 * system's own dialog or settings screen — nothing is toggled silently, the user always
 * confirms in the system UI. Rows refresh when the screen resumes and after each dialog.
 *
 * Research builds only: the card lives inside the Libre 2 BLE section of SensorLab.
 */
@Composable
internal fun PhoneSetupCard() {
    val context = LocalContext.current
    var state by remember { mutableStateOf(readPhoneSetupState(context)) }
    // Returning from a system settings screen is the main way rows change.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        state = readPhoneSetupState(context)
    }
    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        state = readPhoneSetupState(context)
    }
    val systemLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        state = readPhoneSetupState(context)
    }
    val appDetails = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.parse("package:${context.packageName}"),
    )
    fun launchSystem(intent: Intent, fallback: Intent = appDetails) {
        try {
            systemLauncher.launch(intent)
        } catch (_: RuntimeException) {
            // ROM without the expected system activity (or a permission guard): fall back
            // to the app details screen, which exists everywhere.
            try {
                systemLauncher.launch(fallback)
            } catch (_: RuntimeException) {
            }
        }
    }

    val pending = listOfNotNull(
        state.notifications?.takeIf { !it },
        state.batteryExempt.takeIf { !it },
        state.bluetoothOn.takeIf { !it },
        state.nfcOn?.takeIf { !it },
        state.location?.takeIf { !it },
        state.dndAccess.takeIf { !it },
    )

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(R.string.ble_setup_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        if (pending.isEmpty()) {
            Text(
                stringResource(R.string.ble_setup_ready),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        } else {
            Text(
                stringResource(R.string.ble_setup_hint),
                style = MaterialTheme.typography.bodySmall,
            )
        }

        state.notifications?.let { granted ->
            SetupRow(
                done = granted,
                title = stringResource(R.string.ble_setup_notifications),
                explanation = stringResource(R.string.ble_setup_notifications_why),
                buttonLabel = stringResource(R.string.ble_setup_btn_notifications),
                onAction = {
                    notifLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                },
            )
        }
        SetupRow(
            done = state.batteryExempt,
            title = stringResource(R.string.ble_setup_battery),
            explanation = stringResource(R.string.ble_setup_battery_why),
            buttonLabel = stringResource(R.string.ble_setup_btn_battery),
            onAction = {
                launchSystem(
                    Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:${context.packageName}"),
                    ),
                )
            },
        )
        SetupRow(
            done = state.bluetoothOn,
            title = stringResource(R.string.ble_setup_bluetooth),
            explanation = stringResource(R.string.ble_setup_bluetooth_why),
            buttonLabel = stringResource(R.string.ble_setup_btn_bluetooth),
            onAction = {
                // System "turn on Bluetooth?" dialog; guarded ROMs fall back to settings.
                launchSystem(
                    Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE),
                    fallback = Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
                )
            },
        )
        state.nfcOn?.let { on ->
            SetupRow(
                done = on,
                title = stringResource(R.string.ble_setup_nfc),
                explanation = stringResource(R.string.ble_setup_nfc_why),
                buttonLabel = stringResource(R.string.ble_setup_btn_nfc),
                onAction = { launchSystem(Intent(Settings.ACTION_NFC_SETTINGS)) },
            )
        }
        state.location?.let { on ->
            SetupRow(
                done = on,
                title = stringResource(R.string.ble_setup_location),
                explanation = stringResource(R.string.ble_setup_location_why),
                buttonLabel = stringResource(R.string.ble_setup_btn_location),
                onAction = { launchSystem(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) },
            )
        }
        SetupRow(
            done = state.dndAccess,
            title = stringResource(R.string.ble_setup_dnd),
            explanation = stringResource(R.string.ble_setup_dnd_why),
            buttonLabel = stringResource(R.string.ble_setup_btn_dnd),
            onAction = { launchSystem(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) },
        )
        // OEM "battery savers" (Xiaomi/Huawei/Samsung autostart and "no restrictions"):
        // not queryable from the SDK — the one row that always stays, as an instruction.
        StatusCard(
            title = stringResource(CoreUiR.string.status_info),
            kind = StatusKind.INFO,
            message = stringResource(R.string.ble_setup_oem_why),
            actions = {
                Button(
                    onClick = { launchSystem(appDetails) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.ble_setup_btn_oem))
                }
            },
        )
    }
}

/** One checklist line: state glyph + title, and when not done — why and the fix button. */
@Composable
private fun SetupRow(
    done: Boolean,
    title: String,
    explanation: String,
    buttonLabel: String,
    onAction: () -> Unit,
) {
    if (done) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                "✓",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(title, style = MaterialTheme.typography.titleSmall)
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "⚠",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.error,
                )
                Text(title, style = MaterialTheme.typography.titleSmall)
            }
            Text(explanation, style = MaterialTheme.typography.bodySmall)
            Button(
                onClick = onAction,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(buttonLabel)
            }
        }
    }
}
