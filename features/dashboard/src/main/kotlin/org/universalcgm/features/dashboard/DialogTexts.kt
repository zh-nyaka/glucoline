@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package org.universalcgm.features.dashboard
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.universalcgm.core.model.BasalRateTest
import org.universalcgm.core.ui.DialogTitle

/** The workout-band legend, the label helpers and the basal-test dialog (mySugr method,
 * owner request 2026-11-27). */
/** One line: [dot] «Кардио» [dot] «Силовая» — the workout band colors (owner 2026-11-28). */
@Composable
internal fun WorkoutBandLegend() {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        listOf(
            MaterialTheme.colorScheme.tertiary to stringResource(R.string.workout_cardio),
            MaterialTheme.colorScheme.secondary to stringResource(R.string.workout_lifting),
        ).forEach { (color, label) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(
                    Modifier
                        .size(10.dp)
                        .background(color, androidx.compose.foundation.shape.CircleShape),
                )
                Text(label, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}


/** Profile display name in the current app language (ru → name, en → nameEn). */

/** Profile display name in the current app language (ru → name, en → nameEn). */
@Composable
internal fun profileName(profile: org.universalcgm.core.model.InsulinProfile): String {
    val context = androidx.compose.ui.platform.LocalContext.current
    return if (org.universalcgm.core.database.currentLanguage(context) == "en") profile.nameEn else profile.name
}

/** Carb kind label in the current app language. */
@Composable
internal fun kindLabel(kind: org.universalcgm.core.model.CarbKind): String {
    val context = androidx.compose.ui.platform.LocalContext.current
    return if (org.universalcgm.core.database.currentLanguage(context) == "en") kind.labelEn else kind.label
}

/**
 * The basal rate test (mySugr method, owner request 2026-11-27): fast for a time window,
 * the CGM tracks, the app analyzes the drift. Shows preconditions when not running,
 * a live timer when running.
 */
@Composable
internal fun BasalTestDialog(
    viewModel: DashboardViewModel,
    onResult: (org.universalcgm.core.model.BasalRateTest.Result?) -> Unit,
    onDismiss: () -> Unit,
) {
    val testStart by viewModel.basalTest.collectAsStateWithLifecycle()
    val running = testStart != null
    // The preconditions' wording follows the app language (owner request 2026-12-07).
    val english = org.universalcgm.core.database.currentLanguage(
        androidx.compose.ui.platform.LocalContext.current,
    ) == "en"

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { DialogTitle(stringResource(R.string.basal_test_title), onDismiss) },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!running) {
                    Text(stringResource(R.string.basal_test_hint), style = MaterialTheme.typography.bodyMedium)
                    val problems = viewModel.basalTestPreconditions(english)
                    if (problems.isNotEmpty()) {
                        Text(stringResource(R.string.basal_test_problems), style = MaterialTheme.typography.titleSmall)
                        problems.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                        Button(onClick = { viewModel.startBasalTest() }, enabled = false, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.basal_test_start_button))
                        }
                    } else {
                        Text("✓ ${stringResource(R.string.basal_test_ready)}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                        Button(
                            onClick = {
                                viewModel.startBasalTest()
                                onDismiss()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.basal_test_start_button))
                        }
                    }
                } else {
                    Text(stringResource(R.string.basal_test_running), style = MaterialTheme.typography.bodyLarge)
                    Text(stringResource(R.string.basal_test_running_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                onResult(viewModel.stopBasalTest())
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(R.string.basal_test_stop_button))
                        }
                        OutlinedButton(
                            onClick = {
                                viewModel.cancelBasalTest()
                                onDismiss()
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(R.string.basal_test_cancel_button))
                        }
                    }
                }
            }
        },
        confirmButton = {},
    )
}
