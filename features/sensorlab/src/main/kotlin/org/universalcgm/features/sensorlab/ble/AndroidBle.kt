package org.universalcgm.features.sensorlab.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.util.size
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

object BlePermissions {
    /** Runtime permissions needed to scan on [sdkInt]. Nothing beyond what scanning needs. */
    @SuppressLint("InlinedApi") // BLUETOOTH_SCAN is only returned when sdkInt >= 31
    fun required(sdkInt: Int = Build.VERSION.SDK_INT): List<String> =
        if (sdkInt >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_SCAN)
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
}

class AndroidBleEnvironment(context: Context) : BleEnvironment {
    private val app = context.applicationContext
    private val manager = app.getSystemService(BluetoothManager::class.java)

    override val isSupported: Boolean
        get() = app.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) && manager?.adapter != null

    @get:SuppressLint("MissingPermission") // isEnabled needs no runtime permission on any supported API level
    override val isEnabled: Boolean
        get() = manager?.adapter?.isEnabled == true

    override val missingPermissions: List<String>
        get() = BlePermissions.required().filter {
            ContextCompat.checkSelfPermission(app, it) != PackageManager.PERMISSION_GRANTED
        }

    override val locationServicesRequiredButOff: Boolean
        get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.S &&
            app.getSystemService(LocationManager::class.java)?.let { !LocationManagerCompat.isLocationEnabled(it) } == true
}

class AndroidBleScanner(context: Context, private val environment: BleEnvironment) : BleScanner {
    private val manager = context.applicationContext.getSystemService(BluetoothManager::class.java)

    @SuppressLint("MissingPermission") // checked via environment.missingPermissions immediately before use
    override fun scan(): Flow<RawAdvertisement> = callbackFlow {
        if (environment.missingPermissions.isNotEmpty()) {
            close(BleScanFailed(BleScanFailedCodes.PERMISSION))
            return@callbackFlow
        }
        val scanner = manager?.adapter?.bluetoothLeScanner
        if (scanner == null) {
            close(BleScanFailed(BleScanFailedCodes.NO_SCANNER))
            return@callbackFlow
        }
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                trySend(result.toRaw())
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach { trySend(it.toRaw()) }
            }

            override fun onScanFailed(errorCode: Int) {
                close(BleScanFailed(errorCode))
            }
        }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(null, settings, callback)
        awaitClose {
            try {
                scanner.stopScan(callback)
            } catch (_: SecurityException) {
                // Permission revoked mid-scan; the platform has already stopped it.
            } catch (_: IllegalStateException) {
                // Bluetooth turned off mid-scan; nothing to stop.
            }
        }
    }

    private fun ScanResult.toRaw() = RawAdvertisement(
        address = device.address,
        name = scanRecord?.deviceName,
        rssi = rssi,
        serviceUuids = scanRecord?.serviceUuids.orEmpty().map { it.uuid },
        manufacturerIds = scanRecord?.manufacturerSpecificData?.let { sa -> List(sa.size) { sa.keyAt(it) } }.orEmpty(),
    )
}
