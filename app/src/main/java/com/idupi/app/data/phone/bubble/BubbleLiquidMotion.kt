package com.idupi.app.data.phone.bubble

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import androidx.core.view.OneShotPreDrawListener
import kotlin.math.roundToInt

/** A short-lived, input-transparent layer. Panel content is never stored on disk. */
internal class BubbleLiquidMotion(
    private val context: Context,
    private val windows: WindowManager,
) {
    private var hiddenPanel: View? = null
    private var settleOpening: (() -> Unit)? = null
    private var preDraw: OneShotPreDrawListener? = null
    private var animation: ValueAnimator? = null
    private var layer: MeshLayer? = null

    val opening: Boolean get() = hiddenPanel != null

    fun open(panel: View, anchor: LiquidAnchor, onSettled: () -> Unit) {
        cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) {
            onSettled()
            return
        }
        hiddenPanel = panel
        settleOpening = onSettled
        panel.alpha = 0f
        preDraw = OneShotPreDrawListener.add(panel) {
            preDraw = null
            val image = capture(panel)
            if (image == null) {
                cancel()
            } else {
                play(image, anchor, from = 1f, to = 0f)
            }
        }
    }

    fun close(panel: View?, anchor: LiquidAnchor) {
        val start = if (hiddenPanel === panel) layer?.progress ?: 1f else 0f
        cancel()
        if (panel == null || start >= 1f || !ValueAnimator.areAnimatorsEnabled()) return
        val image = capture(panel) ?: return
        play(image, anchor, from = start, to = 1f)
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
        revealLivePanel()
    }

    private fun revealLivePanel() {
        hiddenPanel?.alpha = 1f
        hiddenPanel = null
        val settled = settleOpening
        settleOpening = null
        settled?.invoke()
    }

    private fun play(image: Snapshot, anchor: LiquidAnchor, from: Float, to: Float) {
        val view = MeshLayer(context, image, anchor).apply { progress = from }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.LEFT }
        if (runCatching { windows.addView(view, params) }.isFailure) {
            cancel()
            return
        }
        layer = view
        val animator = ValueAnimator.ofFloat(from, to).apply {
            duration = (350f * kotlin.math.abs(to - from)).roundToInt().toLong().coerceAtLeast(1L)
            interpolator = LinearInterpolator()
            addUpdateListener {
                view.progress = it.animatedValue as Float
                view.invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animator: Animator) {
                    if (animation !== animator) return
                    animation = null
                    if (to == 0f) {
                        revealLivePanel()
                        // The panel and mesh are separate windows. Keep the final mesh
                        // until WindowManager has presented the live panel and its blur.
                        view.postOnAnimation {
                            view.postOnAnimation {
                                if (layer === view) this@BubbleLiquidMotion.cancel()
                            }
                        }
                    } else {
                        this@BubbleLiquidMotion.cancel()
                    }
                }
            })
        }
        animation = animator
        animator.start()
    }

    private fun capture(view: View): Snapshot? {
        if (!view.isAttachedToWindow || view.width <= 0 || view.height <= 0) return null
        val scale = minOf(1f, MAX_TEXTURE_EDGE / maxOf(view.width, view.height))
        val offset = IntArray(2).also(view::getLocationOnScreen)
        return runCatching {
            val width = (view.width * scale).roundToInt().coerceAtLeast(1)
            val height = (view.height * scale).roundToInt().coerceAtLeast(1)
            val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(image)
            canvas.scale(width.toFloat() / view.width, height.toFloat() / view.height)
            view.draw(canvas)
            Snapshot(image, LiquidPanelRect(offset[0].toFloat(), offset[1].toFloat(), view.width.toFloat(), view.height.toFloat()))
        }.getOrNull()
    }

    private data class Snapshot(val bitmap: Bitmap, val panel: LiquidPanelRect)

    private class MeshLayer(context: Context, private val snapshot: Snapshot, anchor: LiquidAnchor) : View(context) {
        private val mesh = BubbleLiquidMesh(snapshot.panel, anchor)
        private val vertices = FloatArray(mesh.vertexValueCount)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val offset = IntArray(2)
        var progress = 0f

        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

        override fun onDraw(canvas: Canvas) {
            mesh.write(progress, vertices)
            getLocationOnScreen(offset)
            val saved = canvas.save()
            canvas.translate(-offset[0].toFloat(), -offset[1].toFloat())
            paint.alpha = ((1f - progress) / 0.22f).coerceIn(0f, 1f).times(255f).roundToInt()
            canvas.drawBitmapMesh(snapshot.bitmap, mesh.columns, mesh.rows, vertices, 0, null, 0, paint)
            canvas.restoreToCount(saved)
        }
    }

    private companion object {
        const val MAX_TEXTURE_EDGE = 960f
    }
}
