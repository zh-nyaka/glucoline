package org.universalcgm.features.readings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.ui.SourceTag
import org.universalcgm.core.ui.TimeFormat
import org.universalcgm.core.ui.sourceLabel
import org.universalcgm.core.ui.unitLabel
import java.time.LocalDate
import java.time.ZoneId

/** The «Глюкоза» tab: ALL glucose (manual + CGM) with search, grouped by day (owner 2026-11-26). */
@Composable
internal fun GlucoseTab(state: ReadingsUiState, onQueryChange: (String) -> Unit, onEdit: (Measurement) -> Unit) {
    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = state.query,
            onValueChange = onQueryChange,
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            label = { Text(stringResource(R.string.readings_search)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        )
        when {
            state.totalCount == 0 -> Text(stringResource(R.string.readings_empty), Modifier.padding(16.dp))
            state.items.isEmpty() -> Text(stringResource(R.string.readings_no_matches), Modifier.padding(16.dp))
        }
        LazyColumn(contentPadding = PaddingValues(bottom = 96.dp)) {
            var lastDate: LocalDate? = null
            for (m in state.items) {
                val date = m.measuredAt.atZone(ZoneId.systemDefault()).toLocalDate()
                if (date != lastDate) {
                    lastDate = date
                    item(key = "h$date") {
                        Text(
                            TimeFormat.date(m.measuredAt),
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp).semantics { heading() },
                        )
                    }
                }
                item(key = m.id.toString()) { ReadingRow(m, state.unit) { onEdit(m) } }
            }
        }
    }
}

@Composable
private fun ReadingRow(m: Measurement, unit: GlucoseUnit, onClick: () -> Unit) {
    val value = GlucoseFormat.value(m.valueMgDl, unit)
    val description = stringResource(
        R.string.readings_item_description,
        value,
        unitLabel(unit),
        TimeFormat.time(m.measuredAt),
        sourceLabel(m.sourceType),
    ) + (m.note?.let { ", $it" } ?: "")
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .clearAndSetSemantics { contentDescription = description }
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value, style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.width(6.dp))
            Text(unitLabel(unit), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 4.dp))
            Spacer(Modifier.weight(1f))
            Text(TimeFormat.time(m.measuredAt), style = MaterialTheme.typography.titleMedium)
        }
        SourceTag(m.sourceType)
        m.note?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
    HorizontalDivider()
}
