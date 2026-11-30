package org.universalcgm.sensorlab

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.universalcgm.core.model.DiagnosticCategory
import org.universalcgm.core.model.DiagnosticEvent
import org.universalcgm.core.model.DiagnosticSeverity
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.ui.TimeFormat
import org.universalcgm.drivers.libre2ble.Libre2BleDriver
import org.universalcgm.drivers.libre2ble.Libre2StreamEvent
import org.universalcgm.drivers.libre2ble.StreamStatus
import java.time.Duration
import java.time.Instant

/**
 * THE ONE notification the Libre 2 pipeline shows: the current value as the status-bar
 * digits next to the clock, the phase in the shade, the "Стоп" action. Owns everything
 * about it — the stale-data detection ("?" + «Нет данных с датчика»), the optional
 * signal-loss alarm transitions, the digit-state diagnostics, and the refresh on manual
 * meter entries (owner request 2026-11-27: the clock notification shows the LATEST value,
 * whatever its source).
 */
internal class ValueNotificationController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val driver: Libre2BleDriver,
    private val container: AppContainer,
    private val displayUnitState: kotlinx.coroutines.flow.StateFlow<GlucoseUnit>,
    private val onEachStatus: () -> Unit,
) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    private val displayUnit: GlucoseUnit get() = displayUnitState.value

    private val icons = GlucoseNotificationIcon { displayUnit }

    private var statusJob: Job? = null

    /** Last logged digit state of the clock slot (null = nothing posted yet). */
    private var digitsShown: Boolean? = null

    /** True while data is stale — drives the signal-loss alarm (owner 2026-11-26). */
    private var signalLost = false

    private var postSignalLoss: ((Instant?) -> Unit)? = null
    private var cancelSignalLoss: (() -> Unit)? = null

    /** The service injects the signal-loss alarm actions (created after this controller). */
    fun bindSignalLossAlarms(post: (Instant?) -> Unit, cancel: () -> Unit) {
        postSignalLoss = post
        cancelSignalLoss = cancel
    }

    /** Starts the collectors once; safe to call on every service start. */
    fun start() {
        scope.launch {
            container.measurements.observeAll().collect { measurements ->
                val latest = measurements
                    .filter { it.measuredAt <= container.clock.instant() }
                    .maxByOrNull { it.measuredAt }
                if (latest != null && latest.sourceType == MeasurementSource.MANUAL_METER) {
                    // A manual meter reading just arrived — update the notification.
                    val title = GlucoseFormat.value(latest.valueMgDl, displayUnit) + " " +
                        GlucoseTexts.unitSuffix(context, displayUnit)
                    manager.notify(
                        NotificationChannels.VALUE_NOTIFICATION_ID,
                        valueNotification(title, shortDigits(latest.valueMgDl), title),
                    )
                }
            }
        }
        if (statusJob?.isActive == true) return
        statusJob = scope.launch {
            driver.streamStatus.collect { status -> onStatus(status) }
        }
    }

    /** The notification the service starts in the foreground with ("подключение…"). */
    fun startingNotification(): Notification = valueNotification(context.getString(R.string.ble_service_starting))

    private fun onStatus(status: StreamStatus) {
        onEachStatus()
        // No frames for a while means the link silently died; allow for the poll interval
        // (a 10-min poll must not read as "no data"). While the BLE stream is live, values
        // are stale after ~3 min (poll-aware); NFC-only usage (stream down) keeps the last
        // scan's digits visible longer.
        val streaming = status.phase == Libre2StreamEvent.Phase.STREAMING
        val staleLimit = if (streaming) maxOf(3L, 2L * driver.pollIntervalMinutes) else 15L
        val lastFrame = status.lastFrameAt
        val stale = lastFrame == null ||
            Duration.between(lastFrame, Instant.now()) > Duration.ofMinutes(staleLimit)
        var valueText: String? = null
        var titleText: String? = null
        val text = buildString {
            val estimate = status.currentEstimateMgDl
            if (estimate != null) {
                if (stale) {
                    // Loss signal without a second status-bar icon: the same notification
                    // switches to "?" + "Нет данных с датчика".
                    valueText = "?"
                    titleText = context.getString(R.string.ble_no_data_title)
                    append(context.getString(R.string.ble_no_data_text))
                    lastFrame?.let { append(" ("); append(TimeFormat.time(it)); append(")") }
                } else {
                    valueText = shortDigits(estimate)
                    titleText = GlucoseFormat.value(estimate, displayUnit) + " " +
                        GlucoseTexts.unitSuffix(context, displayUnit) +
                        (status.trend?.let { " " + GlucoseTexts.trendGlyph(it) } ?: "")
                    // Owner request 2026-11-26: no raw value, no quality remarks in the
                    // notification — the value in the title is all it carries.
                }
            } else {
                append(context.getString(R.string.ble_service_no_value))
            }
        }
        handleSignalLossTransition(stale, lastFrame)
        logDigitsTransition(valueText, titleText, status, lastFrame)
        manager.notify(
            NotificationChannels.VALUE_NOTIFICATION_ID,
            valueNotification(text, valueText, titleText),
        )
    }

    private fun handleSignalLossTransition(stale: Boolean, lastFrame: Instant?) {
        if (stale == signalLost) return
        signalLost = stale
        log(
            if (stale) "ble.signal_lost" else "ble.signal_restored",
            if (stale) DiagnosticSeverity.WARNING else DiagnosticSeverity.INFO,
        )
        if (stale) {
            if (ResearchPrefs.prefs(context).getBoolean(ResearchPrefs.KEY_ALARM_SIGNAL_LOSS, false)) {
                postSignalLoss?.invoke(lastFrame)
            }
        } else {
            cancelSignalLoss?.invoke()
        }
    }

    private fun logDigitsTransition(
        valueText: String?,
        titleText: String?,
        status: StreamStatus,
        lastFrame: Instant?,
    ) {
        val showDigits = valueText != null
        if (showDigits == digitsShown) return
        digitsShown = showDigits
        // Digit-state transitions, logged once per change: the next diagnostic report then
        // says exactly when the clock slot got its digits and, if it lost them, WHY (no
        // estimate / stale data) — instead of silence (owner report 2026-11-26: "у часов
        // не выводится" with a healthy stream).
        log(
            if (showDigits) "ble.digits_shown" else "ble.digits_lost",
            if (showDigits) DiagnosticSeverity.INFO else DiagnosticSeverity.WARNING,
        ) {
            if (showDigits) {
                put("value", titleText ?: valueText!!)
            } else {
                put("reason", if (status.currentEstimateMgDl == null) "no_estimate" else "stale")
                put("phase", status.phase?.name?.lowercase() ?: "none")
                lastFrame?.let { put("last_frame", TimeFormat.time(it)) }
            }
        }
    }

    /** The value notification: value in the title, digits as the small icon, "Стоп" action. */
    private fun valueNotification(
        text: String,
        valueText: String? = null,
        titleText: String? = null,
    ): Notification {
        val stopIntent = PendingIntent.getService(
            context,
            0,
            Intent(context, Libre2StreamService::class.java).setAction(Libre2StreamService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(context, NotificationChannels.VALUE_CHANNEL_ID).apply {
            if (valueText != null) {
                // The value is the title: visible in the shade and on the lock screen.
                setContentTitle(titleText ?: context.getString(R.string.ble_service_value_title, valueText, GlucoseTexts.unitSuffix(context, displayUnit)))
                setSmallIcon(icons.icon(valueText))
            } else {
                setContentTitle(context.getString(R.string.ble_service_title))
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
            addAction(android.R.drawable.ic_media_pause, context.getString(R.string.ble_service_stop), stopIntent)
        }.build()
    }

    /** Short form for the status-bar digits: "11,9"; "8,0" -> "8" (trailing zero dropped). */
    private fun shortDigits(estimateMgDl: Double): String {
        val text = GlucoseFormat.value(estimateMgDl, displayUnit)
        return if (displayUnit == GlucoseUnit.MMOL_L && text.length > 3 && text.endsWith("0")) {
            text.dropLast(2)
        } else {
            text
        }
    }

    private fun log(code: String, severity: DiagnosticSeverity) {
        container.diagnosticLog.record(
            DiagnosticEvent(container.clock.instant(), DiagnosticCategory.BLE, severity, code),
        )
    }

    private inline fun log(
        code: String,
        severity: DiagnosticSeverity,
        details: MutableMap<String, String>.() -> Unit,
    ) {
        container.diagnosticLog.record(
            DiagnosticEvent(container.clock.instant(), DiagnosticCategory.BLE, severity, code, buildMap(details)),
        )
    }
}
