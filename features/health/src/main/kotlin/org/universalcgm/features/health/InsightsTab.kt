package org.universalcgm.features.health

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.universalcgm.core.model.GlucoseConversion
import org.universalcgm.core.model.GlucoseInsights
import kotlin.math.roundToInt

/**
 * «Советы» (owner request 2026-12-02: «вкладку советы — с анализом графика и
 * рекомендациями»): the two-week summary against the consensus targets, the 24-h profile
 * and the patterns found in the records, most important first.
 */
@Composable
internal fun InsightsTab(viewModel: HealthViewModel, english: Boolean) {
    LaunchedEffect(english) { viewModel.setEnglish(english) }
    val report by viewModel.insights.collectAsStateWithLifecycle()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val r = report
        if (r == null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(24.dp))
                Text(if (english) "Analysing the last two weeks…" else "Анализирую последние две недели…", style = MaterialTheme.typography.bodyMedium)
            }
            return@Column
        }
        r.overview?.let { OverviewCard(it, english) }
        if (r.profile.size >= 12) ProfileCard(r.profile, english)
        r.insights.forEach { InsightCard(it, english) }
        Text(
            if (english) "Observations from your own records — not a prescription. Change doses together with your doctor."
            else "Это наблюдения по вашим записям, а не назначение. Дозы меняйте вместе с врачом.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private val VeryLow = Color(0xFFB3261E)
private val Low = Color(0xFFE46962)
private val InRange = Color(0xFF2E9E6B)
private val High = Color(0xFFF2B33D)
private val VeryHigh = Color(0xFFE07B00)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OverviewCard(o: GlucoseInsights.Overview, english: Boolean) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                if (english) "Last ${o.days} days" else "За последние ${o.days} дн.",
                style = MaterialTheme.typography.titleSmall,
            )
            Row(verticalAlignment = Alignment.Bottom) {
                Text("${o.inRangePercent.roundToInt()} %", style = MaterialTheme.typography.displaySmall, color = if (o.inRangePercent >= GlucoseInsights.TIR_TARGET) InRange else MaterialTheme.colorScheme.onSurface)
                Text(
                    if (english) "  in range 3.9–10 (target > 70 %)" else "  в диапазоне 3,9–10 (цель > 70 %)",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
            }
            // The consensus stacked bar: very low · low · in range · high · very high.
            val parts = listOf(
                o.veryLowPercent to VeryLow, o.lowPercent to Low, o.inRangePercent to InRange,
                o.highPercent to High, o.veryHighPercent to VeryHigh,
            )
            Row(Modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(7.dp))) {
                parts.filter { it.first > 0.05 }.forEach { (p, c) ->
                    Box(Modifier.weight(p.toFloat()).fillMaxHeight().background(c))
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Legend(VeryLow, (if (english) "< 3.0: " else "< 3,0: ") + pct(o.veryLowPercent))
                Legend(Low, (if (english) "3.0–3.9: " else "3,0–3,9: ") + pct(o.lowPercent))
                Legend(High, "10–13,9: ".let { if (english) "10–13.9: " else it } + pct(o.highPercent))
                Legend(VeryHigh, (if (english) "> 13.9: " else "> 13,9: ") + pct(o.veryHighPercent))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Stat(if (english) "Mean" else "Средняя", mmol(o.meanMgDl, english))
                Stat(if (english) "HbA1c est." else "HbA1c ≈", num(o.gmiPercent, english) + " %")
                Stat(if (english) "Variability" else "Вариабельность", "${o.cvPercent.roundToInt()} %", warn = o.cvPercent > GlucoseInsights.CV_TARGET)
                Stat(if (english) "Sensor on" else "Сенсор работал", "${o.coveragePercent} %")
            }
        }
    }
}

@Composable
private fun Legend(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(RoundedCornerShape(2.dp)).background(color))
        Text(" $text", style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun Stat(label: String, value: String, warn: Boolean = false) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleMedium, color = if (warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
    }
}

/**
 * The 24-h profile (AGP): every reading of the period by clock hour — the median line, the
 * middle half (25–75 %) and most days (10–90 %) as bands over the 3.9–10 target band.
 */
@Composable
private fun ProfileCard(profile: List<GlucoseInsights.HourStat>, english: Boolean) {
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val line = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (english) "Typical day" else "Типичный день", style = MaterialTheme.typography.titleSmall)
            Text(
                if (english) "Median line; the dark band is half of your days, the light one most of them."
                else "Линия — медиана; тёмная полоса — половина ваших дней, светлая — почти все.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Canvas(Modifier.fillMaxWidth().height(200.dp)) {
                val left = 28.dp.toPx()
                val bottom = 18.dp.toPx()
                val w = size.width - left
                val h = size.height - bottom
                val top = maxOf(14.0, (profile.maxOf { it.p90 } / GlucoseConversion.MG_DL_PER_MMOL_L) + 1).roundToInt().toDouble()
                fun x(hour: Double) = left + (hour / 24.0 * w).toFloat()
                fun y(mgDl: Double) = (h - (mgDl / GlucoseConversion.MG_DL_PER_MMOL_L - 2.0) / (top - 2.0) * h).toFloat().coerceIn(0f, h)
                // Target band.
                drawRect(InRange.copy(alpha = 0.12f), Offset(left, y(180.0)), Size(w, y(70.0) - y(180.0)))
                listOf(3.9, 10.0).forEach { v ->
                    val yy = y(v * GlucoseConversion.MG_DL_PER_MMOL_L)
                    drawLine(InRange.copy(alpha = 0.5f), Offset(left, yy), Offset(size.width, yy), 1.dp.toPx())
                }
                // Hour grid and labels.
                listOf(0, 6, 12, 18, 24).forEach { hr ->
                    drawLine(grid, Offset(x(hr.toDouble()), 0f), Offset(x(hr.toDouble()), h), 1f)
                    val t = measurer.measure("%02d".format(hr % 24), labelStyle)
                    drawText(t, topLeft = Offset((x(hr.toDouble()) - t.size.width / 2).coerceIn(left, size.width - t.size.width), h + 2.dp.toPx()))
                }
                listOf(4, 10, top.toInt()).distinct().forEach { v ->
                    val t = measurer.measure(v.toString(), labelStyle)
                    drawText(t, topLeft = Offset(0f, y(v * GlucoseConversion.MG_DL_PER_MMOL_L) - t.size.height / 2))
                }
                // Points at the middle of each hour.
                val pts = profile.map { it.hour + 0.5 to it }
                fun band(lo: (GlucoseInsights.HourStat) -> Double, hi: (GlucoseInsights.HourStat) -> Double, color: Color) {
                    val p = Path()
                    pts.forEachIndexed { i, (hr, s) -> if (i == 0) p.moveTo(x(hr), y(hi(s))) else p.lineTo(x(hr), y(hi(s))) }
                    pts.reversed().forEach { (hr, s) -> p.lineTo(x(hr), y(lo(s))) }
                    p.close()
                    drawPath(p, color)
                }
                band({ it.p10 }, { it.p90 }, line.copy(alpha = 0.15f))
                band({ it.p25 }, { it.p75 }, line.copy(alpha = 0.32f))
                val median = Path()
                pts.forEachIndexed { i, (hr, s) -> if (i == 0) median.moveTo(x(hr), y(s.median)) else median.lineTo(x(hr), y(s.median)) }
                drawPath(median, line, style = Stroke(width = 2.5.dp.toPx()))
            }
        }
    }
}

@Composable
private fun InsightCard(i: GlucoseInsights.Insight, english: Boolean) {
    val color = when (i.level) {
        GlucoseInsights.Level.ALERT -> VeryLow
        GlucoseInsights.Level.WARN -> VeryHigh
        GlucoseInsights.Level.INFO -> MaterialTheme.colorScheme.primary
        GlucoseInsights.Level.GOOD -> InRange
    }
    Card(Modifier.fillMaxWidth()) {
        // The level's color as a stripe on the left, as tall as the text.
        Row(Modifier.height(androidx.compose.foundation.layout.IntrinsicSize.Min)) {
            Box(Modifier.width(6.dp).fillMaxHeight().background(color))
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(i.title, style = MaterialTheme.typography.titleSmall, color = color)
                Text(i.text, style = MaterialTheme.typography.bodyMedium)
                i.action?.let {
                    Text(
                        (if (english) "What to try: " else "Что попробовать: ") + it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private fun pct(v: Double) = if (v < 10) String.format(java.util.Locale.ROOT, "%.1f", v).replace('.', ',') + " %" else "${v.roundToInt()} %"
private fun num(v: Double, english: Boolean) = String.format(java.util.Locale.ROOT, "%.1f", v).let { if (english) it else it.replace('.', ',') }
private fun mmol(mgDl: Double, english: Boolean) = num(GlucoseConversion.mgDlToMmol(mgDl), english) + if (english) " mmol/L" else " ммоль/л"
