package org.universalcgm.core.database

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface InsulinDoseDao {
    @Query("SELECT * FROM insulin_doses ORDER BY injected_at_ms")
    fun observeAll(): Flow<List<InsulinDoseEntity>>

    @Upsert
    suspend fun upsert(entity: InsulinDoseEntity)

    @Query("DELETE FROM insulin_doses WHERE id = :id")
    suspend fun delete(id: String): Int

    @Query("DELETE FROM insulin_doses")
    suspend fun deleteAll()
}
