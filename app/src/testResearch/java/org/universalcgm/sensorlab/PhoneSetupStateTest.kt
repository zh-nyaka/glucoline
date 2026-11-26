package org.universalcgm.sensorlab

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Pins the «Подготовка телефона» state reader (owner request 2026-11-26): which rows the
 * checklist shows on a given Android version, and that absent hardware hides its row
 * instead of showing a false "off".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneSetupStateTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `modern android needs notifications and battery exemption`() {
        val state = readPhoneSetupState(context)
        // Robolectric defaults: runtime permission not granted, app not Doze-exempt.
        assertEquals(false, state.notifications)
        assertEquals(false, state.batteryExempt)
    }

    @Test
    fun `no NFC hardware hides the row instead of lying`() {
        val state = readPhoneSetupState(context)
        assertNull(state.nfcOn)
    }

    @Test
    fun `android 12 and newer does not require system location for scans`() {
        val state = readPhoneSetupState(context)
        assertNull(state.location)
    }

    @Test
    fun `do not disturb access is off until granted`() {
        // Robolectric default: no special notification-policy access — the setup card
        // must offer the grant screen for night alarms.
        assertEquals(false, readPhoneSetupState(context).dndAccess)
    }
}
