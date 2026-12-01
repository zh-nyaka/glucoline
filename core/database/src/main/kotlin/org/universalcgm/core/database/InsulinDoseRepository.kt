package org.universalcgm.core.database

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.universalcgm.core.model.InsulinDose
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
    RoomInsulinDoseRepository(createInsulinDb(context).insulinDoses())

/** «Моя еда» lives next to the meals it is measured by. */
fun createMyFoodRepository(context: android.content.Context): MyFoodRepository =
    createInsulinDb(context).let { RoomMyFoodRepository(it.myFoods(), it.carbMeals()) }

/** Carb meals live in the same small DB as insulin doses. */
fun createCarbMealRepository(context: android.content.Context): CarbMealRepository =
    RoomCarbMealRepository(createInsulinDb(context).carbMeals())

private fun createInsulinDb(context: android.content.Context): InsulinDoseDb =
    androidx.room.Room.databaseBuilder(context.applicationContext, InsulinDoseDb::class.java, "insulin-doses.db")
        .addMigrations(*InsulinDoseDb.MIGRATIONS)
        .build()

/**
 * A dedicated tiny database: the insulin/carb feature never touches the measurements
 * schema. Version 2 added the carb_meals table (owner request 2026-11-26).
 */
@androidx.room.Database(
    entities = [
        InsulinDoseEntity::class,
        CarbMealEntity::class,
        HealthEntryEntity::class,
        WorkoutEntity::class,
        KetoneEntity::class,
        MyFoodEntity::class,
    ],
    version = 7,
    exportSchema = false,
)
abstract class InsulinDoseDb : androidx.room.RoomDatabase() {
    abstract fun insulinDoses(): InsulinDoseDao
    abstract fun carbMeals(): CarbMealDao
    abstract fun healthEntries(): HealthEntryDao
    abstract fun workouts(): WorkoutDao
    abstract fun ketones(): KetoneDao
    abstract fun myFoods(): MyFoodDao

    companion object {
        val MIGRATIONS = arrayOf<androidx.room.migration.Migration>(
            object : androidx.room.migration.Migration(1, 2) {
                override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `carb_meals` (" +
                            "`id` TEXT NOT NULL PRIMARY KEY, " +
                            "`eaten_at_ms` INTEGER NOT NULL, " +
                            "`carbs_grams` REAL NOT NULL, " +
                            "`carb_kind` TEXT NOT NULL, " +
                            "`food_name` TEXT)",
                    )
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_carb_meals_eaten_at_ms` ON `carb_meals` (`eaten_at_ms`)")
                }
            },
            object : androidx.room.migration.Migration(2, 3) {
                override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE `carb_meals` ADD COLUMN `protein_grams` REAL NOT NULL DEFAULT 0.0")
                    db.execSQL("ALTER TABLE `carb_meals` ADD COLUMN `fat_grams` REAL NOT NULL DEFAULT 0.0")
                }
            },
            object : androidx.room.migration.Migration(3, 4) {
                override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `health_entries` (" +
                            "`id` TEXT NOT NULL PRIMARY KEY, " +
                            "`metric_id` TEXT NOT NULL, " +
                            "`at_ms` INTEGER NOT NULL, " +
                            "`score` INTEGER NOT NULL)",
                    )
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_health_entries_metric_id` ON `health_entries` (`metric_id`)")
                }
            },
            object : androidx.room.migration.Migration(4, 5) {
                override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE `health_entries` ADD COLUMN `numeric_value` REAL")
                    db.execSQL("ALTER TABLE `health_entries` ADD COLUMN `unit` TEXT")
                }
            },
            // Version 6 (owner request 2026-11-28): the workout history (previously only
            // the LAST workout in plain prefs) and blood-ketone measurements.
            object : androidx.room.migration.Migration(5, 6) {
                override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `workouts` (" +
                            "`id` TEXT NOT NULL PRIMARY KEY, " +
                            "`at_ms` INTEGER NOT NULL, " +
                            "`workout_type` TEXT NOT NULL, " +
                            "`duration_minutes` INTEGER NOT NULL)",
                    )
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_workouts_at_ms` ON `workouts` (`at_ms`)")
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `ketone_entries` (" +
                            "`id` TEXT NOT NULL PRIMARY KEY, " +
                            "`at_ms` INTEGER NOT NULL, " +
                            "`value_mmol` REAL NOT NULL)",
                    )
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_ketone_entries_at_ms` ON `ketone_entries` (`at_ms`)")
                }
            },
            // Version 7 (owner request 2026-11-30): «Моя еда» — habitual dishes.
            object : androidx.room.migration.Migration(6, 7) {
                override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `my_foods` (" +
                            "`id` TEXT NOT NULL PRIMARY KEY, " +
                            "`name` TEXT NOT NULL, " +
                            "`carbs_grams` REAL NOT NULL, " +
                            "`protein_grams` REAL NOT NULL, " +
                            "`fat_grams` REAL NOT NULL, " +
                            "`carb_kind` TEXT NOT NULL, " +
                            "`created_at_ms` INTEGER NOT NULL)",
                    )
                }
            },
        )
    }
}

interface CarbMealRepository {
    fun observeAll(): Flow<List<org.universalcgm.core.model.CarbMeal>>
    suspend fun save(meal: org.universalcgm.core.model.CarbMeal)
    suspend fun delete(id: java.util.UUID): Boolean
    suspend fun deleteAll()
}

class RoomCarbMealRepository(private val dao: CarbMealDao) : CarbMealRepository {
    override fun observeAll(): Flow<List<org.universalcgm.core.model.CarbMeal>> =
        dao.observeAll().map { list -> list.map { it.toModel() } }

    override suspend fun save(meal: org.universalcgm.core.model.CarbMeal) = dao.upsert(meal.toEntity())

    override suspend fun delete(id: java.util.UUID): Boolean = dao.delete(id.toString()) > 0

    override suspend fun deleteAll() = dao.deleteAll()
}

interface HealthEntryRepository {
    fun observeAll(): Flow<List<org.universalcgm.core.model.HealthEntry>>
    suspend fun save(entry: org.universalcgm.core.model.HealthEntry)
    suspend fun delete(id: java.util.UUID): Boolean
    suspend fun deleteForMetric(metricId: String)
}

class RoomHealthEntryRepository(private val dao: HealthEntryDao) : HealthEntryRepository {
    override fun observeAll(): Flow<List<org.universalcgm.core.model.HealthEntry>> =
        dao.observeAll().map { list -> list.map { it.toModel() } }

    override suspend fun save(entry: org.universalcgm.core.model.HealthEntry) = dao.upsert(entry.toEntity())

    override suspend fun delete(id: java.util.UUID): Boolean = dao.delete(id.toString()) > 0

    override suspend fun deleteForMetric(metricId: String) = dao.deleteForMetric(metricId)
}

fun createHealthEntryRepository(context: android.content.Context): HealthEntryRepository =
    RoomHealthEntryRepository(createInsulinDb(context).healthEntries())

/** The workout history: chart bands + the advice engine (owner request 2026-11-28). */
fun createWorkoutRepository(context: android.content.Context): WorkoutRepository =
    RoomWorkoutRepository(createInsulinDb(context).workouts())

/** Blood-ketone measurements (owner request 2026-11-28). */
fun createKetoneRepository(context: android.content.Context): KetoneRepository =
    RoomKetoneRepository(createInsulinDb(context).ketones())

interface WorkoutRepository {
    fun observeAll(): Flow<List<org.universalcgm.core.model.Workout>>
    suspend fun save(workout: org.universalcgm.core.model.Workout)
    suspend fun delete(id: java.util.UUID): Boolean
    suspend fun deleteAll()
}

class RoomWorkoutRepository(private val dao: WorkoutDao) : WorkoutRepository {
    override fun observeAll(): Flow<List<org.universalcgm.core.model.Workout>> =
        dao.observeAll().map { list -> list.map { it.toModel() } }

    override suspend fun save(workout: org.universalcgm.core.model.Workout) = dao.upsert(workout.toEntity())

    override suspend fun delete(id: java.util.UUID): Boolean = dao.delete(id.toString()) > 0

    override suspend fun deleteAll() = dao.deleteAll()
}

interface KetoneRepository {
    fun observeAll(): Flow<List<org.universalcgm.core.model.KetoneMeasurement>>
    suspend fun save(measurement: org.universalcgm.core.model.KetoneMeasurement)
    suspend fun delete(id: java.util.UUID): Boolean
    suspend fun deleteAll()
}

class RoomKetoneRepository(private val dao: KetoneDao) : KetoneRepository {
    override fun observeAll(): Flow<List<org.universalcgm.core.model.KetoneMeasurement>> =
        dao.observeAll().map { list -> list.map { it.toModel() } }

    override suspend fun save(measurement: org.universalcgm.core.model.KetoneMeasurement) =
        dao.upsert(measurement.toEntity())

    override suspend fun delete(id: java.util.UUID): Boolean = dao.delete(id.toString()) > 0

    override suspend fun deleteAll() = dao.deleteAll()
}
