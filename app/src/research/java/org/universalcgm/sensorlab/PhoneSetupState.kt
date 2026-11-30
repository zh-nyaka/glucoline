package org.universalcgm.sensorlab

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.nfc.NfcAdapter
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat

/**
 * Live snapshot of the system settings the stream depends on; pure queries, no writes.
 */
internal data class PhoneSetupState(
    /**
     * POST_NOTIFICATIONS (Android 13+). False → the clock digits, the lock screen value and
     * alarms are silently hidden. Null on Android ≤12 (granted at install).
     */
    val notifications: Boolean?,
    /** False while the app sits in the battery-optimization queue: Doze can freeze it. */
    val batteryExempt: Boolean,
    /** False when Bluetooth is off (the stream needs it; NFC scans do not). */
    val bluetoothOn: Boolean,
    /** NFC state; null when the phone has no NFC adapter (the row hides instead of lying). */
    val nfcOn: Boolean?,
    /**
     * System location state on Android ≤11, where BLE scan RESULTS only arrive with it on.
     * Null on Android 12+ (neverForLocation removes the requirement).
     */
    val location: Boolean?,
    /**
     * "Do Not Disturb access" (special access). With it, the alarm channel's bypassDnd
     * is honored and night alarms ring even in DND (owner request 2026-11-26:
     * alarms are life-critical). False → the setup card offers the grant screen.
     */
    val dndAccess: Boolean,
)

/** Reads the current state; safe on any ROM — unknown/absent services read as false/null. */
internal fun readPhoneSetupState(context: Context): PhoneSetupState {
    val notifications = if (Build.VERSION.SDK_INT >= 33) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    } else {
        null
    }
    val batteryExempt = try {
        context.getSystemService(PowerManager::class.java)
            ?.isIgnoringBatteryOptimizations(context.packageName) == true
    } catch (_: RuntimeException) {
        false
    }
    val bluetoothOn = try {
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? android.bluetooth.BluetoothManager)
            ?.adapter?.isEnabled == true
    } catch (_: RuntimeException) {
        false
    }
    val nfcOn = try {
        NfcAdapter.getDefaultAdapter(context)?.let { it.isEnabled }
    } catch (_: RuntimeException) {
        null
    }
    val location = if (Build.VERSION.SDK_INT < 31) {
        try {
            val manager = context.getSystemService(LocationManager::class.java)
            manager?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true ||
                manager?.isProviderEnabled(LocationManager.NETWORK_PROVIDER) == true
        } catch (_: RuntimeException) {
            false
        }
    } else {
        null
    }
    val dndAccess = try {
        context.getSystemService(android.app.NotificationManager::class.java)
            ?.isNotificationPolicyAccessGranted == true
    } catch (_: RuntimeException) {
        false
    }
    return PhoneSetupState(
        notifications = notifications,
        batteryExempt = batteryExempt,
        bluetoothOn = bluetoothOn,
        nfcOn = nfcOn,
        location = location,
        dndAccess = dndAccess,
    )
}
