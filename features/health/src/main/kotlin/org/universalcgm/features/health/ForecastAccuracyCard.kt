package org.universalcgm.features.health

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.universalcgm.core.model.CarbKind
import org.universalcgm.core.model.ForecastLearning
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.InsulinCatalog
import org.universalcgm.core.model.displayLabel
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.ui.unitLabel
import kotlin.math.abs

/**
 * «Точность прогноза» (owner request 2026-12-01: «чтоб он точность своих прогнозов
 * корректировал»): how far the forecast missed on the owner's own days, what it corrected
 * by itself, and what it noticed but leaves to the owner (anything towards more insulin).
 */
@Composable
internal fun ForecastAccuracyCard(result: ForecastLearning.Result?, unit: GlucoseUnit, english: Boolean) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(if (english) "Forecast accuracy" else "Точность прогноза", style = MaterialTheme.typography.titleSmall)
            val windows = result?.before?.maxOfOrNull { it.windows } ?: 0
            if (result == null || windows < ForecastLearning.MIN_SAMPLES) {
                Note(
                    if (english) "Not enough data yet: the forecast is checked on stretches with no new food or shots for 2 h."
                    else "Пока мало данных: прогноз проверяется на отрезках, где 2 ч не было новой еды и уколов.",
                )
                return@Column
            }
            val u = unitLabel(unit)
            fun err(mgDl: Double) = "±" + GlucoseFormat.value(mgDl, unit)
            val line = result.before.joinToString(", ") { a ->
                (if (english) "${a.horizonMin / 60} h " else "на ${a.horizonMin / 60} ч ") + err(a.maeMgDl)
            }
            Text(
                (if (english) "Over $windows checks in ${ForecastLearning.LOOK_BACK_DAYS} days, it missed by " else "За ${ForecastLearning.LOOK_BACK_DAYS} дн. ($windows проверок) промах в среднем ") + "$line $u",
                style = MaterialTheme.typography.bodyMedium,
            )
            val f = result.factors
            if (!f.isIdentity) {
                val after = result.after.joinToString(", ") { err(it.maeMgDl) }
                Text(
                    (if (english) "Self-corrected: " else "Поправил сам: ") + describe(f, english) +
                        (if (english) " → misses $after $u." else " → промах $after $u."),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            // Owner request 2026-12-01: how insulin and carbs act for THIS body, in time.
            Text(timingLine(f, english), style = MaterialTheme.typography.bodySmall)
            val noticed = noticedOnly(result, english)
            if (noticed.isNotEmpty()) {
                Note(
                    (if (english) "Noticed, not applied (it would mean more insulin): " else "Замечено, но не применено (это значило бы больше инсулина): ") +
                        noticed + (if (english) ". Check the records — mistyped doses, unrecorded food — and the ISF / carb ratio."
                        else ". Проверьте записи — опечатки в дозах, незаписанную еду — и ФЧИ / УК."),
                    MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

/**
 * «Время действия по вашим данным: Фиасп — пик ~45 мин, до ~4 ч 40 мин (справочно 65 мин /
 * 6 ч 10 мин) · быстрые — пик ~25 мин (справочно 30)»; or that it is still the reference.
 */
private fun timingLine(f: ForecastLearning.Factors, english: Boolean): String {
    val parts = buildList {
        f.insulinSpeed.filterValues { it != 1.0 }.keys.sorted().forEach { id ->
            val base = InsulinCatalog.byId(id) ?: return@forEach
            val p = f.profile(base)
            val name = InsulinCatalog.displayName(id, english).substringBefore(" (")
            add(
                "$name — " + (if (english) "peak ~" else "пик ~") + "${p.delayMinutes + p.peakMinutes} " + (if (english) "min" else "мин") +
                    (if (english) ", lasts ~" else ", действует ~") + duration(p.delayMinutes + p.durationMinutes, english) +
                    (if (english) " (reference " else " (справочно ") + "${base.delayMinutes + base.peakMinutes} / " +
                    duration(base.delayMinutes + base.durationMinutes, english) + ")",
            )
        }
        CarbKind.entries.filter { (f.carbSpeed[it] ?: 1.0) != 1.0 }.forEach { k ->
            add(
                "${k.displayLabel(english)} " + (if (english) "carbs — peak ~" else "углеводы — пик ~") + "${f.carbPeakMinutes(k)} " +
                    (if (english) "min (reference ${k.peakMinutes})" else "мин (справочно ${k.peakMinutes})"),
            )
        }
    }
    return if (parts.isEmpty()) {
        if (english) "Action timing: still the reference curves — it changes once ${ForecastLearning.MIN_TIMING_WINDOWS}+ suitable stretches per insulin / carb speed show a clearly better fit."
        else "Время действия: пока справочное — изменится, когда на каждый инсулин и вид углеводов наберётся ${ForecastLearning.MIN_TIMING_WINDOWS}+ подходящих отрезков и прогноз с другим временем станет заметно точнее."
    } else {
        (if (english) "Action timing from your data: " else "Время действия по вашим данным: ") + parts.joinToString(" · ")
    }
}

private fun describe(f: ForecastLearning.Factors, english: Boolean): String = buildList {
    if (f.insulin != 1.0) add((if (english) "insulin ×" else "инсулин ×") + "%.2f".format(f.insulin))
    CarbKind.entries.forEach { k ->
        f.carb(k).takeIf { it != 1.0 }?.let { add("${k.displayLabel(english)} ${if (english) "carbs" else "углеводы"} ×" + "%.2f".format(it)) }
    }
}.joinToString(", ")

/** Observed effects the safety rule kept out: insulin weaker, carbs stronger. */
private fun noticedOnly(r: ForecastLearning.Result, english: Boolean): String = buildList {
    if (r.observed.insulin < r.factors.insulin && abs(r.observed.insulin - 1) >= ForecastLearning.DEADBAND) {
        add((if (english) "insulin works weaker, ×" else "инсулин действует слабее, ×") + "%.2f".format(r.observed.insulin))
    }
    CarbKind.entries.forEach { k ->
        val o = r.observed.carb(k)
        if (o > r.factors.carb(k)) add("${k.displayLabel(english)} ${if (english) "carbs rise more, ×" else "углеводы поднимают сильнее, ×"}" + "%.2f".format(o))
    }
}.joinToString("; ")
