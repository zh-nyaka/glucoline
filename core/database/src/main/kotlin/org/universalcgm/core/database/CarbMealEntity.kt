package org.universalcgm.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import org.universalcgm.core.model.CarbKind
import org.universalcgm.core.model.CarbMeal
import java.time.Instant
import java.util.UUID

/** Carb meals: UTC epoch millis + grams + speed class (owner feature 2026-11-26). */
@Entity(
    tableName = "carb_meals",
    indices = [Index("eaten_at_ms")],
)
data class CarbMealEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "eaten_at_ms") val eatenAtMs: Long,
    @ColumnInfo(name = "carbs_grams") val carbsGrams: Double,
    @ColumnInfo(name = "carb_kind") val carbKind: String,
    @ColumnInfo(name = "food_name") val foodName: String?,
    @ColumnInfo(name = "protein_grams") val proteinGrams: Double = 0.0,
    @ColumnInfo(name = "fat_grams") val fatGrams: Double = 0.0,
)

internal fun CarbMeal.toEntity() = CarbMealEntity(
    id = id.toString(),
    eatenAtMs = eatenAt.toEpochMilli(),
    carbsGrams = carbsGrams,
    carbKind = kind.id,
    foodName = foodName,
    proteinGrams = proteinGrams,
    fatGrams = fatGrams,
)

internal fun CarbMealEntity.toModel() = CarbMeal(
    id = UUID.fromString(id),
    eatenAt = Instant.ofEpochMilli(eatenAtMs),
    carbsGrams = carbsGrams,
    kind = CarbKind.entries.firstOrNull { it.id == carbKind } ?: CarbKind.MEDIUM,
    foodName = foodName,
    proteinGrams = proteinGrams,
    fatGrams = fatGrams,
)
