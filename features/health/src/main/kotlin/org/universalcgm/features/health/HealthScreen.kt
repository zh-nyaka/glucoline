package org.universalcgm.features.health
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import org.universalcgm.core.database.currentLanguage



@Composable
fun HealthScreen(viewModel: HealthViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val english = currentLanguage(context) == "en"
    var tab by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(0) }

    Column(Modifier.fillMaxWidth().statusBarsPadding()) {
        TabRow(selectedTabIndex = tab) {
            listOf(
                R.string.h_tab_metrics,
                R.string.h_tab_calc,
                R.string.h_tab_basal,
            ).forEachIndexed { i, res ->
                Tab(
                    selected = tab == i,
                    onClick = { tab = i },
                    text = { Text(stringResource(res), maxLines = 1) },
                )
            }
        }
        when (tab) {
            0 -> MetricsTab(viewModel, english)
            1 -> CalculatorTab(viewModel)
            else -> BasalTestTab(viewModel)
        }
    }
}
