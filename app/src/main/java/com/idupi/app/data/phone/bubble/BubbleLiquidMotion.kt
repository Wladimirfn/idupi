package com.idupi.app.data.phone.bubble

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import androidx.annotation.RequiresApi
import androidx.core.graphics.ColorUtils
import androidx.core.view.OneShotPreDrawListener
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Short-lived, input-transparent liquid-glass transition layer.
 *
 * The bubble expands in-place out of its own circular glass body into the
 * anchored floating window with a subtle radial water ripple and gentle
 * surface-tension contour, revealing the live panel content crisply inside.
 * Closing contracts the exact same window smoothly back into the bubble orb.
 */
internal class BubbleLiquidMotion(
    private val context: Context,
    private val windows: WindowManager,
) {
    private var revealingPanel: View? = null
    private var settleOpening: (() -> Unit)? = null
    private var pendingAbsorbed: (() -> Unit)? = null
    private var preDraw: OneShotPreDrawListener? = null
    private var animation: ValueAnimator? = null
    private var layer: LiquidLayer? = null

    val opening: Boolean get() = revealingPanel != null
    val closing: Boolean get() = animation != null && revealingPanel == null

    fun open(
        panel: View,
        anchor: LiquidAnchor,
        style: BubbleGlassStyle,
        cornerRadiusPx: Float,
        onProgress: (Float) -> Unit = {},
        onSettled: () -> Unit,
    ) {
        cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) {
            onProgress(1f)
            onSettled()
            return
        }
        revealingPanel = panel
        settleOpening = onSettled
        panel.alpha = 0f
        preDraw = OneShotPreDrawListener.add(panel) {
            preDraw = null
            val rect = measureOnScreen(panel)
            if (rect == null) {
                cancel()
            } else {
                // Pivot directly at the bubble's own corner/edge inside the anchored panel.
                panel.pivotX = (anchor.x - rect.left).coerceIn(0f, rect.width)
                panel.pivotY = (anchor.y - rect.top).coerceIn(0f, rect.height)
                play(
                    rect = rect,
                    anchor = anchor,
                    style = style,
                    cornerRadiusPx = cornerRadiusPx,
                    from = 0f,
                    to = 1f,
                    livePanel = panel,
                    onProgress = onProgress,
                    onAbsorbed = null,
                )
            }
        }
    }

    fun close(
        panel: View?,
        anchor: LiquidAnchor,
        style: BubbleGlassStyle,
        cornerRadiusPx: Float,
        onProgress: (Float) -> Unit = {},
        onAbsorbed: () -> Unit = {},
    ) {
        val currentProgress = if (revealingPanel === panel) layer?.progress ?: 0f else 1f
        val rect = panel?.let(::measureOnScreen)
        cancel()
        if (rect == null || currentProgress <= 0.02f || !ValueAnimator.areAnimatorsEnabled()) {
            onProgress(0f)
            onAbsorbed()
            return
        }
        pendingAbsorbed = onAbsorbed
        play(
            rect = rect,
            anchor = anchor,
            style = style,
            cornerRadiusPx = cornerRadiusPx,
            from = currentProgress,
            to = 0f,
            livePanel = null,
            onProgress = onProgress,
            onAbsorbed = {
                val callback = pendingAbsorbed
                pendingAbsorbed = null
                callback?.invoke()
            },
        )
    }

    /** Rotation, hiding the overlay, or an urgent panel opening all restore the live views. */
    fun cancel() {
        preDraw?.removeListener()
        preDraw = null
        val oldAnimation = animation
        animation = null
        oldAnimation?.cancel()
        layer?.let { runCatching { windows.removeViewImmediate(it) } }
        layer = null
        val absorbed = pendingAbsorbed
        pendingAbsorbed = null
        absorbed?.invoke()
        revealLivePanel()
    }

    private fun revealLivePanel() {
        revealingPanel?.apply {
            alpha = 1f
            scaleX = 1f
            scaleY = 1f
        }
        revealingPanel = null
        val settled = settleOpening
        settleOpening = null
        settled?.invoke()
    }

    private fun play(
        rect: LiquidPanelRect,
        anchor: LiquidAnchor,
        style: BubbleGlassStyle,
        cornerRadiusPx: Float,
        from: Float,
        to: Float,
        livePanel: View?,
        onProgress: (Float) -> Unit,
        onAbsorbed: (() -> Unit)?,
    ) {
        val isOpening = to > from
        val view = LiquidLayer(
            context = context,
            panel = rect,
            anchor = anchor,
            style = style,
            cornerRadiusPx = cornerRadiusPx,
            opening = isOpening,
        ).apply {
            updateProgress(from)
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
        if (runCatching { windows.addView(view, params) }.isFailure) {
            onAbsorbed?.invoke()
            cancel()
            return
        }
        layer = view
        val baseDuration = if (isOpening) OPEN_DURATION_MS else CLOSE_DURATION_MS
        var absorbedNotified = false
        val animator = ValueAnimator.ofFloat(from, to).apply {
            duration = (baseDuration * abs(to - from)).roundToInt().toLong().coerceAtLeast(1L)
            interpolator = LinearInterpolator()
            addUpdateListener {
                val p = it.animatedValue as Float
                val frame = view.updateProgress(p)
                if (livePanel != null && revealingPanel === livePanel) {
                    livePanel.alpha = frame.panelContentAlpha
                    livePanel.scaleX = frame.panelContentScale
                    livePanel.scaleY = frame.panelContentScale
                }
                onProgress(p)
                if (!isOpening && !absorbedNotified && p <= ABSORB_TRIGGER_PROGRESS) {
                    absorbedNotified = true
                    onAbsorbed?.invoke()
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animator: Animator) {
                    if (animation !== animator) return
                    animation = null
                    if (!isOpening && !absorbedNotified) {
                        absorbedNotified = true
                        onAbsorbed?.invoke()
                    }
                    this@BubbleLiquidMotion.cancel()
                }
            })
        }
        animation = animator
        animator.start()
    }

    private fun measureOnScreen(view: View): LiquidPanelRect? {
        if (!view.isAttachedToWindow || view.width <= 0 || view.height <= 0) return null
        val offset = IntArray(2).also(view::getLocationOnScreen)
        return LiquidPanelRect(
            left = offset[0].toFloat(),
            top = offset[1].toFloat(),
            width = view.width.toFloat(),
            height = view.height.toFloat(),
        )
    }

    private class LiquidLayer(
        context: Context,
        private val panel: LiquidPanelRect,
        private val anchor: LiquidAnchor,
        style: BubbleGlassStyle,
        private val cornerRadiusPx: Float,
        private val opening: Boolean,
    ) : View(context) {
        private val density = context.resources.displayMetrics.density
        private val offset = IntArray(2)
        private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val fallbackFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.FILL }
        private val fallbackRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.STROKE
            strokeWidth = (1.35f * density).coerceAtLeast(1.5f)
        }
        private val fallbackPath = Path()
        private val vesselRectF = RectF()
        private val drawBounds = RectF()

        private val glassColor = style.panelFill
        private val tintColor = ColorUtils.blendARGB(style.primary, style.secondary, 0.25f)
        private val rimColor = ColorUtils.blendARGB(
            style.panelRim,
            if (style.isLight) style.primary else Color.WHITE,
            if (style.isLight) 0.28f else 0.36f,
        )
        private val agslRenderer: AgslLiquidRenderer? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                runCatching { AgslLiquidRenderer() }.getOrNull()
            } else {
                null
            }

        var progress: Float = if (opening) 0f else 1f
            private set
        private var currentFrame: LiquidMorphFrame =
            BubbleLiquidMorph.evaluate(panel, anchor, cornerRadiusPx, progress, opening)

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        fun updateProgress(value: Float): LiquidMorphFrame {
            progress = value.coerceIn(0f, 1f)
            currentFrame = BubbleLiquidMorph.evaluate(panel, anchor, cornerRadiusPx, progress, opening)
            invalidate()
            return currentFrame
        }

        override fun onDraw(canvas: Canvas) {
            val frame = currentFrame
            if (frame.liquidBodyFactor <= 0.002f && frame.liquidRimFactor <= 0.002f) return
            getLocationOnScreen(offset)
            val ox = offset[0].toFloat()
            val oy = offset[1].toFloat()

            val localOriginX = frame.originX - ox
            val localOriginY = frame.originY - oy
            val localVesselLeft = frame.vessel.left - ox
            val localVesselTop = frame.vessel.top - oy
            val localVesselCx = localVesselLeft + frame.vessel.width / 2f
            val localVesselCy = localVesselTop + frame.vessel.height / 2f

            val renderer = agslRenderer
            if (renderer != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && canvas.isHardwareAccelerated) {
                val pad = frame.edgeWobblePx + 10f * density
                drawBounds.set(
                    (localVesselLeft - pad).coerceAtLeast(0f),
                    (localVesselTop - pad).coerceAtLeast(0f),
                    (localVesselLeft + frame.vessel.width + pad).coerceAtMost(width.toFloat()),
                    (localVesselTop + frame.vessel.height + pad).coerceAtMost(height.toFloat()),
                )
                if (drawBounds.width() <= 0f || drawBounds.height() <= 0f) return
                renderer.configure(
                    originX = localOriginX,
                    originY = localOriginY,
                    vesselCx = localVesselCx,
                    vesselCy = localVesselCy,
                    vesselHalfW = frame.vessel.width / 2f,
                    vesselHalfH = frame.vessel.height / 2f,
                    vesselCorner = frame.vesselCornerRadius,
                    edgeWobblePx = frame.edgeWobblePx,
                    wavePhase = frame.wavePhase,
                    flowIntensity = frame.flowIntensity,
                    bodyFactor = frame.liquidBodyFactor,
                    rimFactor = frame.liquidRimFactor,
                    rimWidth = (2.1f * density).coerceAtLeast(2f),
                    glassColor = glassColor,
                    tintColor = tintColor,
                    rimColor = rimColor,
                )
                shaderPaint.shader = renderer.shader
                canvas.drawRect(drawBounds, shaderPaint)
                shaderPaint.shader = null
            } else {
                drawCanvasFallback(
                    canvas = canvas,
                    frame = frame,
                    vesselLeft = localVesselLeft,
                    vesselTop = localVesselTop,
                )
            }
        }

        private fun drawCanvasFallback(
            canvas: Canvas,
            frame: LiquidMorphFrame,
            vesselLeft: Float,
            vesselTop: Float,
        ) {
            vesselRectF.set(
                vesselLeft,
                vesselTop,
                vesselLeft + frame.vessel.width,
                vesselTop + frame.vessel.height,
            )
            fallbackPath.rewind()
            fallbackPath.addRoundRect(
                vesselRectF,
                frame.vesselCornerRadius,
                frame.vesselCornerRadius,
                Path.Direction.CW,
            )
            if (frame.liquidBodyFactor > 0.005f) {
                val blended = ColorUtils.blendARGB(glassColor, tintColor, 0.16f * frame.flowIntensity + 0.05f)
                fallbackFillPaint.shader = null
                fallbackFillPaint.color = ColorUtils.setAlphaComponent(
                    blended,
                    (Color.alpha(glassColor) * frame.liquidBodyFactor).roundToInt().coerceIn(0, 255),
                )
                canvas.drawPath(fallbackPath, fallbackFillPaint)
            }
            if (frame.liquidRimFactor > 0.005f) {
                fallbackRimPaint.color = ColorUtils.setAlphaComponent(
                    rimColor,
                    (175f * frame.liquidRimFactor).roundToInt().coerceIn(0, 255),
                )
                canvas.drawPath(fallbackPath, fallbackRimPaint)
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private class AgslLiquidRenderer {
        val shader = RuntimeShader(IN_PLACE_LIQUID_AGSL)

        fun configure(
            originX: Float,
            originY: Float,
            vesselCx: Float,
            vesselCy: Float,
            vesselHalfW: Float,
            vesselHalfH: Float,
            vesselCorner: Float,
            edgeWobblePx: Float,
            wavePhase: Float,
            flowIntensity: Float,
            bodyFactor: Float,
            rimFactor: Float,
            rimWidth: Float,
            glassColor: Int,
            tintColor: Int,
            rimColor: Int,
        ) {
            shader.setFloatUniform("uOrigin", originX, originY)
            shader.setFloatUniform("uVesselCenter", vesselCx, vesselCy)
            shader.setFloatUniform("uVesselHalf", max(vesselHalfW, 1f), max(vesselHalfH, 1f))
            shader.setFloatUniform("uVesselCorner", vesselCorner)
            shader.setFloatUniform("uEdgeWobble", edgeWobblePx)
            shader.setFloatUniform("uWavePhase", wavePhase)
            shader.setFloatUniform("uFlowIntensity", flowIntensity)
            shader.setFloatUniform("uBodyFactor", bodyFactor)
            shader.setFloatUniform("uRimFactor", rimFactor)
            shader.setFloatUniform("uRimWidth", rimWidth)
            shader.setFloatUniform(
                "uGlassColor",
                Color.red(glassColor) / 255f,
                Color.green(glassColor) / 255f,
                Color.blue(glassColor) / 255f,
                Color.alpha(glassColor) / 255f,
            )
            shader.setFloatUniform(
                "uTintColor",
                Color.red(tintColor) / 255f,
                Color.green(tintColor) / 255f,
                Color.blue(tintColor) / 255f,
                1f,
            )
            shader.setFloatUniform(
                "uRimColor",
                Color.red(rimColor) / 255f,
                Color.green(rimColor) / 255f,
                Color.blue(rimColor) / 255f,
                Color.alpha(rimColor) / 255f,
            )
        }
    }

    private companion object {
        const val OPEN_DURATION_MS = 340f
        const val CLOSE_DURATION_MS = 290f
        const val ABSORB_TRIGGER_PROGRESS = 0.14f

        const val IN_PLACE_LIQUID_AGSL = """
            uniform float2 uOrigin;
            uniform float2 uVesselCenter;
            uniform float2 uVesselHalf;
            uniform float uVesselCorner;
            uniform float uEdgeWobble;
            uniform float uWavePhase;
            uniform float uFlowIntensity;
            uniform float uBodyFactor;
            uniform float uRimFactor;
            uniform float uRimWidth;
            uniform float4 uGlassColor;
            uniform float4 uTintColor;
            uniform float4 uRimColor;

            float sdRoundedBox(float2 p, float2 b, float r) {
                float2 q = abs(p) - b + float2(r);
                return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
            }

            float sceneSdf(float2 p) {
                float2 dVec = p - uVesselCenter;
                float dBox = sdRoundedBox(dVec, uVesselHalf, uVesselCorner);
                if (uEdgeWobble <= 0.05 || dot(dVec, dVec) < 1.0) {
                    return dBox;
                }
                float angle = atan(dVec.y, dVec.x);
                float ripple = sin(angle * 3.0 - uWavePhase) * 0.65 + cos(angle * 5.0 + uWavePhase * 0.85) * 0.35;
                return dBox + ripple * uEdgeWobble;
            }

            half4 main(float2 fragCoord) {
                float d = sceneSdf(fragCoord);
                if (d > 3.5) {
                    return half4(0.0);
                }
                float inside = 1.0 - smoothstep(-1.0, 1.0, d);
                if (inside <= 0.001) {
                    return half4(0.0);
                }

                // Radial water ripple expanding out from the bubble corner (reverses naturally on close).
                float distFromOrigin = length(fragCoord - uOrigin);
                float wave1 = 0.5 + 0.5 * sin(distFromOrigin * 0.024 - uWavePhase);
                float wave2 = 0.5 + 0.5 * cos(distFromOrigin * 0.042 - uWavePhase * 1.32);
                float caustic = (wave1 * 0.62 + wave2 * 0.38) * uFlowIntensity;

                // Soft theme tint concentrated near the bubble origin, settling calmly into panel glass.
                float originWash = 1.0 - smoothstep(0.0, 260.0, distFromOrigin);
                float tintMix = clamp(0.10 * uFlowIntensity + 0.22 * originWash * uFlowIntensity, 0.0, 0.36);
                float3 bodyRgb = mix(uGlassColor.rgb, uTintColor.rgb, tintMix);
                bodyRgb += mix(uTintColor.rgb, float3(1.0), 0.58) * (caustic * 0.11);

                // Subtle curved liquid-glass rim highlight around the expanding silhouette.
                float rimBand = (1.0 - smoothstep(0.0, uRimWidth * 1.35, abs(d))) * inside;
                float bevel = smoothstep(-uRimWidth * 5.5, 0.0, d) * inside;
                float spec = 0.35;
                if (d > -uRimWidth * 6.5) {
                    float eps = 1.6;
                    float2 grad = float2(
                        sceneSdf(fragCoord + float2(eps, 0.0)) - sceneSdf(fragCoord - float2(eps, 0.0)),
                        sceneSdf(fragCoord + float2(0.0, eps)) - sceneSdf(fragCoord - float2(0.0, eps))
                    );
                    float2 n = grad / max(length(grad), 0.001);
                    float directional = clamp(dot(n, normalize(float2(-0.62, -0.78))), 0.0, 1.0);
                    spec = directional * directional;
                }

                float bodyAlpha = inside * mix(uGlassColor.a * 0.66, uGlassColor.a, 1.0 - 0.34 * uFlowIntensity) * uBodyFactor;
                float rimAlpha = (rimBand * (0.34 + 0.44 * spec) + bevel * (0.07 + 0.11 * spec) * uFlowIntensity) * uRimFactor;
                float3 rimRgb = mix(uRimColor.rgb, mix(uTintColor.rgb, float3(1.0), 0.68), 0.38 + 0.35 * spec);

                float outAlpha = clamp(bodyAlpha + rimAlpha * (1.0 - bodyAlpha * 0.55), 0.0, 1.0);
                float rimWeight = clamp(rimAlpha / max(outAlpha, 0.001), 0.0, 1.0);
                float3 outRgb = clamp(mix(bodyRgb, rimRgb, rimWeight), 0.0, 1.0);
                return half4(outRgb * outAlpha, outAlpha);
            }
        """
    }
}
