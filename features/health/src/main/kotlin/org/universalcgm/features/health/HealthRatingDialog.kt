package org.universalcgm.features.health
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.universalcgm.core.model.HealthMetric
import org.universalcgm.core.model.parseDecimal
import org.universalcgm.core.ui.DatePickerHost
import org.universalcgm.core.ui.DialogTitle
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * The metric rating dialog: stars + value + note, and the auto-star thresholds per
 * metric (owner 2026-11-26).
 */
@Composable
internal fun RatingDialog(
    metric: HealthMetric,
    /** score, value, unit, and when it was measured (null = now). */
    onSave: (Int, Double?, String?, java.time.Instant?) -> Unit,
    onDismiss: () -> Unit,
    english: Boolean,
) {
    var score by remember { mutableFloatStateOf(5f) }
    var valueText by remember { mutableStateOf("") }
    var starsTouched by remember { mutableStateOf(false) }
    // When the value was measured (owner 2026-12-01): a lab result can be entered later.
    var date by remember { mutableStateOf(LocalDate.now()) }
    var pickDate by remember { mutableStateOf(false) }
    val name = if (english) metric.nameEn else metric.name

    val numericValue = valueText.parseDecimal()
    if (metric.isLabValue && numericValue != null && !starsTouched) {
        val autoScore = autoStars(metric.id, numericValue)
        if (autoScore != null && autoScore != score.toInt()) score = autoScore.toFloat()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { DialogTitle(name, onDismiss) },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (metric.isLabValue) {
                    val unitLabel = if (english) metric.unitEn ?: metric.unit else metric.unit
                    OutlinedTextField(
                        value = valueText,
                        onValueChange = { valueText = it; starsTouched = false },
                        label = {
                            Text(
                                if (unitLabel != null) {
                                    (if (english) "Value, $unitLabel" else "Значение, $unitLabel")
                                } else {
                                    if (english) "Value" else "Значение"
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                OutlinedButton(onClick = { pickDate = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        (if (english) "Date: " else "Дата: ") +
                            date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)),
                    )
                }
                // Tap a star to set the score (owner report 2026-12-01: the stars could not be set by hand);
                // a hand-set score is kept even when the lab value would suggest another.
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    repeat(10) { i ->
                        Text(
                            if (i < score.toInt()) "★" else "☆",
                            style = MaterialTheme.typography.headlineMedium,
                            color = if (i < score.toInt()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .weight(1f)
                                .selectable(
                                    selected = score.toInt() == i + 1,
                                    role = Role.RadioButton,
                                    onClick = {
                                        score = (i + 1).toFloat()
                                        starsTouched = true
                                    },
                                )
                                .semantics { contentDescription = if (english) "${i + 1} of 10" else "${i + 1} из 10" },
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                // Today = the exact moment; an earlier day = its noon (the order inside a day is unknown).
                val at = if (date == LocalDate.now()) null else date.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant()
                // 2026-12-10: the metric's own unit rides along so the card shows it.
                val unit = if (english) metric.unitEn ?: metric.unit else metric.unit
                onSave(score.toInt(), numericValue, unit, at)
            }) { Text(if (english) "Save" else "Сохранить") }
        },
    )
    if (pickDate) {
        DatePickerHost(initial = date) { d -> date = d; pickDate = false }
    }
}

@Composable
internal fun StarRow(score: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        repeat(10) { i ->
            Text(
                if (i < score) "★" else "☆",
                style = MaterialTheme.typography.titleMedium,
                color = if (i < score) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
            )
        }
    }
}

internal fun autoStars(metricId: String, value: Double): Int? = when (metricId) {
    "hba1c" -> when {
        value < 5.0 -> 10; value < 5.5 -> 9; value < 6.0 -> 8; value < 6.5 -> 7
        value < 7.0 -> 6; value < 7.5 -> 5; value < 8.0 -> 4; value < 8.5 -> 3
        value < 9.0 -> 2; else -> 1
    }
    "lipids" -> when {
        value < 4.0 -> 10; value < 5.0 -> 8; value < 6.0 -> 6; value < 7.0 -> 4; else -> 2
    }
    "creatinine" -> when {
        value > 90 -> 10; value > 60 -> 7; value > 30 -> 4; else -> 1
    }
    "urine_acr" -> when {
        value < 3.0 -> 10; value < 30.0 -> 6; else -> 2
    }
    "blood_pressure" -> when {
        value < 120 -> 10; value < 130 -> 8; value < 140 -> 6; else -> 3
    }
    // TSH, mU/L: 0.4–4.0 is the reference range (owner request 2026-12-10).
    "thyroid" -> when {
        value in 0.4..4.0 -> 10
        value in 0.1..0.4 -> 7   // over-suppressed
        value in 4.0..10.0 -> 6  // mild elevation
        else -> 3
    }
    // Optometrist's decimal acuity: 1.0 = full.
    "vision_left", "vision_right" -> when {
        value >= 1.0 -> 10; value >= 0.8 -> 8; value >= 0.5 -> 6; value >= 0.3 -> 4; else -> 2
    }
    // Diabetic retinopathy stage (ICDR/ETDRS): 0 none → 4 proliferative.
    "retinopathy" -> when (value.toInt()) {
        0 -> 10; 1 -> 8; 2 -> 6; 3 -> 3; 4 -> 1; else -> null
    }
    else -> null
}

// ================================================================ BMI (in Показатели)

/** Height & weight inputs with the live BMI value + star row (owner 2026-11-27). */
