package org.universalcgm.sensorlab

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.launch
import org.universalcgm.core.database.snapshotBlocking
import org.universalcgm.core.ui.DisclaimerCard
import org.universalcgm.core.ui.uniformLabelSize
import org.universalcgm.features.dashboard.DashboardScreen
import org.universalcgm.features.dashboard.DashboardViewModel
import org.universalcgm.features.readings.ReadingsScreen
import org.universalcgm.features.readings.ReadingsViewModel
import org.universalcgm.features.sensorlab.DevicesContent
import org.universalcgm.features.sensorlab.DevicesViewModel
import org.universalcgm.features.sensorlab.SensorDiagnostics
import org.universalcgm.features.sensorlab.SensorLabViewModel
import org.universalcgm.features.settings.SettingsScreen
import org.universalcgm.features.settings.SettingsViewModel

private enum class Destination(val route: String, val label: Int, val icon: ImageVector) {
    DASHBOARD("dashboard", R.string.nav_dashboard, Icons.Filled.Home),
    READINGS("readings", R.string.nav_readings, Icons.AutoMirrored.Filled.List),
    CALCULATOR("calculator", R.string.nav_calculator, CalculatorIcon),
    HEALTH("health", R.string.nav_health, Icons.Filled.Favorite),
    SETTINGS("settings", R.string.nav_settings, Icons.Filled.Settings),
}

@Composable
fun UniversalCgmApp(container: AppContainer, appVersion: String) {
    val settings by container.settings.settings.collectAsState(initial = null)
    val current = settings ?: return
    if (!current.disclaimerAccepted) {
        val scope = rememberCoroutineScope()
        Onboarding(onAccept = { scope.launch { container.settings.acceptDisclaimer() } })
        return
    }

    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    // One font size for every item (owner 2026-11-30: «размер шрифта … в нижнем меню
    // разный»): the size the longest label («Калькулятор») fits in an item, with 6dp kept
    // free on each side so the last label doesn't press into the screen edge
    // («упирается прям в правый край»).
    val navLabels = Destination.entries.map { stringResource(it.label) }
    val navStyle = MaterialTheme.typography.labelMedium
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        bottomBar = {
            BoxWithConstraints {
                // M3 NavigationBar spaces its items 8dp apart.
                val item = (maxWidth - 8.dp * (navLabels.size - 1)) / navLabels.size
                val navSize = uniformLabelSize(navLabels, item - 12.dp, navStyle, minSp = 10, maxSp = 12)
                NavigationBar {
                    Destination.entries.forEachIndexed { i, d ->
                        val selected = backStack?.destination?.hierarchy?.any { it.route == d.route } == true
                        NavigationBarItem(
                            selected = selected,
                            onClick = {
                                nav.navigate(d.route) {
                                    popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(d.icon, contentDescription = null) },
                            label = {
                                Text(navLabels[i], style = navStyle.copy(fontSize = navSize), maxLines = 1, softWrap = false)
                            },
                        )
                    }
                }
            }
        },
    ) { padding ->
        // A plan reminder asked for a screen (owner 2026-12-01): go there once.
        val pendingRoute by container.pendingRoute.collectAsState()
        LaunchedEffect(pendingRoute) {
            pendingRoute?.let { route ->
                nav.navigate(route) { launchSingleTop = true }
                container.pendingRoute.value = null
            }
        }
        NavHost(nav, startDestination = Destination.DASHBOARD.route, modifier = Modifier.padding(padding)) {
            composable(Destination.DASHBOARD.route) {
                DashboardScreen(
                    viewModel {
                        DashboardViewModel(
                            container.measurements,
                            container.settings,
                            container.demoGenerator,
                            container.clock,
                            sensorWear = FlavorBle.sensorWear(container),
                            insulinDoses = container.insulinDoses,
                            carbMeals = container.carbMeals,
                            insulinSelection = container.insulinSelection,
                            workouts = container.workouts,
                            englishAdvice = container.language.language() == "en",
                            coefficients = org.universalcgm.core.database.CalculatorCoefficientStore(container.appContext),
                            myFoods = container.myFoods,
                            onMeterSaved = { value -> FlavorBle.addMeterCalibration(container, value) },
                            adviceLog = container.adviceLog,
                        )
                    },
                    rowCard = { FlavorBle.DashboardScanCard(container) },
                    belowCards = { FlavorBle.DashboardExtra(container) },
                )
            }
            composable(Destination.READINGS.route) {
                ReadingsScreen(
                    viewModel {
                        ReadingsViewModel(
                            container.measurements,
                            container.settings,
                            container.clock,
                            onMeterSaved = { value -> FlavorBle.addMeterCalibration(container, value) },
                            insulinDoses = container.insulinDoses,
                            carbMeals = container.carbMeals,
                            workouts = container.workouts,
                            chosenInsulins = { container.insulinSelection.bolusId() to container.insulinSelection.basalId() },
                        )
                    },
                    defaultBolusId = { container.insulinSelection.bolusId() },
                )
            }
            composable(Destination.CALCULATOR.route) {
                org.universalcgm.features.health.CalculatorScreen(
                    viewModel {
                        org.universalcgm.features.health.CalculatorViewModel(
                            doseRepo = container.insulinDoses,
                            mealRepo = container.carbMeals,
                            measureRepo = container.measurements,
                            settings = container.settings,
                            clock = container.clock,
                            cycleStore = org.universalcgm.core.database.CycleStore(container.appContext),
                            insulinSelection = container.insulinSelection,
                            coefficients = org.universalcgm.core.database.CalculatorCoefficientStore(container.appContext),
                            workoutRepo = container.workouts,
                            planStore = container.activePlans,
                            reminders = container.planReminders,
                            adviceLog = container.adviceLog,
                        )
                    },
                    viewModel {
                        org.universalcgm.features.health.MyFoodViewModel(
                            foodRepo = container.myFoods,
                            mealRepo = container.carbMeals,
                            doseRepo = container.insulinDoses,
                            measureRepo = container.measurements,
                            coefficients = org.universalcgm.core.database.CalculatorCoefficientStore(container.appContext),
                            clock = container.clock,
                            workoutRepo = container.workouts,
                        )
                    },
                    // The «Базал» tab (owner request 2026-12-01: moved here from Здоровье).
                    basalViewModel = viewModel { healthViewModel(container) },
                )
            }
            composable(Destination.HEALTH.route) {
                org.universalcgm.features.health.HealthScreen(
                    viewModel { healthViewModel(container) },
                )
            }
            composable(Destination.SETTINGS.route) {
                SettingsScreen(
                    viewModel {
                        SettingsViewModel(
                            settings = container.settings,
                            repository = container.measurements,
                            documents = container.documents,
                            rotatePseudonymSalt = container.saltStore::rotate,
                            clock = container.clock,
                            appContext = container.appContext,
                            locale = {
                                if (container.language.language() == "en") java.util.Locale.ENGLISH
                                else java.util.Locale("ru")
                            },
                            doseRepo = container.insulinDoses,
                            mealRepo = container.carbMeals,
                            workoutRepo = container.workouts,
                            sharer = container.sharer,
                            forecastLog = container.adviceLog::all,
                        )
                    },
                    appVersion = appVersion,
                    researchDiabetes = { FlavorBle.SettingsSectionDiabetes(container) },
                    researchPhone = { FlavorBle.SettingsSectionPhone() },
                    insulinSelection = container.insulinSelection,
                    languageStore = container.language,
                    devicesContent = {
                        val sensorLabViewModel = viewModel {
                            SensorLabViewModel(
                                nfc = container.nfc,
                                ble = container.ble,
                                log = container.diagnosticLog,
                                clock = container.clock,
                                documents = container.documents,
                                appVersion = appVersion,
                                sdkInt = Build.VERSION.SDK_INT,
                                dataSummary = { diagnosticDataSummary(container) },
                            )
                        }
                        DevicesContent(
                            viewModel { DevicesViewModel(container.drivers) },
                            diagnostics = { SensorDiagnostics(sensorLabViewModel) },
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun Onboarding(onAccept: () -> Unit) {
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                stringResource(R.string.onboarding_title),
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.semantics { heading() },
            )
            DisclaimerCard()
            Text(stringResource(R.string.onboarding_can_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            Text(stringResource(R.string.onboarding_can), style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(R.string.onboarding_cannot_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            Text(stringResource(R.string.onboarding_cannot), style = MaterialTheme.typography.bodyLarge)
            Button(onClick = onAccept) { Text(stringResource(R.string.onboarding_accept)) }
        }
    }
}

/**
 * The diagnostic report's «how much data» lines (owner request 2026-12-01): reads the
 * diary once (1 s budget per table, like the Здоровье page) and counts.
 */
private fun diagnosticDataSummary(container: AppContainer): List<String> {
    fun <T> read(flow: kotlinx.coroutines.flow.Flow<List<T>>): List<T> = flow.snapshotBlocking(1_000L)
    val report = org.universalcgm.core.model.DataSufficiency.summarize(
        cgm = read(container.measurements.observeAll()),
        meals = read(container.carbMeals.observeAll()),
        doses = read(container.insulinDoses.observeAll()),
        workouts = read(container.workouts.observeAll()),
        zone = java.time.ZoneId.systemDefault(),
        now = container.clock.instant(),
    )
    return org.universalcgm.core.model.DataSufficiency.lines(report)
}

/** Здоровье and the calculator's «Базал» tab read the same records. */
private fun healthViewModel(container: AppContainer) = org.universalcgm.features.health.HealthViewModel(
    healthRepo = container.healthEntries,
    clock = container.clock,
    doseRepo = container.insulinDoses,
    mealRepo = container.carbMeals,
    measureRepo = container.measurements,
    ketoneRepo = container.ketones,
    workoutRepo = container.workouts,
    coefficients = org.universalcgm.core.database.CalculatorCoefficientStore(container.appContext),
    settings = container.settings,
)
