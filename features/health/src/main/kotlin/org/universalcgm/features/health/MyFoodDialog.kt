package org.universalcgm.features.health

import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.universalcgm.core.model.CarbKind
import org.universalcgm.core.model.MyFood
import org.universalcgm.core.model.displayLabel
import org.universalcgm.core.model.formatAmount
import org.universalcgm.core.model.parseDecimal
import org.universalcgm.core.ui.ColorDot
import org.universalcgm.core.ui.DecimalField
import org.universalcgm.core.ui.DialogTitle
import org.universalcgm.core.ui.TreatmentColors
import java.time.Instant

/**
 * Add or edit a «Моя еда» dish: name, the usual portion's carbs (+ protein/fat) and the
 * speed class used until the dish has its own measured curve. Renaming keeps the dish's
 * past meals attached ([org.universalcgm.core.database.MyFoodRepository.save]).
 */
@Composable
internal fun MyFoodDialog(
    initial: MyFood?,
    english: Boolean,
    onSave: (MyFood) -> Unit,
    onDelete: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var carbs by remember { mutableStateOf(initial?.carbsGrams?.let(::formatAmount) ?: "") }
    var protein by remember { mutableStateOf(initial?.proteinGrams?.takeIf { it > 0 }?.let(::formatAmount) ?: "") }
    var fat by remember { mutableStateOf(initial?.fatGrams?.takeIf { it > 0 }?.let(::formatAmount) ?: "") }
    var kind by remember { mutableStateOf(initial?.kind ?: CarbKind.MEDIUM) }
    val carbsValue = carbs.parseDecimal()?.takeIf { it > 0 }
    val valid = name.isNotBlank() && carbsValue != null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { DialogTitle(if (initial == null) (if (english) "New dish" else "Новое блюдо") else initial.name, onDismiss) },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(if (english) "Name" else "Название", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.fillMaxWidth(),
                )
                DecimalField(carbs, { carbs = it }, if (english) "Carbs per portion, g" else "Углеводы на порцию, г", Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DecimalField(protein, { protein = it }, if (english) "Protein, g" else "Белки, г", Modifier.weight(1f))
                    DecimalField(fat, { fat = it }, if (english) "Fat, g" else "Жиры, г", Modifier.weight(1f))
                }
                Text(if (english) "Speed until measured" else "Скорость, пока нет замеров", style = MaterialTheme.typography.bodyMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CarbKind.entries.forEach { k ->
                        FilterChip(
                            selected = kind == k,
                            onClick = { kind = k },
                            label = { Text(k.displayLabel(english), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            leadingIcon = { ColorDot(TreatmentColors.carbs(k)) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = {
                    onSave(
                        MyFood(
                            id = initial?.id ?: java.util.UUID.randomUUID(),
                            name = name.trim(),
                            carbsGrams = carbsValue!!,
                            proteinGrams = protein.parseDecimal()?.coerceAtLeast(0.0) ?: 0.0,
                            fatGrams = fat.parseDecimal()?.coerceAtLeast(0.0) ?: 0.0,
                            kind = kind,
                            createdAt = initial?.createdAt ?: Instant.now(),
                        ),
                    )
                },
            ) { Text(if (english) "Save" else "Сохранить") }
        },
        dismissButton = onDelete?.let { delete ->
            {
                TextButton(onClick = delete) {
                    Text(if (english) "Delete" else "Удалить", color = MaterialTheme.colorScheme.error)
                }
            }
        },
    )
}
