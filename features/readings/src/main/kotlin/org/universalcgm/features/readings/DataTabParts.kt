@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package org.universalcgm.features.readings
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.universalcgm.core.model.TimeOfDaySegments

/** Segment tables, empty hints and formatting shared by the «Данные» tabs. */
@Composable
internal fun SegmentTable(
    segments: List<org.universalcgm.core.model.TimeOfDaySegments.SegmentMedian>,
    formatValue: (Double) -> String,
) {
    Text(stringResource(R.string.by_time_title), style = MaterialTheme.typography.titleSmall)
    segments.forEach { seg ->
        Row(Modifier.fillMaxWidth()) {
            Text(seg.segment.label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(0.7f))
            Text(
                seg.median?.let { formatValue(it) } ?: stringResource(R.string.segment_none),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(0.6f),
            )
            Text(stringResource(R.string.segment_count, seg.count), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun EmptyHint(res: Int) {
    Text(stringResource(res), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
}

/** Editor for an insulin injection: dose FIXED at top, profile picker below, date/time. */
