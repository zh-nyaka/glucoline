package org.universalcgm.core.database

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface CarbMealDao {
    @Query("SELECT * FROM carb_meals ORDER BY eaten_at_ms")
    fun observeAll(): Flow<List<CarbMealEntity>>

    @Upsert
    suspend fun upsert(entity: CarbMealEntity)

    @Query("DELETE FROM carb_meals WHERE id = :id")
    suspend fun delete(id: String): Int

    /** Re-labels the meals of a renamed «Моя еда» dish so its measurements stay attached. */
    @Query("UPDATE carb_meals SET food_name = :newName WHERE TRIM(food_name) = :oldName COLLATE NOCASE")
    suspend fun renameFood(oldName: String, newName: String): Int

    @Query("DELETE FROM carb_meals")
    suspend fun deleteAll()
}
