package com.idupi.app.ui.iducar

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.pow

/**
 * Small design-token layer for the A3 car home and gauges. It extends the
 * existing [CockpitPalette] instead of restyling the app: radii, type sizes and
 * a WCAG contrast helper used to keep text readable over the stage.
 */
internal object IduCarTokens {

    val cardRadius = 22.dp
    val chipRadius = 12.dp
    val stageRadius = 22.dp
    val gaugeStroke = 7.dp

    val valueSize = 28.sp
    val labelSize = 11.sp

    /** WCAG AA for normal-size text. */
    const val MIN_TEXT_CONTRAST = 4.5f

    fun luminance(color: Color): Float {
        fun channel(value: Float): Float = if (value <= 0.03928f) {
            value / 12.92f
        } else {
            ((value + 0.055f) / 1.055f).pow(2.4f)
        }
        return 0.2126f * channel(color.red) +
            0.7152f * channel(color.green) +
            0.0722f * channel(color.blue)
    }

    /** WCAG contrast ratio, 1.0 (same color) to 21.0 (black on white). */
    fun contrast(foreground: Color, background: Color): Float {
        val first = luminance(foreground)
        val second = luminance(background)
        val lighter = maxOf(first, second)
        val darker = minOf(first, second)
        return (lighter + 0.05f) / (darker + 0.05f)
    }

    /** Keeps [preferred] when it passes AA, otherwise picks white or black. */
    fun readableText(preferred: Color, background: Color): Color {
        if (contrast(preferred, background) >= MIN_TEXT_CONTRAST) return preferred
        return if (contrast(Color.White, background) >= contrast(Color.Black, background)) {
            Color.White
        } else {
            Color.Black
        }
    }
}
