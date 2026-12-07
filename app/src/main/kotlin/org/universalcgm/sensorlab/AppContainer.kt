package org.universalcgm.sensorlab

import android.app.Application
import androidx.core.net.toUri
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.universalcgm.core.database.CarbMealRepository
import org.universalcgm.core.database.DataStoreSettingsRepository
import org.universalcgm.core.database.InstallSaltStore
import org.universalcgm.core.database.InsulinDoseRepository
import org.universalcgm.core.database.InsulinSelectionStore
import org.universalcgm.core.database.MeasurementRepository
import org.universalcgm.core.database.SettingsRepository
import org.universalcgm.core.database.createCarbMealRepository
import org.universalcgm.core.database.createInsulinDoseRepository
import org.universalcgm.core.database.createMeasurementRepository
import org.universalcgm.core.export.DocumentSink
import org.universalcgm.core.model.Pseudonymizer
import org.universalcgm.drivers.api.DriverRegistry
import org.universalcgm.drivers.api.InMemoryDiagnosticLog
import org.universalcgm.drivers.demo.DemoDriver
import org.universalcgm.drivers.demo.DemoGlucoseGenerator
import org.universalcgm.drivers.libre2.AndroidNfcDiscoveryController
import org.universalcgm.drivers.libre2.Libre2DiagnosticsDriver
import org.universalcgm.drivers.ottai.OttaiResearchDriver
import org.universalcgm.features.sensorlab.ble.AndroidBleEnvironment
import org.universalcgm.features.sensorlab.ble.AndroidBleScanner
import org.universalcgm.features.sensorlab.ble.BleDiagnostics
import org.universalcgm.features.sensorlab.ble.BleSanitizer
import java.io.IOException
import java.time.Clock

/**
 * Manual dependency injection: one place that wires the object graph. Chosen over Hilt to
 * keep the build small and the graph obvious (docs/ARCHITECTURE.md).
 */
class AppContainer(app: Application) {
    val clock: Clock = Clock.systemUTC()
    /** Declared before [appScope]: its failure handler writes here. */
    val diagnosticLog = InMemoryDiagnosticLog()

    /**
     * Owner report 2026-12-07 («отсканировала датчик — приложение вылетело»): [MainScope]
     * carries NO exception handler, so any failing `launch` child (e.g. a measurement
     * save fired from the NFC sink) reached the default uncaught handler and KILLED the
     * process. [CoroutineExceptionHandler] turns that into `app.coroutine_failed` — the
     * app stays alive, and the diagnostic report carries the reason with a stack.
     */
    internal val appScope: CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main + CoroutineExceptionHandler { _, t ->
            diagnosticLog.record(
                org.universalcgm.core.model.DiagnosticEvent(
                    at = clock.instant(),
                    category = org.universalcgm.core.model.DiagnosticCategory.SYSTEM,
                    severity = org.universalcgm.core.model.DiagnosticSeverity.ERROR,
                    code = "app.coroutine_failed",
                    details = mapOf(
                        "error" to t::class.java.simpleName,
                        "detail" to (t.message ?: "").take(120),
                        "stack" to t.stackTrace.take(12).joinToString(" | ") {
                            "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}"
                        },
                    ),
                ),
            )
        },
    )

    /** Long-running research data streams: survives navigation, dies with the process. */
    internal val streamScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Application context for flavor code that needs platform services. */
    val appContext: android.content.Context = app.applicationContext

    val measurements: MeasurementRepository = createMeasurementRepository(app)
    val settings: SettingsRepository = DataStoreSettingsRepository(app)

    /** Insulin injections + carb meals + the user's insulin choices (owner feature 2026-11-26). */
    val insulinDoses: InsulinDoseRepository = createInsulinDoseRepository(app)
    val carbMeals: CarbMealRepository = createCarbMealRepository(app)
    val insulinSelection = InsulinSelectionStore(app)

    /** «Моя еда» — habitual dishes measured by their meals (owner request 2026-11-30). */
    val myFoods: org.universalcgm.core.database.MyFoodRepository =
        org.universalcgm.core.database.createMyFoodRepository(app)

    /** In-app language: ru / en (owner request 2026-11-26). */
    val language = org.universalcgm.core.database.LanguageStore(app)

    /** The dish plan being carried out and its reminders (owner request 2026-12-01). */
    val activePlans = org.universalcgm.core.database.ActivePlanStore(app)
    val planReminders = PlanReminderScheduler(app)

    /** A screen to open, set by MainActivity from a reminder tap; the nav host consumes it. */
    val pendingRoute = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    init {
        // AlarmManager forgets its alarms on a reboot: re-arm what the stored plan still has ahead.
        activePlans.load()?.takeUnless { it.finished(clock.instant()) }?.let {
            org.universalcgm.features.health.MealPlanRunner.scheduleAll(it, planReminders, language.language() == "en", clock.instant())
        }
    }

    /** The workout history for the chart bands + advice engine (owner request 2026-11-28). */
    val workouts: org.universalcgm.core.database.WorkoutRepository =
        org.universalcgm.core.database.createWorkoutRepository(app)

    /** Blood-ketone measurements; entry + ketoacidosis banner live in «Здоровье» (owner 2026-11-30). */
    val ketones: org.universalcgm.core.database.KetoneRepository =
        org.universalcgm.core.database.createKetoneRepository(app)

    /** Health complication ratings (owner request 2026-11-27). */
    val healthEntries: org.universalcgm.core.database.HealthEntryRepository =
        org.universalcgm.core.database.createHealthEntryRepository(app)

    val saltStore = InstallSaltStore(app)
    private val pseudonymizer = Pseudonymizer(saltStore::salt)

    init {
        // Research builds: construct the Libre 2 BLE driver and its NFC hook first, so the
        // discovery controller can be wired with them. Standard builds: no-op.
        FlavorBle.init(app)
    }

    val nfc = AndroidNfcDiscoveryController(
        context = app,
        pseudonymizer = pseudonymizer,
        clock = clock,
        sink = diagnosticLog,
        mainScope = appScope,
        researchCommandsEnabled = BuildConfig.RESEARCH_NFC_COMMANDS,
        gen2EnableHook = FlavorBle.gen2EnableHook(this),
        gen2ReadHook = FlavorBle.gen2ReadHook(this),
    )

    private val bleEnvironment = AndroidBleEnvironment(app)
    val ble = BleDiagnostics(AndroidBleScanner(app, bleEnvironment), bleEnvironment, BleSanitizer(pseudonymizer), clock, diagnosticLog)

    val demoGenerator = DemoGlucoseGenerator()
    private val demoDriver = DemoDriver(clock, demoGenerator)

    val drivers = DriverRegistry(
        listOf(
            Libre2DiagnosticsDriver(nfc, clock),
            OttaiResearchDriver(clock),
            demoDriver,
        ) + FlavorBle.extraDrivers(this),
        researchMode = BuildConfig.RESEARCH_NFC_COMMANDS,
    )

    val documents = DocumentSink { target, content ->
        withContext(Dispatchers.IO) {
            val stream = app.contentResolver.openOutputStream(target.toUri(), "wt") ?: throw IOException("cannot open target")
            stream.use(content)
        }
    }

    val sharer = AndroidFileSharer(app)

    /** What the app forecast and advised, to check against reality (owner 2026-12-02). */
    val adviceLog = org.universalcgm.core.database.AdviceLogStore(app)

    init {
        // The demo driver's state mirrors the user's demo-mode switch.
        appScope.launch {
            settings.settings.map { it.demoMode }.distinctUntilChanged().collect { on ->
                if (on) demoDriver.start() else demoDriver.stop()
            }
        }
        // One-time seed (owner request 2026-11-28): the workout used to be a single
        // prefs timestamp — copy it into the Room history the first time the new
        // repository runs, so the old record is not silently lost.
        val legacyPrefs = app.getSharedPreferences("app_prefs", android.content.Context.MODE_PRIVATE)
        if (!legacyPrefs.getBoolean("workout_seeded_v1", false)) {
            legacyPrefs.edit().putBoolean("workout_seeded_v1", true).apply()
            org.universalcgm.core.database.WorkoutStore(app).last()?.let { last ->
                appScope.launch { workouts.save(last) }
            }
        }
    }
}
