package com.idupi.app.data.phone.bubble

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import androidx.core.graphics.ColorUtils
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.tan

/**
 * Subtle, theme-tinted liquid glass orb for the collapsed IDUPI bubble.
 *
 * Renders a crystal glass vessel containing gently moving translucent water:
 * two independent traveling wave layers, a luminous surface-tension meniscus,
 * soft glass-dome specular light, a subtle bottom caustic glow, and delicate
 * rising micro-bubbles — driven by [BubbleLiquidPhysics] with zero per-frame
 * heap allocations in [draw].
 */
internal class BubbleLiquidFill(
    style: BubbleGlassStyle,
    private val rimWidth: Float,
    val physics: BubbleLiquidPhysics = BubbleLiquidPhysics(),
) : Drawable() {

    private val isLight = style.isLight
    private val glassTintBase = ColorUtils.blendARGB(
        if (isLight) style.card else style.bg,
        style.primary,
        if (isLight) 0.14f else 0.18f,
    )
    private val glassBodyColor = ColorUtils.setAlphaComponent(
        glassTintBase,
        if (isLight) 118 else 108,
    )
    private val backWaveColor = ColorUtils.setAlphaComponent(
        ColorUtils.blendARGB(style.secondary, style.primary, 0.55f),
        if (isLight) 54 else 66,
    )
    private val frontSurfaceColor = ColorUtils.setAlphaComponent(
        ColorUtils.blendARGB(style.primary, Color.WHITE, if (isLight) 0.22f else 0.16f),
        if (isLight) 76 else 96,
    )
    private val frontDeepColor = ColorUtils.setAlphaComponent(
        ColorUtils.blendARGB(style.primary, style.secondary, 0.35f),
        if (isLight) 114 else 142,
    )
    private val meniscusColor = ColorUtils.setAlphaComponent(
        ColorUtils.blendARGB(Color.WHITE, style.primary, if (isLight) 0.35f else 0.24f),
        if (isLight) 148 else 166,
    )
    private val causticColor = ColorUtils.setAlphaComponent(
        ColorUtils.blendARGB(Color.WHITE, style.primary, 0.52f),
        if (isLight) 42 else 56,
    )
    private val domeTopColor = ColorUtils.setAlphaComponent(
        Color.WHITE,
        if (isLight) 96 else 68,
    )
    private val microBubbleColor = ColorUtils.setAlphaComponent(
        ColorUtils.blendARGB(Color.WHITE, style.primary, 0.25f),
        if (isLight) 66 else 74,
    )
    private val rimTopColor = ColorUtils.setAlphaComponent(
        if (isLight) ColorUtils.blendARGB(style.border, Color.WHITE, 0.5f) else Color.WHITE,
        if (isLight) 145 else 122,
    )
    private val rimBottomColor = ColorUtils.setAlphaComponent(
        ColorUtils.blendARGB(style.primary, Color.WHITE, 0.35f),
        if (isLight) 84 else 72,
    )

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.FILL }
    private val meniscusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = (rimWidth * 1.15f).coerceAtLeast(1.2f)
    }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
        strokeWidth = rimWidth
    }
    private val microPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
        strokeWidth = (rimWidth * 0.65f).coerceAtLeast(0.8f)
    }

    private val clipPath = Path()
    private val backWavePath = Path()
    private val frontWavePath = Path()
    private val meniscusPath = Path()

    private var frontGradient: LinearGradient? = null
    private var domeGradient: RadialGradient? = null
    private var causticGradient: RadialGradient? = null
    private var rimGradient: LinearGradient? = null

    private var snapshot = physics.snapshot()
    private var opacity = 255

    /** Advances fluid physics by [dtSeconds] and repaints the orb. */
    fun advance(dtSeconds: Float, calmFactor: Float = 1f) {
        snapshot = physics.step(dtSeconds, calmFactor)
        invalidateSelf()
    }

    /** Updates resting fill height (e.g., slightly fuller when alerts wait or agent runs). */
    fun setActivity(hasPendingAlerts: Boolean, working: Boolean) {
        val target = when {
            working -> BubbleLiquidPhysics.ACTIVE_FILL + 0.03f
            hasPendingAlerts -> BubbleLiquidPhysics.ACTIVE_FILL
            else -> BubbleLiquidPhysics.CALM_FILL
        }
        physics.setTargetFill(target)
    }

    /** Gently lowers the inner water as the liquid pours out to form the floating window. */
    fun drainForOpen() {
        physics.setTargetFill(BubbleLiquidPhysics.DRAINED_FILL)
        physics.splash(0.68f)
        snapshot = physics.snapshot()
        invalidateSelf()
    }

    /** Restores the inner water with a soft ripple when the floating window flows back in. */
    fun absorbFromClose(hasPendingAlerts: Boolean, working: Boolean) {
        setActivity(hasPendingAlerts, working)
        physics.splash(0.82f)
        snapshot = physics.snapshot()
        invalidateSelf()
    }

    fun onDragImpulse(dxPx: Float, dyPx: Float, dtSeconds: Float) {
        physics.onDragImpulse(dxPx, dyPx, dtSeconds)
    }

    fun onSnapImpact(edgeDirection: Float) {
        physics.onSnapImpact(edgeDirection)
        snapshot = physics.snapshot()
        invalidateSelf()
    }

    fun splash(strength: Float = 0.6f) {
        physics.splash(strength)
        snapshot = physics.snapshot()
        invalidateSelf()
    }

    override fun onBoundsChange(bounds: Rect) {
        val width = bounds.width().toFloat()
        val height = bounds.height().toFloat()
        val radius = minOf(width, height) / 2f
        val cx = bounds.exactCenterX()
        val cy = bounds.exactCenterY()
        clipPath.rewind()
        if (radius <= 0f) {
            frontGradient = null
            domeGradient = null
            causticGradient = null
            rimGradient = null
            return
        }
        clipPath.addCircle(cx, cy, radius - rimWidth * 0.35f, Path.Direction.CW)
        frontGradient = LinearGradient(
            cx,
            bounds.top + height * 0.34f,
            cx,
            bounds.bottom.toFloat(),
            frontSurfaceColor,
            frontDeepColor,
            Shader.TileMode.CLAMP,
        )
        domeGradient = RadialGradient(
            cx - radius * 0.28f,
            cy - radius * 0.42f,
            radius * 0.92f,
            intArrayOf(domeTopColor, ColorUtils.setAlphaComponent(Color.WHITE, 0)),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
        causticGradient = RadialGradient(
            cx + radius * 0.08f,
            bounds.bottom - radius * 0.26f,
            radius * 0.72f,
            intArrayOf(causticColor, ColorUtils.setAlphaComponent(causticColor, 0)),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
        rimGradient = LinearGradient(
            bounds.left.toFloat(),
            bounds.top.toFloat(),
            bounds.right.toFloat(),
            bounds.bottom.toFloat(),
            rimTopColor,
            rimBottomColor,
            Shader.TileMode.CLAMP,
        )
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val width = b.width().toFloat()
        val height = b.height().toFloat()
        if (width <= 0f || height <= 0f) return
        val radius = minOf(width, height) / 2f
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()

        val saved = canvas.save()
        canvas.clipPath(clipPath)

        // 1. Subtle translucent glass vessel background.
        fillPaint.shader = null
        fillPaint.color = glassBodyColor
        fillPaint.alpha = scaledAlpha(Color.alpha(glassBodyColor))
        canvas.drawCircle(cx, cy, radius, fillPaint)

        // 2. Water geometry from continuous fluid physics.
        val waterBaseY = b.bottom - height * snapshot.fillLevel
        val tiltSlope = tan(snapshot.tiltRadians.toDouble()).toFloat() * width * 0.56f
        val baseAmp = height * (0.042f + snapshot.rippleEnergy * 0.046f)

        // Back wave layer (opposite phase & soft inverted tilt for optical depth).
        buildWavePath(
            path = backWavePath,
            meniscus = null,
            left = b.left.toFloat(),
            width = width,
            bottom = b.bottom.toFloat(),
            baseY = waterBaseY - height * 0.028f,
            tiltSlope = -tiltSlope * 0.52f,
            amplitude = baseAmp * 0.82f,
            phase = snapshot.secondaryPhase,
            harmonicPhase = -snapshot.primaryPhase * 0.7f,
        )
        fillPaint.shader = null
        fillPaint.color = backWaveColor
        fillPaint.alpha = scaledAlpha(Color.alpha(backWaveColor))
        canvas.drawPath(backWavePath, fillPaint)

        // Front water body with soft vertical gradient + exact meniscus line.
        buildWavePath(
            path = frontWavePath,
            meniscus = meniscusPath,
            left = b.left.toFloat(),
            width = width,
            bottom = b.bottom.toFloat(),
            baseY = waterBaseY,
            tiltSlope = tiltSlope,
            amplitude = baseAmp,
            phase = snapshot.primaryPhase,
            harmonicPhase = snapshot.secondaryPhase * 1.15f,
        )
        fillPaint.shader = frontGradient
        fillPaint.alpha = opacity
        canvas.drawPath(frontWavePath, fillPaint)

        // 3. Soft bottom caustic light pooled inside the water.
        causticGradient?.let { shader ->
            fillPaint.shader = shader
            fillPaint.alpha = (opacity * (0.65f + snapshot.rippleEnergy * 0.35f)).toInt().coerceIn(0, 255)
            canvas.drawPath(frontWavePath, fillPaint)
        }

        // 4. Tiny, barely-there rising micro-bubbles clipped inside the water volume.
        drawMicroBubbles(canvas, b, width, height, waterBaseY, tiltSlope)

        // 5. Luminous surface-tension meniscus along the front wave crest.
        meniscusPaint.color = meniscusColor
        meniscusPaint.alpha = scaledAlpha(Color.alpha(meniscusColor))
        canvas.drawPath(meniscusPath, meniscusPaint)

        // 6. Soft top-left glass dome highlight.
        domeGradient?.let { shader ->
            fillPaint.shader = shader
            fillPaint.alpha = opacity
            canvas.drawCircle(cx, cy, radius, fillPaint)
        }
        fillPaint.shader = null
        canvas.restoreToCount(saved)

        // 7. Delicate glass outer rim catching top-left light and bottom theme tint.
        rimPaint.shader = rimGradient
        rimPaint.alpha = opacity
        canvas.drawCircle(cx, cy, (minOf(width, height) - rimWidth) / 2f, rimPaint)
        rimPaint.shader = null
    }

    private fun drawMicroBubbles(
        canvas: Canvas,
        b: Rect,
        width: Float,
        height: Float,
        waterBaseY: Float,
        tiltSlope: Float,
    ) {
        val waterDepth = (b.bottom - waterBaseY).coerceAtLeast(0f)
        if (waterDepth < height * 0.16f) return
        val phase = snapshot.ambientPhase / (2f * PI.toFloat())
        microPaint.color = microBubbleColor
        for (index in 0 until 3) {
            val cycle = (phase + index * 0.37f) % 1f
            val nx = 0.28f + index * 0.22f + sin((snapshot.primaryPhase + index * 2.1f).toDouble()).toFloat() * 0.04f
            val localSurface = waterBaseY + (nx - 0.5f) * tiltSlope
            val travel = (b.bottom - localSurface - height * 0.08f).coerceAtLeast(0f)
            if (travel <= 2f) continue
            val y = b.bottom - height * 0.05f - cycle * travel
            val fade = sin(cycle * PI.toFloat()).coerceIn(0f, 1f)
            val r = width * (0.018f + (index % 2) * 0.009f)
            microPaint.alpha = scaledAlpha((Color.alpha(microBubbleColor) * fade).toInt())
            canvas.drawCircle(b.left + nx * width, y, r, microPaint)
        }
    }

    private fun buildWavePath(
        path: Path,
        meniscus: Path?,
        left: Float,
        width: Float,
        bottom: Float,
        baseY: Float,
        tiltSlope: Float,
        amplitude: Float,
        phase: Float,
        harmonicPhase: Float,
    ) {
        path.rewind()
        meniscus?.rewind()
        val segments = WAVE_SEGMENTS
        var prevX = left
        var prevY = BubbleWaveMath.surfaceY(0f, baseY, tiltSlope, amplitude, phase, harmonicPhase)
        path.moveTo(prevX, prevY)
        meniscus?.moveTo(prevX, prevY)
        for (i in 1..segments) {
            val nx = i.toFloat() / segments
            val x = left + width * nx
            val y = BubbleWaveMath.surfaceY(nx, baseY, tiltSlope, amplitude, phase, harmonicPhase)
            val midX = (prevX + x) * 0.5f
            val midY = (prevY + y) * 0.5f
            path.quadTo(prevX, prevY, midX, midY)
            meniscus?.quadTo(prevX, prevY, midX, midY)
            prevX = x
            prevY = y
        }
        path.lineTo(prevX, prevY)
        meniscus?.lineTo(prevX, prevY)
        path.lineTo(left + width, bottom)
        path.lineTo(left, bottom)
        path.close()
    }

    private fun scaledAlpha(baseAlpha: Int): Int =
        (baseAlpha * opacity / 255).coerceIn(0, 255)

    override fun setAlpha(alpha: Int) {
        opacity = alpha.coerceIn(0, 255)
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        meniscusPaint.colorFilter = colorFilter
        rimPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated by Android Drawable")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private companion object {
        const val WAVE_SEGMENTS = 18
    }
}
