package org.universalcgm.features.health
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import org.universalcgm.core.ui.TimeFormat

/**
 * The «Кетоны» tab (owner request 2026-11-30: «кетоны вынести в страницу здоровье, на
 * главной не надо»): the ketoacidosis banner for the latest measurement, the add button
 * and the history, newest first, each deletable.
 */
@Composable
internal fun KetonesTab(viewModel: HealthViewModel, english: Boolean) {
    val ketones by viewModel.ketones.collectAsStateWithLifecycle()
    var dialog by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        viewModel.ketoneAdvice(ketones.firstOrNull(), english)?.let { advice ->
            Text(
                advice.text,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
                    .background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
        OutlinedButton(onClick = { dialog = true }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.ketones_add_button), style = MaterialTheme.typography.labelLarge)
        }
        if (ketones.isEmpty()) {
            Text(stringResource(R.string.ketones_empty), Modifier.padding(top = 16.dp), style = MaterialTheme.typography.bodyMedium)
        }
        LazyColumn(Modifier.padding(top = 8.dp)) {
            items(ketones, key = { it.id.toString() }) { k ->
                Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.ketones_row, "%.1f".format(k.valueMmolL)), style = MaterialTheme.typography.titleMedium)
                        Text(TimeFormat.dateTime(k.at), style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { viewModel.deleteKetone(k.id) }) { Text(stringResource(R.string.ketones_delete)) }
                }
                HorizontalDivider()
            }
        }
    }

    if (dialog) {
        KetoneDialog(
            onSave = { value, at ->
                viewModel.addKetone(value, at)
                dialog = false
            },
            onDismiss = { dialog = false },
        )
    }
}
