package org.universalcgm.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.universalcgm.core.model.CarbKind
import org.universalcgm.core.model.CarbMeal
import org.universalcgm.core.model.FoodCatalog
import org.universalcgm.core.model.formatAmount
import org.universalcgm.core.model.parseDecimal

/**
 * The editable fields of a meal (carbs, speed, food, protein/fat) shared by the
 * «＋ Еда» dialog on «Главная» and the meal editor in «Данные».
 */
@Stable
class MealFormState(existing: CarbMeal? = null) {
    var carbsText by mutableStateOf(existing?.carbsGrams?.let(::formatAmount) ?: "")
        private set
    var proteinText by mutableStateOf(existing?.proteinGrams?.takeIf { it > 0 }?.let(::formatAmount) ?: "")
    var fatText by mutableStateOf(existing?.fatGrams?.takeIf { it > 0 }?.let(::formatAmount) ?: "")
    var showMacros by mutableStateOf(existing != null && (existing.proteinGrams > 0 || existing.fatGrams > 0))
    var kind by mutableStateOf(existing?.kind ?: CarbKind.MEDIUM)
        private set
    var foodName by mutableStateOf(existing?.foodName)
        private set
    var error by mutableStateOf(false)
        private set

    val protein: Double get() = proteinText.parseDecimal() ?: 0.0
    val fat: Double get() = fatText.parseDecimal() ?: 0.0

    fun onCarbsChange(text: String) {
        carbsText = text
        error = false
    }

    /** Picking a speed by hand drops the selected food. */
    fun selectKind(k: CarbKind) {
        kind = k
        foodName = null
    }

    fun selectFood(food: FoodCatalog.Food) {
        kind = food.kind
        foodName = food.name
        autoFillMacros(food)
    }

    /** The carbs in grams when valid (1–500 g); otherwise flags [error] and returns null. */
    fun validCarbsOrNull(): Double? {
        val carbs = carbsText.parseDecimal()
        if (carbs == null || carbs !in 1.0..500.0) {
            error = true
            return null
        }
        return carbs
    }

    // Selecting a product scales its per-100 g protein/fat to the entered carbs
    // (portion = carbs ÷ carbs/100 g), fills the fields and reveals them — a food
    // whose protein+fat need a second injection shows itself (owner 2026-11-27).
    private fun autoFillMacros(food: FoodCatalog.Food) {
        if (FoodCatalog.isFatProteinFood(food)) showMacros = true
        val carbs = carbsText.parseDecimal() ?: return
        if (food.carbsPer100g <= 0 || carbs <= 0) return
        val portion = carbs / food.carbsPer100g
        if (food.proteinPer100g > 0) proteinText = formatAmount(portion * food.proteinPer100g)
        if (food.fatPer100g > 0) fatText = formatAmount(portion * food.fatPer100g)
    }
}

@Composable
fun rememberMealFormState(existing: CarbMeal? = null): MealFormState = remember { MealFormState(existing) }
