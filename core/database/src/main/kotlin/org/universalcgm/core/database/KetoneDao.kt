package org.universalcgm.core.database

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface KetoneDao {
    @Query("SELECT * FROM ketone_entries ORDER BY at_ms")
    fun observeAll(): Flow<List<KetoneEntity>>

    @Upsert
    suspend fun upsert(entity: KetoneEntity)

    @Query("DELETE FROM ketone_entries WHERE id = :id")
    suspend fun delete(id: String): Int

    @Query("DELETE FROM ketone_entries")
    suspend fun deleteAll()
}
