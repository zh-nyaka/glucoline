package org.universalcgm.sensorlab

import android.content.Context
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * The alarm-clock ringer (owner request 2026-11-30: «прям как будильник» — музыка и сильная
 * вибрация, не прекращающиеся без действия пользователя; смахнуть уведомление на
 * заблокированном экране тоже считается).
 *
 * Juggluco's recipe (Notify.java + ScanNfcV.vibrates, GPL-3.0, j-kaltes/Juggluco): the sound
 * and the vibration are played BY THE APP, not by the notification channel — channel
 * behaviour differs too much across OEM builds (an insistent channel sound silently plays
 * once on some ROMs, and a channel vibration pattern never repeats). Here:
 *  - a [Ringtone] on the ALARM audio stream with `setLooping(true)` (alarm-clock volume,
 *    audible in "Alarms only" DND);
 *  - a repeating amplitude-255 waveform ([VIBRATION_PATTERN]/[VIBRATION_AMPLITUDES],
 *    Juggluco's low-glucose pattern) — vibration attributes USAGE_ALARM where available;
 *  - everything repeats until [stop] is called from a user action (or when values are back
 *    in range); [start] is idempotent per [tag] so a re-fired alarm does not restart the
 *    sound from scratch.
 *
 * Process death stops both (the system owns neither) — the notification stays, and the
 * next out-of-range value re-raises the alarm within a minute, restarting the ringer.
 */
object AlarmRinger {
    /** Juggluco Notify.vibratealarm(kind=0): strong, "double-pulse", repeats from index 1. */
    private val VIBRATION_PATTERN = longArrayOf(0, 1000, 500, 100, 500, 500, 500, 100, 100)
    private val VIBRATION_AMPLITUDES = intArrayOf(0, 255, 128, 255, 0, 255, 0, 255, 50)
    private const val VIBRATION_REPEAT_INDEX = 1

    @Volatile
    private var ringtone: Ringtone? = null

    @Volatile
    private var vibrator: Vibrator? = null

    /** Which alarm (channel suffix) currently owns the ringer; null = silent. */
    @Volatile
    private var runningTag: String? = null

    /**
     * Starts (or keeps) ringing. [tag] is the owning alarm suffix ("low"/"high"/"loss"):
     * an alarm already ringing under another tag takes over the ringer.
     * [soundUri] null = the "Без звука" melody pick: vibration only.
     */
    @Synchronized
    fun start(context: Context, soundUri: android.net.Uri?, tag: String) {
        if (runningTag == tag) return
        stopInternal()
        runningTag = tag
        val app = context.applicationContext
        startVibration(app)
        startRingtone(app, soundUri)
    }

    /** Stops the ringer when the given alarm's conditions cleared (back in range…). */
    @Synchronized
    fun stop(tag: String) {
        if (runningTag == tag) stopInternal()
    }

    /** Stops everything — used by every USER action path (tap, swipe, button). */
    @Synchronized
    fun stopAll() {
        stopInternal()
    }

    private fun stopInternal() {
        runningTag = null
        try {
            ringtone?.stop()
        } catch (_: RuntimeException) {
        }
        ringtone = null
        try {
            vibrator?.cancel()
        } catch (_: RuntimeException) {
        }
        vibrator = null
    }

    private fun startVibration(app: Context) {
        try {
            val vib = vibrator(app) ?: return
            val effect = VibrationEffect.createWaveform(VIBRATION_PATTERN, VIBRATION_AMPLITUDES, VIBRATION_REPEAT_INDEX)
            if (Build.VERSION.SDK_INT >= 33) {
                vib.vibrate(
                    effect,
                    VibrationAttributes.Builder().setUsage(VibrationAttributes.USAGE_ALARM).build(),
                )
            } else {
                @Suppress("DEPRECATION") // Juggluco's exact pre-33 path: alarm audio attributes.
                vib.vibrate(
                    effect,
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build(),
                )
            }
            vibrator = vib
        } catch (_: RuntimeException) {
            // No vibrator hardware: the melody alone must still ring.
        }
    }

    private fun startRingtone(app: Context, soundUri: android.net.Uri?) {
        if (soundUri == null) return
        try {
            val ring = RingtoneManager.getRingtone(app, soundUri) ?: return
            ring.audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            // API 26–27 (Ringtone.setLooping is 28+): the melody plays once there —
            // the repeating strong vibration still marks the alarm; 26/27 devices are
            // 2017-era and vanishingly rare for this build.
            if (Build.VERSION.SDK_INT >= 28) {
                ring.isLooping = true
            }
            ring.play()
            ringtone = ring
        } catch (_: RuntimeException) {
            // Missing/unplayable melody: vibration alone continues.
        }
    }

    private fun vibrator(context: Context): Vibrator? =
        if (Build.VERSION.SDK_INT >= 31) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }

    /**
     * The melody for an alarm suffix from the Настройки picker: null → the picker's
     * "Без звука" (vibration only); "none" never reaches here (mapped to null too).
     */
    fun soundUri(context: Context, suffix: String): android.net.Uri? {
        val prefs = context.getSharedPreferences(Libre2StreamService.RESEARCH_PREFS_NAME, Context.MODE_PRIVATE)
        return when (val wanted = prefs.getString("alarm_sound_$suffix", null)) {
            null, "" ->
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            "none" -> null
            else -> android.net.Uri.parse(wanted)
        }
    }
}
