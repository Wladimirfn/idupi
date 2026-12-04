package com.idupi.app.ui.iducar

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.roundToInt

/** Fraction for the gauge arc; null/NaN and a non-positive max are empty. */
internal fun gaugeFraction(value: Float?, maxValue: Float): Float {
    if (value == null || value.isNaN() || maxValue <= 0f) return 0f
    return (value / maxValue).coerceIn(0f, 1f)
}

/**
 * A3 gauge: an arc dial when tall, a compact one-row ring below 130 dp. The
 * fraction animates inside the draw lambda, so a new reading does not
 * recompose the layout.
 */
@Composable
internal fun IduCarGauge(
    value: Float?,
    maxValue: Float,
    label: String,
    unit: String,
    palette: CockpitPalette,
    modifier: Modifier = Modifier,
    tag: String? = null,
    hint: String? = null,
    accent: Color = palette.accent,
) {
    val fraction = gaugeFraction(value, maxValue)
    val animated = remember { Animatable(0f) }
    LaunchedEffect(fraction) {
        animated.animateTo(fraction, animationSpec = tween(durationMillis = 260))
    }
    val display = if (value == null || value.isNaN()) {
        "—"
    } else {
        formatGaugeValue(value, unit)
    }

    BoxWithConstraints(modifier = modifier) {
        val compact = maxHeight < 130.dp
        if (compact) {
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                GaugeRing(
                    animated = animated,
                    accent = accent,
                    track = palette.border,
                    modifier = Modifier.size(44.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(0.dp),
                ) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = display,
                            color = palette.textPrimary,
                            fontSize = IduCarTokens.valueSize(unit),
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                        Text(
                            text = " $unit",
                            color = palette.textSecondary,
                            fontSize = IduCarTokens.labelSize,
                            maxLines = 1,
                        )
                        if (tag != null) {
                            Text(
                                text = "  $tag",
                                color = accent,
                                fontSize = IduCarTokens.labelSize,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                    }
                    if (hint != null) {
                        Text(
                            text = hint,
                            color = palette.textSecondary,
                            fontSize = IduCarTokens.labelSize,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        Text(
                            text = label,
                            color = palette.textSecondary,
                            fontSize = IduCarTokens.labelSize,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    GaugeArc(
                        animated = animated,
                        accent = accent,
                        track = palette.border,
                        modifier = Modifier.fillMaxSize(),
                    )
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = display,
                            color = palette.textPrimary,
                            fontSize = IduCarTokens.valueSize(unit),
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                        Text(
                            text = unit,
                            color = palette.textSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                        )
                    }
                }
                Text(
                    text = hint ?: tag ?: label,
                    color = palette.textSecondary,
                    fontSize = IduCarTokens.labelSize,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun GaugeRing(
    animated: Animatable<Float, *>,
    accent: Color,
    track: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val stroke = IduCarTokens.gaugeStroke.toPx() * 0.8f
        val inset = stroke / 2f
        val arcSize = Size(size.width - stroke, size.height - stroke)
        val topLeft = Offset(inset, inset)
        drawArc(
            color = track,
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = stroke),
        )
        drawArc(
            color = accent,
            startAngle = -90f,
            sweepAngle = 360f * animated.value,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
    }
}

@Composable
private fun GaugeArc(
    animated: Animatable<Float, *>,
    accent: Color,
    track: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val stroke = IduCarTokens.gaugeStroke.toPx()
        val inset = stroke / 2f
        val arcSize = Size(size.width - stroke, size.height - stroke)
        val topLeft = Offset(inset, inset)
        val start = 140f
        val sweep = 260f
        drawArc(
            color = track,
            startAngle = start,
            sweepAngle = sweep,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
        drawArc(
            color = accent,
            startAngle = start,
            sweepAngle = sweep * animated.value,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
    }
}

private fun formatGaugeValue(value: Float, unit: String): String = when (unit) {
    "V" -> String.format(Locale.US, "%.1f", value)
    else -> value.roundToInt().toString()
}
