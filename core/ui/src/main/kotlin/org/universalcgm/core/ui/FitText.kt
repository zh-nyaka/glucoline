package org.universalcgm.core.ui

import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/**
 * A single-line label that SHRINKS its font a notch instead of clipping when the slot is
 * a little too narrow (owner report 2026-11-30: «надписи чуть-чуть не влезают» —
 * bottom-nav items, page tabs). [TextAutoSize.StepBased] picks the largest size between
 * [minFontSize] and [maxFontSize] that still fits the line.
 *
 * The ambient style and color of the M3 slot are preserved: inside
 * [androidx.compose.material3.NavigationBarItem]'s label the text stays labelMedium with
 * the item's animated color, inside a [androidx.compose.material3.Tab] it keeps the
 * provided style — only the size steps down when the label would not fit.
 */
@Composable
fun FitText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    minFontSize: TextUnit = 10.sp,
    maxFontSize: TextUnit = if (style.fontSize.isSp) style.fontSize else 14.sp,
) {
    BasicText(
        text = text,
        modifier = modifier,
        style = style.copy(color = style.color.takeOrElse { LocalContentColor.current }),
        maxLines = 1,
        softWrap = false,
        autoSize = TextAutoSize.StepBased(
            minFontSize = minFontSize,
            maxFontSize = maxFontSize,
        ),
    )
}
