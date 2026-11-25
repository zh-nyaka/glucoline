package org.universalcgm.core.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.universalcgm.core.model.MeasurementSource

enum class StatusKind { OK, INFO, WARNING, ERROR, UNAVAILABLE }

/**
 * A status card whose state is conveyed by icon + text label, never by colour alone.
 * There is deliberately no "connected" kind.
 */
@Composable
fun StatusCard(
    title: String,
    kind: StatusKind,
    message: String,
    modifier: Modifier = Modifier,
    actions: @Composable () -> Unit = {},
) {
    val label = stringResource(
        when (kind) {
            StatusKind.OK -> R.string.status_ok
            StatusKind.INFO -> R.string.status_info
            StatusKind.WARNING -> R.string.status_warning
            StatusKind.ERROR -> R.string.status_error
            StatusKind.UNAVAILABLE -> R.string.status_unavailable
        },
    )
    val icon = when (kind) {
        StatusKind.OK -> Icons.Filled.CheckCircle
        StatusKind.INFO -> Icons.Filled.Info
        StatusKind.WARNING, StatusKind.ERROR -> Icons.Filled.Warning
        StatusKind.UNAVAILABLE -> Icons.Filled.Close
    }
    val container = when (kind) {
        StatusKind.ERROR -> MaterialTheme.colorScheme.errorContainer
        StatusKind.WARNING -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    Card(modifier = modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = container)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(label, style = MaterialTheme.typography.labelLarge)
            }
            Text(message, style = MaterialTheme.typography.bodyMedium)
            actions()
        }
    }
}

/** Legend glyph matching how [source] is drawn in charts: diamond / dashed / solid line. */
@Composable
fun SourceGlyph(source: MeasurementSource, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(width = 24.dp, height = 14.dp)) { drawSourceGlyph(source, color) }
}

fun DrawScope.drawSourceGlyph(source: MeasurementSource, color: Color) {
    val cy = size.height / 2
    when (source) {
        MeasurementSource.MANUAL_METER -> drawDiamond(Offset(size.width / 2, cy), size.height / 2, color)
        MeasurementSource.DEMO -> drawLine(
            color, Offset(0f, cy), Offset(size.width, cy), strokeWidth = 3.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())),
        )
        MeasurementSource.CGM -> drawLine(color, Offset(0f, cy), Offset(size.width, cy), strokeWidth = 3.dp.toPx())
    }
}

fun DrawScope.drawDiamond(center: Offset, radius: Float, color: Color) {
    val p = Path().apply {
        moveTo(center.x, center.y - radius)
        lineTo(center.x + radius, center.y)
        lineTo(center.x, center.y + radius)
        lineTo(center.x - radius, center.y)
        close()
    }
    drawPath(p, color)
}

@Composable
fun seriesColor(source: MeasurementSource): Color = when (source) {
    MeasurementSource.MANUAL_METER -> SeriesColors.manual()
    MeasurementSource.DEMO -> SeriesColors.demo()
    MeasurementSource.CGM -> SeriesColors.cgm()
}

/** Glyph + text label for a data source; read as one phrase by screen readers. */
@Composable
fun SourceTag(source: MeasurementSource, modifier: Modifier = Modifier, long: Boolean = false) {
    val text = sourceLabel(source, long)
    Row(
        modifier.clearAndSetSemantics { contentDescription = text },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SourceGlyph(source, seriesColor(source))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
fun DisclaimerCard(modifier: Modifier = Modifier) {
    StatusCard(
        title = stringResource(R.string.disclaimer_title),
        kind = StatusKind.WARNING,
        message = stringResource(R.string.disclaimer_body),
        modifier = modifier,
    )
}

@Composable
fun NoLiveDataBanner(modifier: Modifier = Modifier) {
    StatusCard(
        title = stringResource(R.string.no_live_data),
        kind = StatusKind.UNAVAILABLE,
        message = stringResource(R.string.no_live_data_detail),
        modifier = modifier,
    )
}
