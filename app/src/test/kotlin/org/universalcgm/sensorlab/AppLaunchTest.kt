package org.universalcgm.sensorlab

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test

/** Launches the real MainActivity with the real AppContainer (Room, DataStore, drivers). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ru")
class AppLaunchTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun onboardingThenDashboardThenEveryTab() {
        compose.onNodeWithText("Понимаю, продолжить").performScrollTo().performClick()
        // The dashboard is ready when its window selector shows up (owner redesign
        // 2026-11-26: no explanatory banner anymore — just value, chart, cards).
        compose.waitUntil(5_000) { compose.onAllNodesWithText("24 ч").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("24 ч").assertIsDisplayed()

        compose.onNodeWithText("Измерения").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Поиск по заметке, значению или дате").fetchSemanticsNodes().isNotEmpty() }

        compose.onNodeWithText("Устройства").performClick()
        // The passive diagnostics (and the report) live on the Devices tab since the
        // SensorLab tab was removed (owner redesign 2026-11-26); they may be off-screen
        // in the small test viewport: scroll to them.
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Bluetooth LE"))
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Bluetooth LE").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("FreeStyle Libre 2"))
        compose.waitUntil(5_000) { compose.onAllNodesWithText("FreeStyle Libre 2").fetchSemanticsNodes().isNotEmpty() }

        compose.onNodeWithText("Настройки").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Единицы").fetchSemanticsNodes().isNotEmpty() }
    }
}
