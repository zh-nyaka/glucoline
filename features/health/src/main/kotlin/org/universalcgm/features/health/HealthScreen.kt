package org.universalcgm.features.health
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.universalcgm.core.database.currentLanguage
import org.universalcgm.core.ui.FirstTimeHint
import org.universalcgm.core.ui.PageTabs
import org.universalcgm.core.ui.ScreenScaffold

/**
 * «Здоровье» (owner restructure 2026-11-30): Советы (2026-12-02) · Показатели · Кетоны. The dose calculator is
 * its own page, and the basal test lives there too since 2026-12-01 (owner: «базальный
 * тест тоже в калькулятор»); this page is about the body's state over time.
 */
@Composable
fun HealthScreen(viewModel: HealthViewModel) {
    val english = currentLanguage(LocalContext.current) == "en"
    var tab by rememberSaveable { mutableStateOf(0) }
    val ketones = viewModel.ketonesEnabled()

    ScreenScaffold(title = stringResource(R.string.health_title)) { padding ->
        Column(Modifier.padding(padding).fillMaxWidth()) {
            PageTabs(
                listOfNotNull(
                    stringResource(R.string.h_tab_insights),
                    stringResource(R.string.h_tab_metrics),
                    stringResource(R.string.h_tab_ketones).takeIf { ketones },
                ),
                selected = tab,
                onSelect = { tab = it },
            )
            FirstTimeHint("health", stringResource(R.string.health_hint), Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp))
            // Owner request 2026-12-02: «Советы» first — the analysis of the chart.
            when {
                tab == 0 -> InsightsTab(viewModel, english)
                tab == 2 && ketones -> KetonesTab(viewModel, english)
                else -> MetricsTab(viewModel, english)
            }
        }
    }
}
