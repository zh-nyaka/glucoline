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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import org.universalcgm.core.model.displayLabel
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
    val meterDialog = remember { androidx.compose.runtime.mutableStateOf(false) }
    val basalTestResult = remember { androidx.compose.runtime.mutableStateOf<org.universalcgm.core.model.BasalRateTest.Result?>(null) }
    ScreenScaffold(title = stringResource(R.string.dashboard_title)) { padding ->
        val s = state ?: return@ScreenScaffold
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            org.universalcgm.core.ui.FirstTimeHint(
                "home",
                stringResource(R.string.home_hint),
                title = stringResource(R.string.home_hint_title),
            )
            if (s.demoMode) {
                StatusCard(
                    title = stringResource(R.string.demo_mode_title),
                    kind = StatusKind.WARNING,
                    message = stringResource(R.string.demo_mode_body),
                )
            }
            // Owner request 2026-11-26: the meal-timing hint banner (rule of 15 / the
            // pre-bolus wait ladder) — one slim line, only with fresh CGM data.
            // Ketones (banner + entry) live in «Здоровье» (owner request 2026-11-30).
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
                    AdviceText(s.advice, Modifier.weight(1f))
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
                forecast = s.forecast,
            )
            // Owner request 2026-11-28: which band color means which workout type.
            if (s.workouts.isNotEmpty()) {
                WorkoutBandLegend()
            }
            // «+ Замер глюкометром» (owner request 2026-12-01): a finger-stick value right from here.
            OutlinedButton(onClick = { meterDialog.value = true }, modifier = Modifier.fillMaxWidth()) {
                ButtonDot(MaterialTheme.colorScheme.primary)
                Text(
                    stringResource(R.string.meter_add_button),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    softWrap = false,
                )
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
                            ButtonDot(InsulinCurveColors.last())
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
                            ButtonDot(InsulinCurveColors.first())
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
                        // Same dot as the workout filter in Журнал and the chart legend.
                        ButtonDot(MaterialTheme.colorScheme.tertiary)
                        Text(
                            stringResource(R.string.workout_add_button),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    if (viewModel.carbsEnabled()) {
                        OutlinedButton(onClick = { carbDialog.value = true }, modifier = Modifier.weight(1f)) {
                            ButtonDot(CarbCurveColors.first())
                            Text(
                                stringResource(R.string.carbs_add_button),
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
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
        carbDialog,
        basalTestResult,
        state,
    )
    if (meterDialog.value) {
        MeterDialog(
            unit = state?.unit ?: org.universalcgm.core.model.GlucoseUnit.MMOL_L,
            onSave = { mgDl ->
                viewModel.addMeterReading(mgDl)
                meterDialog.value = false
            },
            onDismiss = { meterDialog.value = false },
        )
    }
}

/** The color marker inside an entry button: same color as that entry's chart curve. */
@Composable
private fun ButtonDot(color: androidx.compose.ui.graphics.Color) {
    org.universalcgm.core.ui.ColorDot(color, Modifier.padding(end = 6.dp))
}

/**
 * The advice line. Meal advice (owner 2026-11-30) = the headline + one colored dot per
 * carb speed with its own wait, so «быстрые / средние / медленные» read at a glance.
 */
@Composable
private fun AdviceText(advice: org.universalcgm.core.model.GlucoseAdvice.Advice, modifier: Modifier) {
    val waits = advice.mealWaits
    val headline = advice.headline
    if (waits == null || headline == null) {
        Text(advice.text, style = MaterialTheme.typography.labelMedium, modifier = modifier)
        return
    }
    val english = org.universalcgm.core.database.currentLanguage(androidx.compose.ui.platform.LocalContext.current) == "en"
    Column(
        modifier.clearAndSetSemantics { contentDescription = advice.text },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(headline, style = MaterialTheme.typography.labelMedium)
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            waits.forEach { (kind, minutes) ->
                org.universalcgm.core.ui.CarbKindChip(
                    kind,
                    "${kind.displayLabel(english)} ${org.universalcgm.core.model.MealTiming.format(minutes, english)}",
                )
            }
        }
    }
}
