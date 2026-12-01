package org.universalcgm.core.database

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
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
    /** Target band for Time-in-Range, mg/dL (owner request 2026-11-26). */
    val targetLowMgDl: Double = 70.0,
    val targetHighMgDl: Double = 180.0,
    /**
     * The glucose the calculator aims at, mg/dL (owner request 2026-11-30: «целевой
     * уровень глюкозы можно установить в настройках»). Null = the middle of the range.
     */
    val targetMgDl: Double? = null,
    /** Glucose chart plot height, dp (owner request 2026-11-28). 120–400. */
    val chartHeightDp: Int = 220,
    /**
     * Top of the glucose chart's Y axis, mg/dL (owner request 2026-11-30: «высота графика
     * в ммоль/л или мг/дл»). Null = automatic (14 mmol/L / 250 mg/dL).
     */
    val chartTopMgDl: Double? = null,
)

interface SettingsRepository {
    val settings: Flow<UserSettings>
    suspend fun setUnit(unit: GlucoseUnit)
    suspend fun setDemoMode(enabled: Boolean)
    suspend fun acceptDisclaimer()
    suspend fun setCsvDialect(name: String)
    suspend fun setTargetRange(lowMgDl: Double, highMgDl: Double)
    /** Null = aim at the middle of the target range. */
    suspend fun setTarget(mgDl: Double?) {}
    suspend fun setChartHeight(heightDp: Int)
    /** Null resets to the automatic Y-axis top. */
    suspend fun setChartTop(mgDl: Double?)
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
            targetLowMgDl = p[TARGET_LOW] ?: 70.0,
            targetHighMgDl = p[TARGET_HIGH] ?: 180.0,
            targetMgDl = p[TARGET],
            chartHeightDp = (p[CHART_HEIGHT] ?: 220).coerceIn(120, 400),
            chartTopMgDl = p[CHART_TOP]?.coerceIn(CHART_TOP_MIN_MGDL, CHART_TOP_MAX_MGDL),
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

    override suspend fun setTargetRange(lowMgDl: Double, highMgDl: Double) {
        store.edit {
            it[TARGET_LOW] = lowMgDl
            it[TARGET_HIGH] = highMgDl
        }
    }

    override suspend fun setTarget(mgDl: Double?) {
        store.edit { if (mgDl == null) it.remove(TARGET) else it[TARGET] = mgDl }
    }

    override suspend fun setChartHeight(heightDp: Int) {
        store.edit { it[CHART_HEIGHT] = heightDp.coerceIn(120, 400) }
    }

    override suspend fun setChartTop(mgDl: Double?) {
        store.edit {
            if (mgDl == null) it.remove(CHART_TOP) else it[CHART_TOP] = mgDl.coerceIn(CHART_TOP_MIN_MGDL, CHART_TOP_MAX_MGDL)
        }
    }

    private companion object {
        val UNIT = stringPreferencesKey("unit")
        val DEMO = booleanPreferencesKey("demo_mode")
        val DISCLAIMER = booleanPreferencesKey("disclaimer_accepted_v1")
        val CSV_DIALECT = stringPreferencesKey("csv_dialect")
        val TARGET_LOW = doublePreferencesKey("target_low_mgdl")
        val TARGET_HIGH = doublePreferencesKey("target_high_mgdl")
        val TARGET = doublePreferencesKey("target_mgdl")
        val CHART_HEIGHT = intPreferencesKey("chart_height_dp")
        val CHART_TOP = doublePreferencesKey("chart_top_mgdl")
    }
}

/** The calculator's aim: the typed target kept inside the range, else the range middle. */
val UserSettings.calculatorTargetMgDl: Double
    get() = targetMgDl?.coerceIn(targetLowMgDl, targetHighMgDl) ?: (targetLowMgDl + targetHighMgDl) / 2

/** Allowed range of [UserSettings.chartTopMgDl]: 8–30 mmol/L ≈ 144–540 mg/dL. */
const val CHART_TOP_MIN_MGDL = 140.0
const val CHART_TOP_MAX_MGDL = 540.0
