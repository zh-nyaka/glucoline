package org.universalcgm.features.health
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import java.time.Instant

/** A compact M3 date picker limited to today and the past (cycle start). */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun CycleDatePickerHost(onPick: (java.time.LocalDate) -> Unit) {
    val todayUtcMs = remember {
        java.time.LocalDate.now().atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
    }
    val picker = androidx.compose.material3.rememberDatePickerState(
        initialSelectedDateMillis = todayUtcMs,
        selectableDates = object : androidx.compose.material3.SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= todayUtcMs
        },
    )
    androidx.compose.material3.DatePickerDialog(
        onDismissRequest = { onPick(java.time.LocalDate.now()) },
        confirmButton = {
            TextButton(onClick = {
                picker.selectedDateMillis?.let { ms ->
                    onPick(java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneOffset.UTC).toLocalDate())
                } ?: onPick(java.time.LocalDate.now())
            }) { Text("OK") }
        },
    ) { androidx.compose.material3.DatePicker(picker) }
}
