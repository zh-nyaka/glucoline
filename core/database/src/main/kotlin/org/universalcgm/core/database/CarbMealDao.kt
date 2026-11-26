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

    @Query("DELETE FROM carb_meals")
    suspend fun deleteAll()
}
