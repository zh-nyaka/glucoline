package org.universalcgm.sensorlab

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.universalcgm.core.model.AlarmQuiet
import org.universalcgm.core.model.CarbMeal
import org.universalcgm.core.model.CgmSampling
import org.universalcgm.core.model.DiagnosticCategory
import org.universalcgm.core.model.DiagnosticEvent
import org.universalcgm.core.model.DiagnosticSeverity
import org.universalcgm.core.model.GlucosePoint
import org.universalcgm.core.model.GlucosePredictor
import org.universalcgm.core.model.InsulinCatalog
import org.universalcgm.core.model.InsulinDose
import org.universalcgm.core.model.InsulinEvent
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.MeterRecalibration
import org.universalcgm.core.model.PersonalModel
import org.universalcgm.core.model.RecentCarbs
import org.universalcgm.drivers.libre2ble.AlarmEngine
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * The app side of [AlarmEngine.refireGate] (owner request 2026-12-01: «если на тревогу
 * отреагировали и выполнили действие — не повторять, если ничего катастрофического не
 * происходит и по прогнозу выровняется меньше чем за час»). Remembers the current alarm
 * episode — when it rang and when it was acknowledged — keeps the recent records at hand
 * (the dashboard may be closed: this runs in the stream service), and asks [AlarmQuiet].
 *
 * The forecast is the dashboard's: boluses on board, meals absorbing, basal drift and the
 * learned corrections, from a [PersonalModel] refreshed in the background at most every
 * [MODEL_TTL]. Without a model yet the alarm repeats as before.
 */
internal object AlarmQuietGate {
    private data class Episode(
        val kind: AlarmQuiet.Kind,
        val raisedAt: Instant,
        val raisedMgDl: Double,
        val ackAt: Instant? = null,
        val ackMgDl: Double? = null,
        /** The reason last logged, so the report gets one line per change, not per minute. */
        val lastReason: AlarmQuiet.Reason? = null,
    )

    private val MODEL_TTL: Duration = Duration.ofMinutes(30)

    @Volatile private var episode: Episode? = null
    @Volatile private var doses: List<InsulinDose> = emptyList()
    @Volatile private var meals: List<CarbMeal> = emptyList()
    @Volatile private var measurements: List<Measurement> = emptyList()
    @Volatile private var workouts: List<org.universalcgm.core.model.Workout> = emptyList()
    @Volatile private var model: Pair<Instant, PersonalModel>? = null
    @Volatile private var refreshing = false
    @Volatile private var container: AppContainer? = null

    /** Starts keeping the records at hand; called once when the driver is created. */
    fun start(c: AppContainer) {
        if (container != null) return
        container = c
        c.streamScope.launch { c.insulinDoses.observeAll().collect { doses = it } }
        c.streamScope.launch { c.carbMeals.observeAll().collect { meals = it } }
        c.streamScope.launch { c.measurements.observeAll().collect { measurements = it } }
        c.streamScope.launch { c.workouts.observeAll().collect { workouts = it } }
    }

    fun onRaised(kind: AlarmEngine.AlarmKind, valueMgDl: Double, at: Instant) {
        episode = Episode(kindOf(kind), at, valueMgDl)
    }

    fun onAcknowledged(at: Instant, valueMgDl: Double?) {
        episode = episode?.let { it.copy(ackAt = at, ackMgDl = valueMgDl ?: it.raisedMgDl) }
    }

    fun clear() {
        episode = null
    }

    /** [AlarmEngine.refireGate]: true = ring the repeat now. */
    fun mayRefire(kind: AlarmEngine.AlarmKind, valueMgDl: Double, at: Instant): Boolean {
        val c = container ?: return true
        val e = episode?.takeIf { it.kind == kindOf(kind) } ?: return true
        val (low, high) = FlavorBle.driver(c).alarmThresholds()
        val decision = AlarmQuiet.decide(
            kind = e.kind,
            raisedAt = e.raisedAt,
            acknowledgedAt = e.ackAt,
            baselineMgDl = e.ackMgDl ?: e.raisedMgDl,
            nowMgDl = valueMgDl,
            trendMgDlPerMin = trend(at),
            now = at,
            doses = doses,
            meals = meals,
            forecast = forecast(c, valueMgDl, at),
            lowMgDl = low ?: AlarmEngine.DEFAULT_LOW_MG_DL,
            highMgDl = high ?: AlarmEngine.DEFAULT_HIGH_MG_DL,
        )
        if (decision.reason != e.lastReason) {
            episode = e.copy(lastReason = decision.reason)
            // Only the interesting changes: going quiet, and breaking out of quiet.
            if (decision.quiet || e.lastReason == AlarmQuiet.Reason.QUIET) {
                c.diagnosticLog.record(
                    DiagnosticEvent(
                        at, DiagnosticCategory.BLE,
                        if (decision.quiet) DiagnosticSeverity.INFO else DiagnosticSeverity.WARNING,
                        if (decision.quiet) "ble.alarm_quiet" else "ble.alarm_breakthrough",
                        buildMap {
                            put("kind", e.kind.name.lowercase())
                            put("value_mgdl", valueMgDl.toInt().toString())
                            put("reason", decision.reason.name.lowercase())
                            decision.settlesInMinutes?.let { put("settles_min", it.toString()) }
                        },
                    ),
                )
            }
        }
        return !decision.quiet
    }

    private fun kindOf(kind: AlarmEngine.AlarmKind) =
        if (kind == AlarmEngine.AlarmKind.LOW) AlarmQuiet.Kind.LOW else AlarmQuiet.Kind.HIGH

    private fun cgm(): List<Measurement> =
        MeterRecalibration.apply(measurements).filter { it.sourceType == MeasurementSource.CGM && it.usableForAnalysis }.sortedBy { it.measuredAt }

    private fun trend(at: Instant): Double? {
        val sorted = cgm()
        val g = CgmSampling.valueAt(sorted, at, 5, 20) ?: return null
        val past = CgmSampling.valueAt(sorted, at.minus(Duration.ofMinutes(10)), 5, 20) ?: return null
        return (g - past) / 10.0
    }

    /** The forecast with the recorded insulin and food, 2 h; null without a model yet. */
    private fun forecast(c: AppContainer, valueMgDl: Double, at: Instant): List<GlucosePoint>? {
        val m = currentModel(c, at) ?: return null
        val coefficients = m.coefficients() ?: return null
        val f = m.forecastFactors
        val onBoard = doses.mapNotNull { d ->
            val p = InsulinCatalog.byId(d.profileId)?.takeIf { it.kind.bolus } ?: return@mapNotNull null
            val min = Duration.between(d.injectedAt, at).toMinutes()
            if (min < 0 || min > (p.delayMinutes + p.durationMinutes)) null else InsulinEvent(-min.toDouble(), d.units, f.profile(p))
        }
        val carbs = RecentCarbs.events(meals, at, emptyList(), coefficients, valueMgDl, f::carb, f::carbCurve)
        return GlucosePredictor.predict(valueMgDl, trend(at), onBoard, carbs, f.applyTo(coefficients), 120, m.drift, at)
    }

    /** The cached model; a stale or missing one is rebuilt in the background. */
    private fun currentModel(c: AppContainer, at: Instant): PersonalModel? {
        val cached = model
        if ((cached == null || Duration.between(cached.first, at) > MODEL_TTL) && !refreshing) {
            refreshing = true
            c.streamScope.launch(Dispatchers.Default) {
                runCatching {
                    val since = at.minus(Duration.ofDays(30))
                    PersonalModel.learn(
                        measurements.filter { it.measuredAt >= since }, meals.filter { it.eatenAt >= since },
                        doses.filter { it.injectedAt >= since }, workouts.filter { it.at >= since }, ZoneId.systemDefault(), at,
                    )
                }.onSuccess { model = at to it }
                refreshing = false
            }
        }
        return cached?.second
    }
}
