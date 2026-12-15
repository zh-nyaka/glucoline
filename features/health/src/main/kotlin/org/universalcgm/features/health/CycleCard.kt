package org.universalcgm.features.health

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.universalcgm.core.model.MenstrualCycle
import org.universalcgm.core.ui.CheckboxRow

/**
 * Cycle day + phase (owner request 2026-11-27): the factors applied to the estimates
 * come from here and are always shown, never silent. Owner request (evening): a
 * checkbox ENABLES cycle accounting — without it only the time-of-day segments apply.
 */
@Composable
internal fun CycleCard(cycle: HealthCycle, english: Boolean) {
    val day by cycle.day.collectAsStateWithLifecycle()
    val enabled by cycle.enabled.collectAsStateWithLifecycle()
    val length by cycle.length.collectAsStateWithLifecycle()
    var showPicker by remember { mutableStateOf(false) }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            CheckboxRow(
                checked = enabled,
                label = if (english) "Account for the cycle" else "Учитывать цикл",
                onCheckedChange = cycle::setEnabled,
            )
            if (!enabled) return@Column
            val currentDay = day
            if (currentDay == null) {
                // Owner request 2026-12-15: say WHAT to pick (the period start, not just any day).
                Text(
                    if (english) "Pick the first day of the last period" else "Укажите первый день последней менструации",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(onClick = { showPicker = true }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    Text(if (english) "Set period start" else "Задать начало цикла")
                }
                return@Column
            }
            val phase = cycle.phase()
            Text(
                if (english) "Cycle: day $currentDay · ${phase?.labelEn ?: "?"}" else "Цикл: день $currentDay · ${phase?.label ?: "?"}",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 4.dp),
            )
            TextButton(onClick = { showPicker = true }, modifier = Modifier.padding(start = 0.dp)) {
                Text(if (english) "change start" else "изменить начало")
            }
            // Owner request 2026-12-15: personal cycle length, typed by keyboard.
            var lengthText by remember(length) { mutableStateOf(length.toString()) }
            OutlinedTextField(
                value = lengthText,
                onValueChange = { text ->
                    lengthText = text
                    text.trim().toIntOrNull()?.let { n ->
                        if (n in org.universalcgm.core.model.MenstrualCycle.MIN_LENGTH..org.universalcgm.core.model.MenstrualCycle.MAX_LENGTH) cycle.setLength(n)
                    }
                },
                label = { Text(if (english) "Cycle length (days)" else "Длина цикла (дн.)", maxLines = 1) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            // Owner request 2026-12-15: period duration (how many days the bleeding lasts).
            val periodDays by cycle.periodDays.collectAsStateWithLifecycle()
            var periodText by remember(periodDays) { mutableStateOf(periodDays.toString()) }
            OutlinedTextField(
                value = periodText,
                onValueChange = { text ->
                    periodText = text
                    text.trim().toIntOrNull()?.let { n ->
                        if (n in org.universalcgm.core.model.MenstrualCycle.MIN_MENSTRUATION_DAYS..org.universalcgm.core.model.MenstrualCycle.MAX_MENSTRUATION_DAYS) cycle.setPeriodDays(n)
                    }
                },
                label = { Text(if (english) "Period duration (days)" else "Длительность месячных (дн.)", maxLines = 1) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            NoteText(factorNote(cycle.isfFactor(), cycle.carbRatioFactor(), english))
        }
    }

    // The cycle-start picker (owner request 2026-11-27).
    if (showPicker) {
        CycleDatePickerHost { date ->
            cycle.setStart(date)
            showPicker = false
        }
    }
}

private fun factorNote(isfFactor: Double, crFactor: Double, english: Boolean): String {
    if (isfFactor >= 1.0 && crFactor >= 1.0) {
        return if (english) "Follicular phase — no cycle adjustment." else "Фолликулярная фаза — без коррекции цикла."
    }
    val cr = "%.2f".format(crFactor)
    val isf = "%.2f".format(isfFactor)
    return if (english) {
        "This phase reads more resistant — the estimates above are ×$cr (CR) and ×$isf (ISF)."
    } else {
        "В этой фазе чувствительность обычно ниже — оценки выше умножены: УК ×$cr, ФЧИ ×$isf."
    }
}
