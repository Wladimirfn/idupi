package com.idupi.app.data.phone.bubble

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import androidx.core.graphics.ColorUtils

/** A visible meniscus, clipped to the glass rather than painted behind the mark. */
internal class BubbleLiquidFill(
    private val glass: Int,
    accent: Int,
    private val rim: Int,
    private val rimWidth: Float,
) : Drawable() {
    private val backTint = ColorUtils.setAlphaComponent(accent, 92)
    private val surfaceTint = ColorUtils.setAlphaComponent(accent, 174)
    private val deepTint = ColorUtils.setAlphaComponent(ColorUtils.blendARGB(accent, glass, 0.3f), 235)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clip = Path()
    private val wave = Path()
    private var gradient: LinearGradient? = null
    private var level = 0.5f
    private var opacity = 255

    fun rock(value: Float) {
        level = value.coerceIn(0f, 1f)
        invalidateSelf()
    }

    override fun onBoundsChange(bounds: Rect) {
        val radius = minOf(bounds.width(), bounds.height()) / 2f
        clip.rewind()
        clip.addCircle(bounds.exactCenterX(), bounds.exactCenterY(), radius, Path.Direction.CW)
        gradient = if (radius > 0f) LinearGradient(
            bounds.left.toFloat(), bounds.exactCenterY(), bounds.right.toFloat(), bounds.bottom.toFloat(),
            surfaceTint, deepTint, Shader.TileMode.CLAMP,
        ) else null
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val width = b.width().toFloat()
        val height = b.height().toFloat()
        if (width <= 0f || height <= 0f) return
        val state = canvas.save()
        canvas.clipPath(clip)
        paint.style = Paint.Style.FILL
        paint.color = glass
        paint.alpha = android.graphics.Color.alpha(glass) * opacity / 255
        canvas.drawPath(clip, paint)
        val tilt = (level - 0.5f) * height * 0.2f
        drawWave(canvas, width, b.top + height * 0.48f, -tilt, backTint, null)
        drawWave(canvas, width, b.top + height * 0.55f, tilt, surfaceTint, gradient)
        paint.shader = null
        canvas.restoreToCount(state)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = rimWidth
        paint.color = rim
        paint.alpha = android.graphics.Color.alpha(rim) * opacity / 255
        canvas.drawCircle(b.exactCenterX(), b.exactCenterY(), (minOf(width, height) - rimWidth) / 2f, paint)
    }

    private fun drawWave(canvas: Canvas, width: Float, y: Float, tilt: Float, tint: Int, shader: Shader?) {
        val x = bounds.left.toFloat()
        val bottom = bounds.bottom.toFloat()
        val amplitude = bounds.height() * 0.09f
        wave.rewind()
        wave.moveTo(x, y - tilt)
        wave.cubicTo(
            x + width * 0.28f, y + amplitude - tilt,
            x + width * 0.7f, y - amplitude + tilt,
            x + width, y + tilt,
        )
        wave.lineTo(x + width, bottom)
        wave.lineTo(x, bottom)
        wave.close()
        paint.color = tint
        paint.alpha = if (shader == null) android.graphics.Color.alpha(tint) * opacity / 255 else opacity
        paint.shader = shader
        canvas.drawPath(wave, paint)
    }

    override fun setAlpha(alpha: Int) { opacity = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Deprecated by Android Drawable")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
