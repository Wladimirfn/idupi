package com.idupi.app.data.phone.bubble

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.animation.PathInterpolator
import android.widget.LinearLayout

internal enum class BubblePage { NOTICES, CHAT }

internal class BubblePageGesture(
    private val page: BubblePage,
    touchSlop: Float,
    private val distance: Float,
) {
    private val swipe = AlertSwipeGesture(touchSlop, distance)

    fun drag(dx: Float, dy: Float): Boolean = swipe.isHorizontal(dx, dy)

    fun indicator(dx: Float): Float =
        (page.ordinal.toFloat() - dx / distance).coerceIn(0f, 1f)

    fun destination(dx: Float): BubblePage? {
        if (!swipe.shouldDismiss(dx)) return null
        return when {
            page == BubblePage.NOTICES && dx < 0 -> BubblePage.CHAT
            page == BubblePage.CHAT && dx > 0 -> BubblePage.NOTICES
            else -> null
        }
    }
}

/** The two tabs own page swipes. List rows and chat controls keep their gestures. */
internal class BubblePageTabs(
    context: Context,
    private val page: BubblePage,
    indicatorTint: Int,
    private val onPage: (BubblePage) -> Unit,
) : LinearLayout(context) {
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val density = resources.displayMetrics.density
    private val indicatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = indicatorTint }
    private var indicatorPosition = page.ordinal.toFloat()
    private var settle: ValueAnimator? = null
    private var originX = 0f
    private var originY = 0f
    private var gesture: BubblePageGesture? = null

    init {
        setWillNotDraw(false)
    }

    fun select(destination: BubblePage) {
        if (destination == page || settle != null) return
        settleTo(destination)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cell = width / 2f
        val inset = density * 2f
        val left = cell * indicatorPosition + inset
        val corner = (height - 2f * inset) / 2f
        canvas.drawRoundRect(left, inset, left + cell - 2f * inset, height - inset, corner, corner, indicatorPaint)
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean = when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
            begin(event)
            false
        }
        MotionEvent.ACTION_MOVE -> drag(event)
        MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
            gesture = null
            if (settle == null) settleTo(page)
            false
        }
        MotionEvent.ACTION_UP -> {
            gesture = null
            false
        }
        else -> false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> begin(event)
            MotionEvent.ACTION_MOVE -> drag(event)
            MotionEvent.ACTION_UP -> {
                val destination = gesture?.destination(event.rawX - originX)
                gesture = null
                if (settle == null) settleTo(destination ?: page)
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                gesture = null
                if (settle == null) settleTo(page)
            }
        }
        return true
    }

    private fun begin(event: MotionEvent) {
        if (settle != null) return
        originX = event.rawX
        originY = event.rawY
        gesture = BubblePageGesture(page, touchSlop, maxOf(24 * density, width * 0.45f))
    }

    private fun drag(event: MotionEvent): Boolean {
        val gesture = gesture ?: return false
        val dx = event.rawX - originX
        if (!gesture.drag(dx, event.rawY - originY)) return false
        indicatorPosition = gesture.indicator(dx)
        invalidate()
        return true
    }

    private fun settleTo(destination: BubblePage) {
        val target = destination.ordinal.toFloat()
        if (indicatorPosition == target && destination == page) return
        if (!ValueAnimator.areAnimatorsEnabled() || indicatorPosition == target) {
            indicatorPosition = target
            invalidate()
            if (destination != page) post { if (isAttachedToWindow) onPage(destination) }
            return
        }
        val animator = ValueAnimator.ofFloat(indicatorPosition, target).apply {
            duration = 150L
            interpolator = PathInterpolator(0.2f, 0.8f, 0.2f, 1f)
            addUpdateListener {
                indicatorPosition = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (settle !== animation) return
                    settle = null
                    if (isAttachedToWindow && destination != page) onPage(destination)
                }
            })
        }
        settle = animator
        animator.start()
    }

    override fun onDetachedFromWindow() {
        val animator = settle
        settle = null
        animator?.cancel()
        gesture = null
        super.onDetachedFromWindow()
    }
}
