package org.universalcgm.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

/**
 * Schema history is exported to core/database/schemas. Any schema change must bump
 * [version] and add an explicit Migration — destructive fallback is never enabled,
 * because this database holds the user's own measurements.
 */
@Database(entities = [MeasurementEntity::class], version = 1, exportSchema = true)
abstract class AppDatabase : RoomDatabase() {
    abstract fun measurements(): MeasurementDao

    companion object {
        const val NAME = "universal-cgm.db"

        /** Explicit migrations, oldest first. Empty while the schema is at version 1. */
        val MIGRATIONS = emptyArray<androidx.room.migration.Migration>()

        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, NAME)
                .addMigrations(*MIGRATIONS)
                .build()
    }
}
