package org.universalcgm.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.universalcgm.core.model.CarbKind
import org.universalcgm.core.model.MyFood
import java.time.Instant
import java.util.UUID

/** Habitual dishes — «Моя еда» (owner request 2026-11-30). Their meals link by food name. */
@Entity(tableName = "my_foods")
data class MyFoodEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "carbs_grams") val carbsGrams: Double,
    @ColumnInfo(name = "protein_grams") val proteinGrams: Double,
    @ColumnInfo(name = "fat_grams") val fatGrams: Double,
    @ColumnInfo(name = "carb_kind") val carbKind: String,
    @ColumnInfo(name = "created_at_ms") val createdAtMs: Long,
)

internal fun MyFood.toEntity() = MyFoodEntity(
    id = id.toString(),
    name = name.trim(),
    carbsGrams = carbsGrams,
    proteinGrams = proteinGrams,
    fatGrams = fatGrams,
    carbKind = kind.id,
    createdAtMs = createdAt.toEpochMilli(),
)

internal fun MyFoodEntity.toModel() = MyFood(
    id = UUID.fromString(id),
    name = name,
    carbsGrams = carbsGrams,
    proteinGrams = proteinGrams,
    fatGrams = fatGrams,
    kind = CarbKind.entries.firstOrNull { it.id == carbKind } ?: CarbKind.MEDIUM,
    createdAt = Instant.ofEpochMilli(createdAtMs),
)

@Dao
interface MyFoodDao {
    @Query("SELECT * FROM my_foods ORDER BY name COLLATE NOCASE")
    fun observeAll(): Flow<List<MyFoodEntity>>

    @Upsert
    suspend fun upsert(entity: MyFoodEntity)

    @Query("DELETE FROM my_foods WHERE id = :id")
    suspend fun delete(id: String): Int
}

interface MyFoodRepository {
    fun observeAll(): Flow<List<MyFood>>

    /** Saves [food]; when its name changed from [previousName], its recorded meals follow. */
    suspend fun save(food: MyFood, previousName: String? = null)
    suspend fun delete(id: UUID): Boolean
}

class RoomMyFoodRepository(private val dao: MyFoodDao, private val meals: CarbMealDao) : MyFoodRepository {
    override fun observeAll(): Flow<List<MyFood>> = dao.observeAll().map { list -> list.map { it.toModel() } }

    override suspend fun save(food: MyFood, previousName: String?) {
        dao.upsert(food.toEntity())
        if (previousName != null && !previousName.trim().equals(food.name.trim(), ignoreCase = true)) {
            meals.renameFood(previousName.trim(), food.name.trim())
        }
    }

    override suspend fun delete(id: UUID): Boolean = dao.delete(id.toString()) > 0
}
