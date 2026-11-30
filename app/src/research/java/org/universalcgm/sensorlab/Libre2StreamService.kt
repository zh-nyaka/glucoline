package org.universalcgm.sensorlab

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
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
import kotlinx.coroutines.launch
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.ui.TimeFormat
import org.universalcgm.drivers.libre2ble.AlarmEngine
import org.universalcgm.drivers.libre2ble.Libre2StreamEvent
import java.time.Duration

/**
 * Keeps the Libre 2 BLE stream alive while the app is in the background — the piece that
 * makes daily use (replacing a dedicated reader app) possible. Research builds only.
 *
 * - Started from SensorLab ("Начать приём"); `START_STICKY` asks the system to restart it
 *   after a process death, and a null-intent restart reconnects the stream.
 * - A low-importance notification shows the phase and the last value; "Стоп" stops the
 *   service (and the stream) from the notification itself.
 * - Holds a short partial wake lock around each frame so the CPU can finish processing
 *   even when the device is dozing.
 * - A boot receiver restarts the service after a reboot (best effort: some OEMs restrict
 *   foreground-service starts from BOOT_COMPLETED; exempt the app from battery
 *   optimisation if it does not come back).
 *
 * Alarms (owner request 2026-11-30, «прям как будильник»): threshold breaches ring with a
 * looping ALARM-stream melody plus repeating strong vibration until the user dismisses
 * them — tap, swipe of the notification, or its «Отключить сигнал» button; all three work
 * from the locked screen (owner decision 2026-11-30: no full-screen page, the screen is
 * not lit). Everything the app plays itself ([AlarmRinger], Juggluco's recipe) rather than
 * relying on channel sound, which OEM builds treat too differently. Still research best
 * effort: the process must be alive to ring (a killed process is restarted by the system,
 * and the next out-of-range value re-raises within a minute). See docs/KNOWN_LIMITATIONS.md.
 */
class Libre2StreamService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val container = (application as UniversalCgmApplication).container
        when (intent?.action) {
            ACTION_STOP -> {
                ResearchStreamPrefs.setStreamActive(this, false)
                container.diagnosticLog.record(
                    org.universalcgm.core.model.DiagnosticEvent(
                        container.clock.instant(),
                        org.universalcgm.core.model.DiagnosticCategory.BLE,
                        org.universalcgm.core.model.DiagnosticSeverity.INFO,
                        "ble.service_stopped",
                    ),
                )
                serviceScope.launch { FlavorBle.driver(container).stop() }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_ALARM_ACK -> {
                // Legacy dismissal path (the new notifications dismiss through
                // AlarmAckReceiver, which also works from a locked screen).
                AlarmRinger.stopAll()
                getSystemService(NotificationManager::class.java).cancel(ALARM_NOTIFICATION_ID)
                return START_STICKY
            }
            else -> {
                startAsForeground()
                ResearchStreamPrefs.setStreamActive(this, true)
                // The phone-setup facts ride along with every service start: whether
                // notifications can show AT ALL (permission), Doze exemption, radios —
                // exactly what a "no digits by the clock" report needs (owner report
                // 2026-11-26).
                val setup = readPhoneSetupState(this)
                container.diagnosticLog.record(
                    org.universalcgm.core.model.DiagnosticEvent(
                        container.clock.instant(),
                        org.universalcgm.core.model.DiagnosticCategory.BLE,
                        org.universalcgm.core.model.DiagnosticSeverity.INFO,
                        "ble.service_started",
                        mapOf(
                            "notifications" to (setup.notifications?.toString() ?: "na"),
                            "battery_exempt" to setup.batteryExempt.toString(),
                            "bluetooth" to setup.bluetoothOn.toString(),
                            "nfc" to (setup.nfcOn?.toString() ?: "na"),
                        ),
                    ),
                )
                val driver = FlavorBle.driver(container)
                if (!driver.provisioned) {
                    // Nothing to stream: do not keep a pointless service around.
                    ResearchStreamPrefs.setStreamActive(this, false)
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }
                serviceScope.launch { driver.start() }
                observeStatus(container)
                return START_STICKY
            }
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        releaseWakeLock()
        // The service going down (stream stopped, reboot) ends the ringing too: an alarm
        // with nobody producing values must not ring forever.
        AlarmRinger.stopAll()
        super.onDestroy()
    }

    private fun startAsForeground() {
        createChannels(this)
        val notification = buildNotification(getString(R.string.ble_service_starting))
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private var statusJob: kotlinx.coroutines.Job? = null
    private var alarmJob: kotlinx.coroutines.Job? = null

    /** Last logged digit state of the clock slot (null = nothing posted yet). */
    private var digitsShown: Boolean? = null

    /** True while data is stale — drives the signal-loss alarm (owner 2026-11-26). */
    private var signalLost = false

    @Volatile
    private var displayUnit: org.universalcgm.core.model.GlucoseUnit = org.universalcgm.core.model.GlucoseUnit.MMOL_L

    private fun observeStatus(container: AppContainer) {
        if (statusJob?.isActive == true) return
        val driver = FlavorBle.driver(container)
        serviceScope.launch {
            container.settings.settings.collect { settings ->
                displayUnit = settings.unit
            }
        }
        // Owner request 2026-11-27: the clock notification must show the LATEST value,
        // whether it came from BLE, NFC or the meter. Manual entries go to the
        // measurements repository — this collector catches them and refreshes the
        // notification.
        serviceScope.launch {
            container.measurements.observeAll().collect { measurements ->
                val latest = measurements
                    .filter { it.measuredAt <= container.clock.instant() }
                    .maxByOrNull { it.measuredAt }
                if (latest != null && latest.sourceType == org.universalcgm.core.model.MeasurementSource.MANUAL_METER) {
                    // A manual meter reading just arrived — update the notification.
                    val title = GlucoseFormat.value(latest.valueMgDl, displayUnit) + " " + unitSuffix()
                    val manager = getSystemService(NotificationManager::class.java)
                    manager.notify(NOTIFICATION_ID, buildNotification(title, iconText(latest.valueMgDl), title))
                }
            }
        }
        statusJob = serviceScope.launch {
            driver.streamStatus.collect { status ->
                acquireShortWakeLock()
                // No frames for a while means the link silently died; allow for the poll
                // interval (a 10-min poll must not read as "no data"). The state goes into
                // THE ONE notification, so the clock slot always shows the value (or "?").
                // While the BLE stream is live, values are stale after ~3 min (poll-aware);
                // NFC-only usage (stream down) keeps the last scan's digits visible longer.
                val streaming = status.phase == Libre2StreamEvent.Phase.STREAMING
                val staleLimit = if (streaming) maxOf(3L, 2L * driver.pollIntervalMinutes) else 15L
                val lastFrame = status.lastFrameAt
                val stale = lastFrame == null ||
                    java.time.Duration.between(lastFrame, java.time.Instant.now()) > Duration.ofMinutes(staleLimit)
                var valueText: String? = null
                var titleText: String? = null
                val text = buildString {
                    val estimate = status.currentEstimateMgDl
                    if (estimate != null) {
                        if (stale) {
                            // Loss signal without a second status-bar icon: the same
                            // notification switches to "?" + "Нет данных с датчика".
                            valueText = "?"
                            titleText = getString(R.string.ble_no_data_title)
                            append(getString(R.string.ble_no_data_text))
                            lastFrame?.let { append(" (") ; append(TimeFormat.time(it)); append(")") }
                        } else {
                            valueText = iconText(estimate)
                            titleText = GlucoseFormat.value(estimate, displayUnit) + " " + unitSuffix() +
                                (status.trend?.let { " " + TrendGlyph(it) } ?: "")
                            // Owner request 2026-11-26: no raw value, no quality remarks in
                            // the notification — the value in the title is all it carries.
                        }
                    } else {
                        append(getString(R.string.ble_service_no_value))
                    }
                }
                val manager = getSystemService(NotificationManager::class.java)
                // Owner request 2026-11-26: a SEPARATE alarm for signal loss. When enabled
                // in Настройки, data going stale raises an insistent alarm on its own
                // channel (own melody); fresh data cancels it.
                if (stale != signalLost) {
                    signalLost = stale
                    container.diagnosticLog.record(
                        org.universalcgm.core.model.DiagnosticEvent(
                            container.clock.instant(),
                            org.universalcgm.core.model.DiagnosticCategory.BLE,
                            if (stale) org.universalcgm.core.model.DiagnosticSeverity.WARNING
                            else org.universalcgm.core.model.DiagnosticSeverity.INFO,
                            if (stale) "ble.signal_lost" else "ble.signal_restored",
                        ),
                    )
                    if (stale) {
                        if (getSharedPreferences(RESEARCH_PREFS_NAME, android.content.Context.MODE_PRIVATE)
                                .getBoolean(KEY_ALARM_SIGNAL_LOSS, false)
                        ) {
                            postSignalLossAlarm(lastFrame)
                        }
                    } else {
                        manager.cancel(SIGNAL_LOSS_NOTIFICATION_ID)
                        // Fresh data: the loss alarm stops ringing on its own.
                        AlarmRinger.stop("loss")
                    }
                }
                // Digit-state transitions, logged once per change: the next diagnostic
                // report then says exactly when the clock slot got its digits and, if it
                // lost them, WHY (no estimate / stale data) — instead of silence
                // (owner report 2026-11-26: "у часов не выводится" with a healthy stream).
                val showDigits = valueText != null
                if (showDigits != digitsShown) {
                    digitsShown = showDigits
                    container.diagnosticLog.record(
                        org.universalcgm.core.model.DiagnosticEvent(
                            container.clock.instant(),
                            org.universalcgm.core.model.DiagnosticCategory.BLE,
                            if (showDigits) org.universalcgm.core.model.DiagnosticSeverity.INFO
                            else org.universalcgm.core.model.DiagnosticSeverity.WARNING,
                            if (showDigits) "ble.digits_shown" else "ble.digits_lost",
                            buildMap {
                                if (showDigits) {
                                    put("value", titleText ?: valueText!!)
                                } else {
                                    put(
                                        "reason",
                                        if (status.currentEstimateMgDl == null) "no_estimate" else "stale",
                                    )
                                    put("phase", status.phase?.name?.lowercase() ?: "none")
                                    lastFrame?.let { put("last_frame", TimeFormat.time(it)) }
                                }
                            },
                        ),
                    )
                }
                manager.notify(NOTIFICATION_ID, buildNotification(text, valueText, titleText))
            }
        }
        if (alarmJob?.isActive != true) {
            alarmJob = serviceScope.launch {
                driver.alarms.collect { event ->
                    postAlarm(event)
                }
            }
        }
    }

    /**
     * Alarms (owner request 2026-11-30: «прям как будильник»): LOW and HIGH both ring the
     * same way — looping melody + strong repeating vibration. The ringing continues until
     * the user dismisses it (tap / swipe / button — see [AlarmAckReceiver]) or the values
     * are back in range for [AlarmEngine]'s re-arm delay.
     */
    private fun postAlarm(event: AlarmEngine.AlarmEvent) {
        val manager = getSystemService(NotificationManager::class.java)
        when (event) {
            is AlarmEngine.AlarmEvent.ReArmed -> {
                manager.cancel(ALARM_NOTIFICATION_ID)
                AlarmRinger.stop("low")
                AlarmRinger.stop("high")
                logAlarmEvent(
                    "ble.alarm_stopped_in_range", org.universalcgm.core.model.DiagnosticSeverity.INFO,
                    mapOf("value_mgdl" to event.valueMgDl.toInt().toString()),
                )
            }
            is AlarmEngine.AlarmEvent.Raised, is AlarmEngine.AlarmEvent.Refired -> {
                val kind: AlarmEngine.AlarmKind
                val value: Double
                val refired: Boolean
                when (event) {
                    is AlarmEngine.AlarmEvent.Raised -> {
                        kind = event.kind; value = event.valueMgDl; refired = false
                    }
                    is AlarmEngine.AlarmEvent.Refired -> {
                        kind = event.kind; value = event.valueMgDl; refired = true
                    }
                    is AlarmEngine.AlarmEvent.ReArmed -> return
                }
                val suffix = if (kind == AlarmEngine.AlarmKind.LOW) "low" else "high"
                val titleRes = if (kind == AlarmEngine.AlarmKind.LOW) R.string.ble_alarm_low_title else R.string.ble_alarm_high_title
                val driver = FlavorBle.driver((application as UniversalCgmApplication).container)
                val provisionalSuffix = if (driver.streamStatus.value.estimateProvisional) {
                    getString(R.string.ble_alarm_provisional)
                } else {
                    ""
                }
                // Owner rule (2026-11-25): every displayed value follows the app unit
                // (mmol/L unless mg/dL is chosen in settings) — nothing is hardcoded.
                val alarmValue = GlucoseFormat.value(value, displayUnit)
                val builder = Notification.Builder(this, "libre2_alarm_$suffix")
                    // The clock slot always shows the VALUE (owner request 2026-11-25), even
                    // during an alarm — the number is the icon, like Juggluco does.
                    .setSmallIcon(glucoseIcon(iconText(value)))
                    .setContentTitle(getString(titleRes))
                    .setContentText(getString(R.string.ble_alarm_text, alarmValue, unitSuffix()) + provisionalSuffix)
                    .setCategory(Notification.CATEGORY_ALARM)
                    .setPriority(Notification.PRIORITY_MAX)
                    .setContentIntent(acknowledgeIntent(1, "notification_tap"))
                    // Swipe = dismissal (owner request 2026-11-30: «смахнуть на
                    // заблокированном экране тоже считается»).
                    .setDeleteIntent(acknowledgeIntent(3, "notification_swipe"))
                    .setAutoCancel(true)
                    .addAction(
                        android.R.drawable.ic_media_pause,
                        getString(R.string.ble_alarm_dismiss),
                        acknowledgeIntent(4, "action_button"),
                    )
                manager.notify(ALARM_NOTIFICATION_ID, builder.build())
                // The ringing itself: looping melody + repeating strong vibration, owned by
                // the app (Juggluco's recipe), not by the notification channel.
                AlarmRinger.start(this, AlarmRinger.soundUri(this, suffix), suffix)
                acquireShortWakeLock()
                logAlarmEvent(
                    if (refired) "ble.alarm_refired" else "ble.alarm_raised",
                    org.universalcgm.core.model.DiagnosticSeverity.WARNING,
                    mapOf(
                        "kind" to suffix,
                        "value_mgdl" to value.toInt().toString(),
                        "melody" to (if (AlarmRinger.soundUri(this, suffix) == null) "vibration_only" else "alarm_stream"),
                    ),
                )
            }
        }
    }

    /** One diagnostic line of the alarm lifecycle — future reports answer from it alone. */
    private fun logAlarmEvent(
        code: String,
        severity: org.universalcgm.core.model.DiagnosticSeverity,
        details: Map<String, String>,
    ) {
        val container = (application as UniversalCgmApplication).container
        container.diagnosticLog.record(
            org.universalcgm.core.model.DiagnosticEvent(
                container.clock.instant(),
                org.universalcgm.core.model.DiagnosticCategory.BLE,
                severity,
                code,
                details,
            ),
        )
    }

    /**
     * Dismissal pending intent: a BROADCAST (Juggluco's DeleteReceiver pattern), not a
     * service start — starting services from the background is restricted on Android 12+,
     * and a notification tapped on a locked screen is exactly that.
     */
    private fun acknowledgeIntent(requestCode: Int, via: String): PendingIntent = PendingIntent.getBroadcast(
        this,
        requestCode,
        Intent(this, AlarmAckReceiver::class.java)
            .setAction(ACTION_ALARM_ACK)
            .putExtra(EXTRA_ACK_VIA, via),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Insistent signal-loss alarm on its own channel/melody (owner request 2026-11-26). */
    private fun postSignalLossAlarm(lastFrame: java.time.Instant?) {
        val manager = getSystemService(NotificationManager::class.java)
        val builder = Notification.Builder(this, "libre2_alarm_loss")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(getString(R.string.ble_alarm_loss_title))
            .setContentText(
                getString(R.string.ble_alarm_loss_text) +
                    (lastFrame?.let { " (" + TimeFormat.time(it) + ")" } ?: ""),
            )
            .setCategory(Notification.CATEGORY_ALARM)
            .setPriority(Notification.PRIORITY_MAX)
            .setContentIntent(acknowledgeIntent(1, "notification_tap"))
            .setDeleteIntent(acknowledgeIntent(3, "notification_swipe"))
            .setAutoCancel(true)
            .addAction(
                android.R.drawable.ic_media_pause,
                getString(R.string.ble_alarm_dismiss),
                acknowledgeIntent(4, "action_button"),
            )
        manager.notify(SIGNAL_LOSS_NOTIFICATION_ID, builder.build())
        // Opt-in alarm, but when enabled it rings like the glucose ones (owner request
        // 2026-11-30: «прям как будильник»).
        AlarmRinger.start(this, AlarmRinger.soundUri(this, "loss"), "loss")
        acquireShortWakeLock()
    }

    private fun unitSuffix(): String = getString(
        if (displayUnit == org.universalcgm.core.model.GlucoseUnit.MMOL_L) {
            R.string.ble_unit_mmol
        } else {
            R.string.ble_unit_mgdl
        },
    )

    /**
     * The glucose digits shown NEXT TO THE CLOCK (Juggluco-style, StatusIcon.java): white
     * bold text on a transparent 48x48 bitmap, auto-sized, used as the notification's small
     * icon. Android renders small icons in the status bar slot, so the number sits by the
     * clock; with PUBLIC visibility the same notification carries the value to the lock
     * screen. Owner-requested stable behaviour (2026-11-25).
     *
     * A FRESH bitmap per post (2026-11-26): the system snapshots the icon when the
     * notification is posted, and reusing one bitmap across rapid posts (frame → NFC scan
     * → frame within milliseconds) let it be captured mid-erase — an empty status-bar slot.
     */
    private fun glucoseIcon(valueText: String): android.graphics.drawable.Icon {
        val size = 48
        val bitmap = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        val paint = iconPaint ?: android.graphics.Paint().apply {
            textAlign = android.graphics.Paint.Align.CENTER
            isAntiAlias = true
            color = android.graphics.Color.WHITE
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            textSize = size * 0.8f
        }.also { iconPaint = it }
        paint.textSize = size * 0.8f
        val bounds = android.graphics.Rect()
        paint.getTextBounds(valueText, 0, valueText.length, bounds)
        val scale = maxOf(bounds.width(), bounds.height()).coerceAtLeast(1)
        paint.textSize = 1.01f * (size * 0.8f) * size / scale
        val y = size / 2f - (paint.descent() + paint.ascent()) / 2f
        canvas.drawText(valueText, 0, valueText.length, size / 2f, y, paint)
        return android.graphics.drawable.Icon.createWithBitmap(bitmap)
    }

    private var iconPaint: android.graphics.Paint? = null

    /** Short form for the status-bar digits: "11,9"; "8,0" -> "8" (trailing zero dropped). */
    private fun iconText(estimateMgDl: Double): String {
        val text = GlucoseFormat.value(estimateMgDl, displayUnit)
        return if (displayUnit == org.universalcgm.core.model.GlucoseUnit.MMOL_L && text.length > 3 && text.endsWith("0")) {
            text.dropLast(2)
        } else {
            text
        }
    }

    private fun TrendGlyph(t: org.universalcgm.core.model.TrendDirection): String =
        org.universalcgm.core.model.TrendDirection.arrowGlyph(t)

    private fun buildNotification(text: String, valueText: String? = null, titleText: String? = null): Notification {
        val stopIntent = PendingIntent.getService(
            this,
            0,
            Intent(this, Libre2StreamService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, VALUE_CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }.apply {
            if (valueText != null) {
                // The value is the title: visible in the shade and on the lock screen.
                setContentTitle(titleText ?: getString(R.string.ble_service_value_title, valueText, unitSuffix()))
                setSmallIcon(glucoseIcon(valueText))
            } else {
                setContentTitle(getString(R.string.ble_service_title))
                setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            }
            setContentText(text)
            setOngoing(true)
            setOnlyAlertOnce(true)
            // Show the value on the lock screen, not just the app name.
            setVisibility(Notification.VISIBILITY_PUBLIC)
            if (Build.VERSION.SDK_INT >= 31) {
                setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            }
            addAction(android.R.drawable.ic_media_pause, getString(R.string.ble_service_stop), stopIntent)
        }
        return builder.build()
    }

    /**
     * ~20 s partial wake lock per frame: enough to process the frame and let the collector
     * persist the measurement, without keeping the CPU awake between frames.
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

    private fun releaseWakeLock() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: RuntimeException) {
        }
        wakeLock = null
    }

    companion object {
        const val ACTION_STOP = "org.universalcgm.sensorlab.LIBRE2_STOP"
        const val ACTION_ALARM_ACK = "org.universalcgm.sensorlab.LIBRE2_ALARM_ACK"

        /** How the dismissal reached [AlarmAckReceiver] (diagnostics only). */
        const val EXTRA_ACK_VIA = "ack_via"

        /**
         * The value/clock-digits channel. Juggluco's exact recipe (Notify.java,
         * createNotificationChannel): **IMPORTANCE_HIGH with the channel sound removed**.
         * HIGH importance is what makes Android render the small icon (our glucose digits)
         * in the STATUS BAR next to the clock — IMPORTANCE_LOW shows the shade entry only,
         * which is exactly what the owner observed on 2026-11-26 ("в шторке значение есть,
         * а возле часов нет"). No sound: the value updates every minute; alarms live on
         * their own loud channel. Channel importance cannot be raised in place, so this is
         * a NEW id — the pre-2026-11-26 LOW channel is deleted below.
         */
        private const val VALUE_CHANNEL_ID = "libre2_stream_v2"
        private const val LEGACY_VALUE_CHANNEL_ID = "libre2_stream"
        private const val NOTIFICATION_ID = 42

        /** The alarm engine version whose channels [createChannels] may need to rebuild. */
        internal const val KEY_ALARM_ENGINE = "alarm_engine"
        internal const val ALARM_NOTIFICATION_ID = 43
        internal const val SIGNAL_LOSS_NOTIFICATION_ID = 44
        internal const val RESEARCH_PREFS_NAME = "libre2_ble_research"
        internal const val KEY_ALARM_SIGNAL_LOSS = "alarm_signal_loss"

        /** Channels for the value stream and the alarms; shared by the test-alarm button. */
        fun createChannels(context: android.content.Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(VALUE_CHANNEL_ID, context.getString(R.string.ble_service_channel), NotificationManager.IMPORTANCE_HIGH).apply {
                    setSound(null, null)
                },
            )
            // Delete the pre-2026-11-26 LOW-importance channel (same name, no icon slot).
            manager.deleteNotificationChannel(LEGACY_VALUE_CHANNEL_ID)
            manager.deleteNotificationChannel("libre2_alarm") // pre-split alarm channel
            val prefs = context.getSharedPreferences(RESEARCH_PREFS_NAME, android.content.Context.MODE_PRIVATE)
            // 2026-11-30 alarm engine v2: the three alarm channels carry NO sound — the
            // melody is played by [AlarmRinger] (looping, ALARM stream, Juggluco's
            // recipe), because channel sound differs across OEM builds (an insistent
            // channel sound can play once and stop — what the owner reported). The engine
            // marker deletes the sound-carrying channels one time on upgrade.
            if (prefs.getInt(KEY_ALARM_ENGINE, 1) < 2) {
                manager.deleteNotificationChannel("libre2_alarm_low")
                manager.deleteNotificationChannel("libre2_alarm_high")
                manager.deleteNotificationChannel("libre2_alarm_loss")
                prefs.edit().putInt(KEY_ALARM_ENGINE, 2).apply()
            }
            // Owner request 2026-11-26: THREE alarm channels — low, high and signal loss —
            // each with its own melody ("" = device default, "none" = silent → vibration
            // only). A channel is deleted and re-created only when its melody changes.
            for ((suffix, nameRes) in listOf("low" to R.string.ble_alarm_low_title, "high" to R.string.ble_alarm_high_title, "loss" to R.string.ble_alarm_loss_title)) {
                val id = "libre2_alarm_$suffix"
                val wanted = prefs.getString("alarm_sound_$suffix", null)
                val applied = prefs.getString("alarm_sound_${suffix}_applied", null)
                if (wanted != applied) {
                    manager.deleteNotificationChannel(id)
                    prefs.edit().putString("alarm_sound_${suffix}_applied", wanted).apply()
                }
                manager.createNotificationChannel(
                    NotificationChannel(id, context.getString(nameRes), NotificationManager.IMPORTANCE_HIGH).apply {
                        // The one-shot channel buzz on posting; the REPEATING strong
                        // vibration is AlarmRinger's job.
                        enableVibration(true)
                        vibrationPattern = longArrayOf(0, 400, 200, 400, 200, 400)
                        // No channel sound: AlarmRinger plays the chosen melody in a loop
                        // on the ALARM stream; a channel sound would overlap it.
                        setSound(null, null)
                        setBypassDnd(true)
                    },
                )
            }
        }

        fun start(context: Context) {
            context.startForegroundService(Intent(context, Libre2StreamService::class.java))
        }

        /**
         * Posts a test alarm through the REAL alarm path (owner request 2026-11-25,
         * amended 2026-11-30): looping melody + repeating strong vibration, dismissed
         * exactly like a real alarm (tap / swipe / action button). "Проверить сигнал" now
         * proves the alarm-clock behaviour itself, not just a heads-up.
         */
        fun postTestAlarm(context: Context) {
            createChannels(context)
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            fun ack(requestCode: Int, via: String) = PendingIntent.getBroadcast(
                context,
                requestCode,
                Intent(context, AlarmAckReceiver::class.java)
                    .setAction(ACTION_ALARM_ACK)
                    .putExtra(EXTRA_ACK_VIA, via),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val notification = Notification.Builder(context, "libre2_alarm_low")
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle(context.getString(R.string.ble_alarm_test_title))
                .setContentText(context.getString(R.string.ble_alarm_test_text))
                .setCategory(Notification.CATEGORY_ALARM)
                .setPriority(Notification.PRIORITY_MAX)
                .setContentIntent(ack(1, "notification_tap"))
                .setDeleteIntent(ack(3, "notification_swipe"))
                .addAction(
                    android.R.drawable.ic_media_pause,
                    context.getString(R.string.ble_alarm_dismiss),
                    ack(4, "action_button"),
                )
                .setAutoCancel(true)
                .build()
            manager.notify(ALARM_NOTIFICATION_ID, notification)
            AlarmRinger.start(context, AlarmRinger.soundUri(context, "low"), "low")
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
        if (!ResearchStreamPrefs.isStreamActive(context)) return
        try {
            Libre2StreamService.start(context)
        } catch (_: RuntimeException) {
            // FGS start from BOOT_COMPLETED is restricted on some OEMs; the user starts it
            // from SensorLab after such reboots.
        }
    }
}

/** Tiny preference bridge for the "should the stream run" flag. */
internal object ResearchStreamPrefs {
    private const val FILE = "libre2_ble_research"
    private const val KEY = "stream_active"

    fun isStreamActive(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY, false)

    fun setStreamActive(context: Context, active: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY, active).apply()
    }
}
