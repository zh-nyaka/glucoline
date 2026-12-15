package org.universalcgm.features.health
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.universalcgm.core.database.currentLanguage
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.model.GlucoseUnit

/**
 * The «Базал» tab of the calculator (moved from Здоровье, owner request 2026-12-01): the
 * basal judged from ordinary days, then the planned test (mySugr method). No own scroll —
 * the calculator page scrolls.
 */

@Composable
internal fun BasalTestTab(viewModel: HealthViewModel, calcVm: CalculatorViewModel? = null, english: Boolean = currentLanguage(androidx.compose.ui.platform.LocalContext.current) == "en") {
    val context = androidx.compose.ui.platform.LocalContext.current
    val running = viewModel.basalTestStart != null
    var result by remember { mutableStateOf<org.universalcgm.core.model.BasalRateTest.Result?>(null) }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Owner request 2026-12-15: the cycle and the forecast accuracy moved here from the
        // calculator's coefficients editor — this tab is about the body's settings over time.
        calcVm?.let { CycleCard(it.cycle, english) }
        calcVm?.let { vm ->
            val audit by vm.audit.collectAsStateWithLifecycle()
            val est by vm.estimates.collectAsStateWithLifecycle()
            val now by vm.now.collectAsStateWithLifecycle()
            ForecastAccuracyCard(est.forecast, now.unit, english, audit)
        }
        val basal by viewModel.basalView.collectAsStateWithLifecycle()
        basal?.let { BasalDriftCard(it.drift, it.suggestion, it.dawn, english) }
            ?: Text(
                if (english) "Analysing your records…" else "Считаю по вашим данным…",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

        Text(if (english) "Basal rate test" else "Тест базальной дозы", style = MaterialTheme.typography.titleMedium)

        if (!running && result == null) {
            Text(
                if (english) "Fast during the test — any glucose drift is your basal. No food, no bolus." else "Не ешьте и не колите болюс во время теста — любой сдвиг глюкозы покажет базальную дозу.",
                style = MaterialTheme.typography.bodyMedium,
            )
            val problems = viewModel.basalTestPreconditions(english)
            if (problems.isNotEmpty()) {
                Text(if (english) "Not ready:" else "Условия:", style = MaterialTheme.typography.titleSmall)
                problems.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                Button(onClick = {}, enabled = false, modifier = Modifier.fillMaxWidth()) {
                    Text(if (english) "Start" else "Начать")
                }
            } else {
                Text("✓ ${if (english) "Ready to start" else "Можно начинать"}", style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary)
                Button(
                    onClick = { viewModel.startBasalTest() },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (english) "Start" else "Начать") }
            }
        }

        if (running) {
            Text(if (english) "Test running…" else "Тест идёт…", style = MaterialTheme.typography.headlineMedium)
            Text(if (english) "No food, no bolus." else "Не ешьте, не колите болюс.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { result = viewModel.stopBasalTest() },
                    modifier = Modifier.weight(1f),
                ) { Text(if (english) "Stop" else "Остановить") }
                OutlinedButton(
                    onClick = { viewModel.cancelBasalTest() },
                    modifier = Modifier.weight(1f),
                ) { Text(if (english) "Cancel" else "Отменить") }
            }
        }

        result?.let { r ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        org.universalcgm.core.model.BasalRateTest.recommendation(r, english),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    r.startMgDl?.let {
                        Text(
                            "${if (english) "Start" else "Начало"}: ${GlucoseFormat.value(it, GlucoseUnit.MMOL_L)}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    r.endMgDl?.let {
                        Text(
                            "${if (english) "End" else "Конец"}: ${GlucoseFormat.value(it, GlucoseUnit.MMOL_L)}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
    }
}
