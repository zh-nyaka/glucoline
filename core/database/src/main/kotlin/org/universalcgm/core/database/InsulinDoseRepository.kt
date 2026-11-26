package org.universalcgm.core.database

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.universalcgm.core.model.InsulinDose
import java.time.Instant
import java.util.UUID

interface InsulinDoseRepository {
    fun observeAll(): Flow<List<InsulinDose>>
    suspend fun save(dose: InsulinDose)
    suspend fun delete(id: UUID): Boolean
    suspend fun deleteAll()
}

class RoomInsulinDoseRepository(private val dao: InsulinDoseDao) : InsulinDoseRepository {
    override fun observeAll(): Flow<List<InsulinDose>> = dao.observeAll().map { list -> list.map { it.toModel() } }

    override suspend fun save(dose: InsulinDose) = dao.upsert(dose.toEntity())

    override suspend fun delete(id: UUID): Boolean = dao.delete(id.toString()) > 0

    override suspend fun deleteAll() = dao.deleteAll()
}

/** Creates a repository over its own small DB (kept separate from the measurements DB). */
fun createInsulinDoseRepository(context: android.content.Context): InsulinDoseRepository =
    RoomInsulinDoseRepository(
        androidx.room.Room.databaseBuilder(context.applicationContext, InsulinDoseDb::class.java, "insulin-doses.db")
            .addMigrations(*InsulinDoseDb.MIGRATIONS)
            .build()
            .insulinDoses(),
    )

/** A dedicated tiny database: the insulin feature never touches the measurements schema. */
@androidx.room.Database(entities = [InsulinDoseEntity::class], version = 1, exportSchema = false)
abstract class InsulinDoseDb : androidx.room.RoomDatabase() {
    abstract fun insulinDoses(): InsulinDoseDao

    companion object {
        val MIGRATIONS = emptyArray<androidx.room.migration.Migration>()
    }
}
