package org.universalcgm.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.QualityStatus
import java.text.DecimalFormatSymbols
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

object GlucoseFormat {
    /** Locale-aware number ("5,6" in ru). No unit suffix. */
    fun value(mgDl: Double, unit: GlucoseUnit, locale: Locale = Locale.getDefault()): String {
        val sep = DecimalFormatSymbols.getInstance(locale).decimalSeparator
        return unit.displayValue(mgDl).toPlainString().replace('.', sep)
    }

    /** Value converted to [unit] and formatted for an editable text field. */
    fun editable(mgDl: Double, unit: GlucoseUnit, locale: Locale = Locale.getDefault()): String = value(mgDl, unit, locale)
}

object TimeFormat {
    fun dateTime(at: Instant, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withLocale(locale).format(at.atZone(zone))

    fun date(at: Instant, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(at.atZone(zone))

    fun time(at: Instant, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).format(at.atZone(zone))
}

/** Age bucket, separated from string lookup so it can be unit-tested. */
sealed interface Age {
    data object JustNow : Age
    data class Minutes(val minutes: Long) : Age
    data class HoursMinutes(val hours: Long, val minutes: Long) : Age
    data class Days(val days: Long) : Age
    data object Future : Age

    companion object {
        fun of(at: Instant, now: Instant): Age {
            val d = Duration.between(at, now)
            return when {
                d.isNegative && d.abs() > Duration.ofMinutes(1) -> Future
                d < Duration.ofMinutes(1) -> JustNow
                d < Duration.ofHours(1) -> Minutes(d.toMinutes())
                d < Duration.ofDays(1) -> HoursMinutes(d.toHours(), d.toMinutes() % 60)
                else -> Days(d.toDays())
            }
        }
    }
}

@Composable
fun ageText(at: Instant, now: Instant): String = when (val a = Age.of(at, now)) {
    Age.JustNow -> stringResource(R.string.age_just_now)
    is Age.Minutes -> stringResource(R.string.age_minutes, a.minutes.toInt())
    is Age.HoursMinutes -> stringResource(R.string.age_hours_minutes, a.hours.toInt(), a.minutes.toInt())
    is Age.Days -> stringResource(R.string.age_days, a.days.toInt())
    Age.Future -> stringResource(R.string.age_future)
}

@Composable
fun unitLabel(unit: GlucoseUnit): String = stringResource(
    when (unit) {
        GlucoseUnit.MMOL_L -> R.string.unit_mmol_l
        GlucoseUnit.MG_DL -> R.string.unit_mg_dl
    },
)

@Composable
fun sourceLabel(source: MeasurementSource, long: Boolean = false): String = stringResource(
    when (source) {
        MeasurementSource.MANUAL_METER -> if (long) R.string.source_manual_long else R.string.source_manual
        MeasurementSource.DEMO -> if (long) R.string.source_demo_long else R.string.source_demo
        MeasurementSource.CGM -> if (long) R.string.source_cgm_long else R.string.source_cgm
    },
)

@Composable
fun qualityLabel(quality: QualityStatus): String = stringResource(
    when (quality) {
        QualityStatus.VERIFIED -> R.string.quality_verified
        QualityStatus.UNVERIFIED -> R.string.quality_unverified
        QualityStatus.UNCALIBRATED -> R.string.quality_uncalibrated
        QualityStatus.FACTORY -> R.string.quality_factory
        QualityStatus.STALE -> R.string.quality_stale
        QualityStatus.INVALID -> R.string.quality_invalid
    },
)
