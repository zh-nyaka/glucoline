package org.universalcgm.sensorlab

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Icon
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.TrendDirection
import org.universalcgm.core.ui.GlucoseFormat

/**
 * The Juggluco-style glucose digits shown NEXT TO THE CLOCK (StatusIcon.java): white bold
 * text on a transparent 48×48 bitmap, auto-sized, used as the notification's small icon.
 * Android renders small icons in the status-bar slot, so the number sits by the clock; with
 * PUBLIC visibility the same notification carries the value to the lock screen
 * (owner-requested stable behaviour, 2026-11-25).
 *
 * A FRESH bitmap per post (2026-11-26): the system snapshots the icon when the notification
 * is posted, and reusing one bitmap across rapid posts (frame → NFC scan → frame within
 * milliseconds) let it be captured mid-erase — an empty status-bar slot. Hence a class with
 * a shared [Paint], one instance per notification poster.
 */
internal class GlucoseNotificationIcon(private val unit: () -> GlucoseUnit) {
    private var paint: Paint? = null

    /** The digit icon for a notification's small-icon slot: "12,5" → "12,5"; "8,0" → "8". */
    fun icon(estimateMgDl: Double): Icon = bitmapFor(shortText(estimateMgDl))

    /** Same, for an already-shortened text (the alarm notification reuses the value text). */
    fun icon(text: String): Icon = bitmapFor(text)

    private fun shortText(estimateMgDl: Double): String {
        val text = GlucoseFormat.value(estimateMgDl, unit())
        return if (unit() == GlucoseUnit.MMOL_L && text.length > 3 && text.endsWith("0")) {
            text.dropLast(2)
        } else {
            text
        }
    }

    private fun bitmapFor(valueText: String): Icon {
        val size = 48
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val p = paint ?: Paint().apply {
            textAlign = Paint.Align.CENTER
            isAntiAlias = true
            color = Color.WHITE
            typeface = Typeface.DEFAULT_BOLD
        }.also { paint = it }
        p.textSize = size * 0.8f
        val bounds = android.graphics.Rect()
        p.getTextBounds(valueText, 0, valueText.length, bounds)
        val scale = maxOf(bounds.width(), bounds.height()).coerceAtLeast(1)
        p.textSize = 1.01f * (size * 0.8f) * size / scale
        val y = size / 2f - (p.descent() + p.ascent()) / 2f
        canvas.drawText(valueText, 0, valueText.length, size / 2f, y, p)
        return Icon.createWithBitmap(bitmap)
    }
}

/** Notification texts shared by the value notification and the alarms ([DRY]). */
internal object GlucoseTexts {
    /** "ммоль/л" or "мг/дл" — every displayed value follows the app unit (owner rule 2026-11-25). */
    fun unitSuffix(context: android.content.Context, unit: GlucoseUnit): String = context.getString(
        when (unit) {
            GlucoseUnit.MMOL_L -> R.string.ble_unit_mmol
            GlucoseUnit.MG_DL -> R.string.ble_unit_mgdl
        },
    )

    fun trendGlyph(t: TrendDirection): String = TrendDirection.arrowGlyph(t)
}
