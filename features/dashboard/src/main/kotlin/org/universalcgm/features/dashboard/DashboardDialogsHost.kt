@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package org.universalcgm.features.dashboard
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.universalcgm.core.model.BasalRateTest
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.ui.GlucoseFormat

/**
 * The dashboard's recording dialogs, shown from the main screen's state flags:
 * insulin, basal-test result, workout, meals. Pure invocation wiring —
 * the dialogs themselves live in their own files.
 */
/** Which kind of injection the dialog was opened for. */
internal data class InsulinDialogRequest(val bolus: Boolean)

@Composable
internal fun DashboardDialogsHost(
    viewModel: DashboardViewModel,
    insulinDialog: androidx.compose.runtime.MutableState<InsulinDialogRequest?>,
    workoutDialog: androidx.compose.runtime.MutableState<Boolean>,
    carbDialog: androidx.compose.runtime.MutableState<Boolean>,
    basalTestResult: androidx.compose.runtime.MutableState<org.universalcgm.core.model.BasalRateTest.Result?>,
    state: DashboardUiState?,
) {
    insulinDialog.value?.let { request ->
        InsulinDialog(
            bolus = request.bolus,
            defaultId = viewModel.insulinDefaultFor(request.bolus),
            mealWaits = state?.mealWaitsNow,
            carbRatioGPerUnit = if (request.bolus) viewModel.carbRatioEstimate() else null,
            onSave = { profileId, units, at ->
                viewModel.addInsulinDose(profileId, units, at)
                insulinDialog.value = null
            },
            onDismiss = { insulinDialog.value = null },
        )
    }
    basalTestResult.value?.let { result ->
        // The recommendation's wording follows the app language (owner request 2026-12-07).
        val dialogContext = androidx.compose.ui.platform.LocalContext.current
        val english = org.universalcgm.core.database.currentLanguage(dialogContext) == "en"
        AlertDialog(
            onDismissRequest = { basalTestResult.value = null },
            title = { Text(stringResource(R.string.basal_test_result_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        BasalRateTest.recommendation(result, english),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    val unit = state?.unit ?: GlucoseUnit.MMOL_L
                    result.startMgDl?.let {
                        Text(
                            "${stringResource(R.string.basal_test_start)} ${GlucoseFormat.value(it, unit)}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    result.endMgDl?.let {
                        Text(
                            "${stringResource(R.string.basal_test_end)} ${GlucoseFormat.value(it, unit)}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { basalTestResult.value = null }) { Text("OK") }
            },
        )
    }
    if (workoutDialog.value) {
        WorkoutDialog(
            onSave = { type, durationMinutes, at ->
                viewModel.recordWorkout(type, durationMinutes, at)
                workoutDialog.value = false
            },
            onDismiss = { workoutDialog.value = false },
        )
    }
    if (carbDialog.value) {
        val dialogContext2 = androidx.compose.ui.platform.LocalContext.current
        CarbDialog(
            carbRatio = viewModel.carbRatioEstimate(),
            mealWaits = state?.advice?.mealWaits,
            mealWaitsNow = state?.mealWaitsNow,
            recentBolus = state?.recentBolus,
            onSave = { carbs, kind, foodName, at, protein, fat ->
                viewModel.addCarbMeal(carbs, kind, foodName, at, protein, fat)
                carbDialog.value = false
            },
            onRecordAlcohol = { drink, carbs ->
                viewModel.addCarbMeal(
                    carbs, drink.kind,
                    if (org.universalcgm.core.database.currentLanguage(dialogContext2) == "en") drink.nameEn else drink.name,
                )
                carbDialog.value = false
            },
            onDismiss = { carbDialog.value = false },
        )
    }
}
