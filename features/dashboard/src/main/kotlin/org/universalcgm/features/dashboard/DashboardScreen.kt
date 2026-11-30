@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package org.universalcgm.features.dashboard

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.universalcgm.core.model.BasalRateTest
import org.universalcgm.core.ui.ScreenScaffold
import org.universalcgm.core.ui.StatusCard
import org.universalcgm.core.ui.StatusKind

/**
 * The main screen (owner redesign 2026-11-26): ONLY what is about glucose or a malfunction —
 * the latest value with its time, the chart (colored window chips, calendar arrows, drag
 * panning), the time-in-range / sensor-lifetime / scan cards in ONE equal-height row, and
 * the research extras ([rowCard], [belowCards]). No banners, legends or explanations.
 */
@Composable
fun DashboardScreen(
    viewModel: DashboardViewModel,
    /** Research builds put the «Сканировать датчик» card here — beside the TIR ring. */
    rowCard: @Composable () -> Unit = {},
    /** Research builds put the «Забыть датчик» control here, under the cards. */
    belowCards: @Composable () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val insulinDialog = remember { androidx.compose.runtime.mutableStateOf<InsulinDialogRequest?>(null) }
    val carbDialog = remember { androidx.compose.runtime.mutableStateOf(false) }
    val workoutDialog = remember { androidx.compose.runtime.mutableStateOf(false) }
    val ketoneDialog = remember { androidx.compose.runtime.mutableStateOf(false) }
    val basalTestResult = remember { androidx.compose.runtime.mutableStateOf<org.universalcgm.core.model.BasalRateTest.Result?>(null) }
    ScreenScaffold(title = stringResource(R.string.dashboard_title)) { padding ->
        val s = state ?: return@ScreenScaffold
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (s.demoMode) {
                StatusCard(
                    title = stringResource(R.string.demo_mode_title),
                    kind = StatusKind.WARNING,
                    message = stringResource(R.string.demo_mode_body),
                )
            }
            // Owner request 2026-11-26: the meal-timing hint banner (rule of 15 / the
            // pre-bolus wait ladder) — one slim line, only with fresh CGM data.
            // Owner request 2026-11-28: the ketoacidosis banner sits ABOVE it — ketones
            // outrank meal timing.
            s.ketoneAdvice?.let { ketone ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        ketone.text,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            if (s.advice.kind != org.universalcgm.core.model.GlucoseAdvice.Kind.NO_DATA) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(
                            when (s.advice.kind) {
                                org.universalcgm.core.model.GlucoseAdvice.Kind.TREAT_LOW -> MaterialTheme.colorScheme.errorContainer
                                org.universalcgm.core.model.GlucoseAdvice.Kind.NO_STACKING -> MaterialTheme.colorScheme.tertiaryContainer
                                else -> MaterialTheme.colorScheme.secondaryContainer
                            },
                            RoundedCornerShape(12.dp),
                        )
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        s.advice.text,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            LatestValueCard(s)
            WindowBar(s, viewModel)
            GlucoseChart(
                s.chart,
                s.window,
                onPanMillis = viewModel::panChartBy,
                overlay = s.overlay,
                curvesOnGlucoseChart = s.curvesOnGlucoseChart,
                targetLowMgDl = s.targetLowMgDl,
                targetHighMgDl = s.targetHighMgDl,
                chartHeightDp = s.chartHeightDp,
                workouts = s.workouts,
            )
            // Owner request 2026-11-28: which band color means which workout type.
            if (s.workouts.isNotEmpty()) {
                WorkoutBandLegend()
            }
            // Insulin / carbs (owner 2026-11-26): basal LEFT, bolus RIGHT (owner request),
            // food on its OWN row below.
            if (viewModel.insulinEnabled() || viewModel.carbsEnabled()) {
                if (viewModel.insulinEnabled()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { insulinDialog.value = InsulinDialogRequest(bolus = false) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                stringResource(R.string.insulin_add_basal),
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                        OutlinedButton(
                            onClick = { insulinDialog.value = InsulinDialogRequest(bolus = true) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                stringResource(R.string.insulin_add_bolus),
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
                // Owner request 2026-11-26: workout, food and basal test side by side.
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { workoutDialog.value = true }, modifier = Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.workout_add_button),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    if (viewModel.carbsEnabled()) {
                        OutlinedButton(onClick = { carbDialog.value = true }, modifier = Modifier.weight(1f)) {
                            Text(
                                stringResource(R.string.carbs_add_button),
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
                // Owner request 2026-11-28: blood ketones — own row under the food row.
                if (viewModel.ketonesEnabled()) {
                    OutlinedButton(onClick = { ketoneDialog.value = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            stringResource(R.string.ketones_add_button),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
                CurveLegend(s.overlayLegend)
            }
            SummaryRow(s, rowCard)
            belowCards()
        }
    }
    DashboardDialogsHost(
        viewModel,
        insulinDialog,
        workoutDialog,
        ketoneDialog,
        carbDialog,
        basalTestResult,
        state,
    )
}
