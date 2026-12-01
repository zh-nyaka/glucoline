package org.universalcgm.features.health

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.universalcgm.core.model.BasalDrift
import org.universalcgm.core.model.DawnPhenomenon
import org.universalcgm.core.model.GlucoseConversion
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * «Базал по обычным дням» (owner request 2026-12-01): the [BasalDrift] verdict per
 * time-of-day block and the dose suggestion, above the planned basal test.
 */
@Composable
internal fun BasalDriftCard(
    result: BasalDrift.Result,
    suggestion: BasalDrift.Suggestion,
    dawn: DawnPhenomenon.Result,
    english: Boolean,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(if (english) "Basal from ordinary days" else "Базал по обычным дням", style = MaterialTheme.typography.titleSmall)
            Text(
                (if (english) "Stretches with no food, bolus or workout since " else "Отрезки без еды, болюса и тренировок с ") +
                    DateTimeFormatter.ofPattern("d MMM", if (english) Locale.ENGLISH else Locale("ru"))
                        .format(result.usedFrom.atZone(ZoneId.systemDefault())),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            result.blocks.forEach { b ->
                Row {
                    Text(b.segment.label, Modifier.width(56.dp), style = MaterialTheme.typography.bodyMedium)
                    Text(blockText(b, english), style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (result.unloggedPieces > 0) {
                Text(
                    if (english) "${result.unloggedPieces} quiet stretches skipped: nothing recorded within a day before them — a meal or dose may be missing."
                    else "Не учтено тихих отрезков: ${result.unloggedPieces} — за сутки до них нет ни одной записи, возможно, еда или укол не записаны.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(suggestionText(suggestion, english), style = MaterialTheme.typography.bodyLarge)
            if (dawn.present) {
                val rise = mmol(dawn.medianRiseMgDl ?: 0.0, english)
                Text(
                    if (english) "Dawn: +$rise mmol/L from 3 to 8 am — more long basal for it would mean night lows."
                    else "Рассвет: +$rise ммоль/л с 3 до 8 утра — добавка длинного базала ради него даст ночные гипо.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Text(
                if (english) "An estimate from your records, not medical advice." else "Оценка по вашим записям, не медицинская рекомендация.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun blockText(b: BasalDrift.Block, english: Boolean): String {
    val days = if (english) "${b.days} d" else "${b.days} дн."
    val slope = b.medianSlopeMgDlPerHour?.let {
        val sign = if (it >= 0) "+" else "−"
        "$sign${mmol(kotlin.math.abs(it), english)} ${if (english) "mmol/L/h" else "ммоль/л/ч"} · $days · "
    }.orEmpty()
    return slope + when (b.verdict) {
        BasalDrift.Verdict.OK -> if (english) "fine" else "в норме"
        BasalDrift.Verdict.TOO_WEAK -> if (english) "too little basal" else "базала мало"
        BasalDrift.Verdict.TOO_STRONG ->
            if (b.lowDays >= BasalDrift.MIN_LOW_DAYS) {
                if (english) "too much basal (lows on ${b.lowDays} days)" else "базала много (гипо в ${b.lowDays} дн.)"
            } else {
                if (english) "too much basal" else "базала много"
            }
        BasalDrift.Verdict.MIXED -> if (english) "inconsistent" else "разнобой"
        BasalDrift.Verdict.NOT_ENOUGH_DATA ->
            if (english) "not enough data (${b.days} of ${BasalDrift.MIN_DAYS} d)"
            else "мало данных (${b.days} из ${BasalDrift.MIN_DAYS} дн.)"
    }
}

private fun suggestionText(s: BasalDrift.Suggestion, english: Boolean): String = when (s) {
    is BasalDrift.Suggestion.Change -> {
        val delta = units(kotlin.math.abs(s.deltaUnits), english)
        val now = units(s.currentDailyUnits, english)
        if (s.deltaUnits > 0) {
            if (english) "Looks like too little basal: try +$delta U a day (now ≈$now U). Judge the new dose after 2–3 days."
            else "Похоже, базала не хватает: попробуйте +$delta ЕД в сутки (сейчас ≈$now ЕД). Новую дозу оценивайте через 2–3 дня."
        } else {
            if (english) "Looks like too much basal: try −$delta U a day (now ≈$now U). Judge the new dose after 2–3 days."
            else "Похоже, базала многовато: попробуйте −$delta ЕД в сутки (сейчас ≈$now ЕД). Новую дозу оценивайте через 2–3 дня."
        }
    }
    is BasalDrift.Suggestion.Direction ->
        if (s.increase) {
            if (english) "Looks like too little basal: +5–10 %. (Record basal doses and an ISF for an exact number.)"
            else "Похоже, базала не хватает: +5–10 %. (Для точного числа нужны записанные дозы базала и ФЧИ.)"
        } else {
            if (english) "Looks like too much basal: −5–10 %. (Record basal doses and an ISF for an exact number.)"
            else "Похоже, базала многовато: −5–10 %. (Для точного числа нужны записанные дозы базала и ФЧИ.)"
        }
    BasalDrift.Suggestion.Uneven ->
        if (english) "Too much basal at one time of day and too little at another — the dose alone can't fix it. Discuss the injection time, a split dose or another insulin with your doctor."
        else "В одно время суток базала много, в другое мало — одной дозой это не исправить. Обсудите с врачом время укола, деление дозы или другой инсулин."
    BasalDrift.Suggestion.Fine ->
        if (english) "The basal looks right where there was enough data." else "Базальная доза в порядке там, где хватило данных."
    BasalDrift.Suggestion.NotEnoughData ->
        if (english) "Not enough quiet stretches yet. Keep logging food and injections — the analysis runs by itself."
        else "Пока мало тихих отрезков. Записывайте еду и уколы — анализ идёт сам."
}

private fun mmol(mgDl: Double, english: Boolean): String =
    String.format(if (english) Locale.ENGLISH else Locale("ru"), "%.1f", GlucoseConversion.mgDlToMmol(mgDl))

private fun units(u: Double, english: Boolean): String =
    if (u % 1.0 == 0.0) u.toInt().toString()
    else String.format(if (english) Locale.ENGLISH else Locale("ru"), "%.1f", u)
