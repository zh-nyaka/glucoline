package org.universalcgm.core.database

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.universalcgm.core.model.GlucoseUnit

data class UserSettings(
    val unit: GlucoseUnit = GlucoseUnit.MMOL_L,
    val demoMode: Boolean = false,
    val disclaimerAccepted: Boolean = false,
    /** Name of an `org.universalcgm.core.export.CsvDialect`; null = default. */
    val csvDialect: String? = null,
)

interface SettingsRepository {
    val settings: Flow<UserSettings>
    suspend fun setUnit(unit: GlucoseUnit)
    suspend fun setDemoMode(enabled: Boolean)
    suspend fun acceptDisclaimer()
    suspend fun setCsvDialect(name: String)
}

private val Context.settingsStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

class DataStoreSettingsRepository(context: Context) : SettingsRepository {
    private val store = context.applicationContext.settingsStore

    override val settings: Flow<UserSettings> = store.data.map { p ->
        UserSettings(
            unit = p[UNIT]?.let { runCatching { GlucoseUnit.valueOf(it) }.getOrNull() } ?: GlucoseUnit.MMOL_L,
            demoMode = p[DEMO] ?: false,
            disclaimerAccepted = p[DISCLAIMER] ?: false,
            csvDialect = p[CSV_DIALECT],
        )
    }

    override suspend fun setUnit(unit: GlucoseUnit) {
        store.edit { it[UNIT] = unit.name }
    }

    override suspend fun setDemoMode(enabled: Boolean) {
        store.edit { it[DEMO] = enabled }
    }

    override suspend fun acceptDisclaimer() {
        store.edit { it[DISCLAIMER] = true }
    }

    override suspend fun setCsvDialect(name: String) {
        store.edit { it[CSV_DIALECT] = name }
    }

    private companion object {
        val UNIT = stringPreferencesKey("unit")
        val DEMO = booleanPreferencesKey("demo_mode")
        val DISCLAIMER = booleanPreferencesKey("disclaimer_accepted_v1")
        val CSV_DIALECT = stringPreferencesKey("csv_dialect")
    }
}
