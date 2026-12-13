package org.universalcgm.sensorlab

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.universalcgm.core.model.DiagnosticCategory
import org.universalcgm.core.model.DiagnosticEvent
import org.universalcgm.core.model.DiagnosticSeverity
import org.universalcgm.core.model.GlucoseUnit
import java.time.Duration

/**
 * Keeps the Libre 2 BLE stream alive while the app is in the background — the piece that
 * makes daily use (replacing a dedicated reader app) possible. Research builds only.
 *
 * - Started from SensorLab ("Начать приём"); `START_STICKY` asks the system to restart it
 *   after a process death, and a null-intent restart reconnects the stream.
 * - A boot receiver restarts the service after a reboot (best effort: some OEMs restrict
 *   foreground-service starts from BOOT_COMPLETED; exempt the app from battery
 *   optimisation if it does not come back).
 * - Holds a short partial wake lock around each status emission so the CPU can finish
 *   processing even when the device is dozing.
 *
 * Lifecycle only ([SRP]): the value notification lives in [ValueNotificationController],
 * the alarms in [GlucoseAlarmNotifications]/[AlarmRinger], the channels in
 * [NotificationChannels], the persisted settings in [ResearchPrefs].
 */
class Libre2StreamService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var wakeLock: PowerManager.WakeLock? = null

    /** The display unit shared by the value notification and the alarms (one collector). */
    private val displayUnitState = MutableStateFlow(GlucoseUnit.MMOL_L)

    private lateinit var valueNotifications: ValueNotificationController
    private lateinit var alarms: GlucoseAlarmNotifications
    private var alarmJob: kotlinx.coroutines.Job? = null

    /**
     * The reconnect hunt wake lock (owner report 2026-12-10: overnight gaps of 100–144
     * minutes — the phone's deep sleep froze the reconnect loop's own timers, and the
     * stream resumed only when the user woke the phone). While the phase is anything
     * but STREAMING the CPU is held awake for up to [MAX_HUNT_MS] per outage, so the
     * scans/background connects actually run; released the moment frames flow again
     * (a connected link keeps itself alive — the per-minute frames wake the host).
     */
    private var huntWakeLock: PowerManager.WakeLock? = null
    private var huntStartMs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val container = (application as UniversalCgmApplication).container
        val driver = FlavorBle.driver(container)
        serviceScope.launch {
            container.settings.settings.collect { settings ->
                displayUnitState.value = settings.unit
            }
        }
        valueNotifications = ValueNotificationController(
            context = this,
            scope = serviceScope,
            driver = driver,
            container = container,
            displayUnitState = displayUnitState.asStateFlow(),
            onEachStatus = { acquireShortWakeLock() },
        )
        alarms = GlucoseAlarmNotifications(
            context = this,
            driver = { FlavorBle.driver(container) },
            displayUnit = { displayUnitState.value },
            clock = { container.clock.instant() },
            log = { container.diagnosticLog.record(it) },
        )
        valueNotifications.bindSignalLossAlarms(
            post = { lastFrame -> alarms.postSignalLossAlarm(lastFrame) },
            cancel = { alarms.cancelSignalLoss() },
        )
        if (alarmJob?.isActive != true) {
            alarmJob = serviceScope.launch {
                driver.alarms.collect { event -> alarms.onAlarmEvent(event) }
            }
        }
        // 2026-12-10: the reconnect hunt lock — see [huntWakeLock].
        // 2026-12-13: plus the RTC alarm — deep sleep froze even the wake-locked loop;
        // only AlarmManager wakes the CPU from ANY sleep state.
        serviceScope.launch {
            driver.streamStatus.collect { s ->
                updateHuntWakeLock(s.phase == org.universalcgm.drivers.libre2ble.Libre2StreamEvent.Phase.STREAMING)
                if (s.phase == org.universalcgm.drivers.libre2ble.Libre2StreamEvent.Phase.STREAMING) {
                    ReconnectAlarm.cancel(this@Libre2StreamService)
                } else {
                    ReconnectAlarm.schedule(this@Libre2StreamService)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val container = (application as UniversalCgmApplication).container
        when (intent?.action) {
            ACTION_STOP -> {
                ResearchPrefs.setStreamActive(this, false)
                logServiceEvent(container, "ble.service_stopped")
                serviceScope.launch { FlavorBle.driver(container).stop() }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_ALARM_ACK -> {
                // Legacy dismissal path (the notifications dismiss through
                // AlarmAckReceiver, which also works from a locked screen).
                AlarmRinger.stopAll()
                getSystemService(android.app.NotificationManager::class.java)
                    .cancel(NotificationChannels.ALARM_NOTIFICATION_ID)
                return START_STICKY
            }
            else -> {
                startAsForeground()
                ResearchPrefs.setStreamActive(this, true)
                // The phone-setup facts ride along with every service start: whether
                // notifications can show AT ALL (permission), Doze exemption, radios —
                // exactly what a "no digits by the clock" report needs (owner report
                // 2026-11-26).
                val setup = readPhoneSetupState(this)
                logServiceEvent(
                    container,
                    "ble.service_started",
                    mapOf(
                        "notifications" to (setup.notifications?.toString() ?: "na"),
                        "battery_exempt" to setup.batteryExempt.toString(),
                        "bluetooth" to setup.bluetoothOn.toString(),
                        "nfc" to (setup.nfcOn?.toString() ?: "na"),
                    ),
                )
                val driver = FlavorBle.driver(container)
                if (!driver.provisioned) {
                    // Nothing to stream: do not keep a pointless service around.
                    ResearchPrefs.setStreamActive(this, false)
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }
                serviceScope.launch { driver.start() }
                valueNotifications.start()
                return START_STICKY
            }
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        releaseWakeLock()
        ReconnectAlarm.cancel(this)
        // The service going down (stream stopped, reboot) ends the ringing too: an alarm
        // with nobody producing values must not ring forever.
        AlarmRinger.stopAll()
        super.onDestroy()
    }

    private fun startAsForeground() {
        NotificationChannels.create(this)
        val notification = valueNotifications.startingNotification()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                NotificationChannels.VALUE_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } else {
            startForeground(NotificationChannels.VALUE_NOTIFICATION_ID, notification)
        }
    }

    /**
     * ~20 s partial wake lock per status emission: enough to process the value and let the
     * collector persist the measurement, without keeping the CPU awake between frames.
     */
    private fun acquireShortWakeLock() {
        try {
            val lock = wakeLock ?: getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GlucoLine::libre2frame")
                .also { wakeLock = it }
            lock.acquire(Duration.ofSeconds(20).toMillis())
        } catch (_: RuntimeException) {
            // Wake locks are best effort; missing them must never kill the stream.
        }
    }

    /** Holds (or releases) the reconnect hunt lock — see [huntWakeLock]. */
    private fun updateHuntWakeLock(streaming: Boolean) {
        try {
            val lock = huntWakeLock ?: getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GlucoLine::libre2reconnect")
                .also { huntWakeLock = it }
            if (streaming) {
                huntStartMs = 0L
                if (lock.isHeld) lock.release()
            } else {
                val now = android.os.SystemClock.elapsedRealtime()
                if (huntStartMs == 0L) huntStartMs = now
                // Renew while the hunt is young; past MAX_HUNT_MS let the phone sleep
                // (the slow-retry scans take over — they wake the CPU briefly).
                if (now - huntStartMs < MAX_HUNT_MS) {
                    lock.acquire(HUNT_RENEW_MS)
                } else if (lock.isHeld) {
                    lock.release()
                }
            }
        } catch (_: RuntimeException) {
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
            huntWakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: RuntimeException) {
        }
        wakeLock = null
        huntWakeLock = null
    }

    private fun logServiceEvent(
        container: AppContainer,
        code: String,
        details: Map<String, String> = emptyMap(),
    ) {
        container.diagnosticLog.record(
            DiagnosticEvent(container.clock.instant(), DiagnosticCategory.BLE, DiagnosticSeverity.INFO, code, details),
        )
    }

    companion object {
        const val ACTION_STOP = "org.universalcgm.sensorlab.LIBRE2_STOP"
        const val ACTION_ALARM_ACK = "org.universalcgm.sensorlab.LIBRE2_ALARM_ACK"

        /**
         * Reconnect hunt bounds (owner report 2026-12-10): the CPU is held awake for at
         * most 20 minutes per outage — the sensor normally advertises again within
         * minutes of a drop; beyond that the phone deserves its sleep and the slow
         * 5-minute retry scans continue.
         */
        private const val MAX_HUNT_MS = 20 * 60_000L
        private const val HUNT_RENEW_MS = 5 * 60_000L

        /** How the dismissal reached [AlarmAckReceiver] (diagnostics only). */
        const val EXTRA_ACK_VIA = "ack_via"

        fun start(context: Context) {
            context.startForegroundService(Intent(context, Libre2StreamService::class.java))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, Libre2StreamService::class.java).setAction(ACTION_STOP))
        }
    }
}

/** Best-effort autostart after reboot; battery-optimisation exemptions may still be needed. */
class Libre2StreamBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!ResearchPrefs.isStreamActive(context)) return
        try {
            Libre2StreamService.start(context)
        } catch (_: RuntimeException) {
            // FGS start from BOOT_COMPLETED is restricted on some OEMs; the user starts it
            // from SensorLab after such reboots.
        }
    }
}
