package com.idupi.app.data.phone.bubble

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import com.idupi.app.R
import kotlin.math.abs
import kotlin.math.sign

/** Outcome resolved when a horizontal bubble-row swipe finishes. */
internal enum class SwipeAction {
    NONE,
    DISMISS_RIGHT,
    DISMISS_LEFT,
    REFORMULATE_LEFT,
}

/**
 * Pure gesture policy for swipeable bubble rows: locks onto the first
 * deliberate axis so vertical scrolling is never stolen, resolves directional
 * thresholds and flings, and derives visual fade/damping curves.
 */
internal class AlertSwipeGesture(
    private val touchSlop: Float,
    private val dismissDistance: Float,
    private val allowLeftDismiss: Boolean = true,
    private val allowRightDismiss: Boolean = true,
    private val allowLeftReformulate: Boolean = false,
) {
    private enum class Axis { UNDECIDED, HORIZONTAL, VERTICAL }

    private var axis = Axis.UNDECIDED

    fun isHorizontal(dx: Float, dy: Float): Boolean {
        if (axis == Axis.UNDECIDED && maxOf(abs(dx), abs(dy)) > touchSlop) {
            axis = if (abs(dx) > abs(dy)) Axis.HORIZONTAL else Axis.VERTICAL
        }
        return axis == Axis.HORIZONTAL
    }

    /** Normalized 0..1 drag progress toward the action threshold. */
    fun progress(dx: Float): Float =
        if (dismissDistance <= 0f) 0f else (abs(dx) / dismissDistance).coerceIn(0f, 1f)

    /** True once the drag has crossed the commit threshold in a permitted direction. */
    fun isArmed(dx: Float): Boolean = actionForOffset(dx) != SwipeAction.NONE

    /** Backward-compatible helper: true when [dx] commits a dismissal. */
    fun shouldDismiss(dx: Float): Boolean = when (actionForOffset(dx)) {
        SwipeAction.DISMISS_RIGHT, SwipeAction.DISMISS_LEFT -> true
        else -> false
    }

    /**
     * Resolves the action for a release at offset [dx] and horizontal speed
     * [velocityX] (px/sec). Supports both distance drags and crisp flings.
     */
    fun actionForOffset(
        dx: Float,
        velocityX: Float = 0f,
        minFlingVelocity: Float = Float.MAX_VALUE,
    ): SwipeAction {
        if (axis != Axis.HORIZONTAL || dx == 0f) return SwipeAction.NONE
        val crossed = abs(dx) >= dismissDistance
        val fling = abs(velocityX) >= minFlingVelocity &&
            sign(velocityX) == sign(dx) &&
            abs(dx) >= dismissDistance * FLING_MIN_FRACTION
        if (!crossed && !fling) return SwipeAction.NONE
        return if (dx > 0f) {
            if (allowRightDismiss) SwipeAction.DISMISS_RIGHT else SwipeAction.NONE
        } else {
            when {
                allowLeftReformulate -> SwipeAction.REFORMULATE_LEFT
                allowLeftDismiss -> SwipeAction.DISMISS_LEFT
                else -> SwipeAction.NONE
            }
        }
    }

    /** Applies rubber-band resistance past threshold when pulling left to reformulate. */
    fun visualTranslationX(dx: Float): Float {
        if (dx < 0f && allowLeftReformulate) {
            val mag = abs(dx)
            val softLimit = dismissDistance * 1.15f
            return if (mag <= softLimit) {
                dx
            } else {
                -(softLimit + (mag - softLimit) * 0.30f)
            }
        }
        if (dx > 0f && !allowRightDismiss) return 0f
        if (dx < 0f && !allowLeftDismiss && !allowLeftReformulate) return 0f
        return dx
    }

    /** Dismiss drags visibly fade the card away; reformulate drags stay solid. */
    fun foregroundAlpha(dx: Float, widthPx: Float): Float {
        if (dx == 0f) return 1f
        if (dx < 0f && allowLeftReformulate) {
            return 1f - 0.14f * progress(dx)
        }
        val denom = maxOf(widthPx * 0.72f, dismissDistance * 1.5f, 1f)
        val ratio = (abs(dx) / denom).coerceIn(0f, 1f)
        return (1f - ratio * 0.65f).coerceIn(0.35f, 1f)
    }

    companion object {
        private const val FLING_MIN_FRACTION = 0.35f
    }
}

/**
 * Glass-styled swipe container for bubble rows.
 *
 * - Alert rows (`onReformulate == null`): swipe left or right reveals a red
 *   "Descartar" pill with trash icon, ticks haptically at threshold, flings
 *   the row off-screen and smoothly collapses its height before calling [onDismiss].
 * - Suggestion rows (`onReformulate != null`): swipe right dismisses with the
 *   same unmistakable fly-out + height collapse; swipe left reveals an accent
 *   "Reformular" pill, springs back cleanly and invokes [onReformulate].
 */
internal class AlertSwipeRow(
    context: Context,
    private val style: BubbleGlassStyle,
    private val onDismiss: () -> Unit,
    private val onReformulate: (() -> Unit)? = null,
    dismissActionLabel: String = "Descartar aviso",
    reformulateActionLabel: String = "Reformular sugerencia",
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val minFlingVelocity = ViewConfiguration.get(context).scaledMinimumFlingVelocity.toFloat() * 3.5f
    private val minimumDistance = 64f * density

    private val backdrop: FrameLayout
    private val backdropPill: LinearLayout
    private val backdropIcon: ImageView
    private val backdropLabel: TextView
    val content: LinearLayout

    private var startX = 0f
    private var startY = 0f
    private var lastDx = 0f
    private var gesture: AlertSwipeGesture? = null
    private var velocityTracker: VelocityTracker? = null
    private var armedHapticSent = false
    private var settling = false
    private var currentBackdropMode: Int = BACKDROP_NONE

    var isSwipeEnabled: Boolean = true

    init {
        clipChildren = true
        clipToPadding = true

        backdropIcon = ImageView(context).apply {
            setImageResource(R.drawable.ic_inbox_clear)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
        }
        backdropLabel = TextView(context).apply {
            text = "Descartar"
            setTextColor(0xFFFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(6), 0, 0, 0)
        }
        backdropPill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(backdropIcon)
            addView(backdropLabel)
        }
        backdrop = FrameLayout(context).apply {
            visibility = View.INVISIBLE
            setPadding(dp(14), dp(8), dp(14), dp(8))
            addView(
                backdropPill,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL or Gravity.START),
            )
        }

        content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(7), 0, dp(7))
        }

        addView(backdrop, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        ViewCompat.addAccessibilityAction(this, dismissActionLabel) { _, _ ->
            if (!settling) onDismiss()
            true
        }
        if (onReformulate != null) {
            ViewCompat.addAccessibilityAction(this, reformulateActionLabel) { _, _ ->
                if (!settling && isSwipeEnabled) onReformulate.invoke()
                true
            }
        }
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (!isSwipeEnabled || settling) return false
        return when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                begin(event)
                false
            }
            MotionEvent.ACTION_MOVE -> drag(event)
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                cancelDrag(animateBack = true)
                false
            }
            else -> false
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isSwipeEnabled || settling) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> begin(event)
            MotionEvent.ACTION_MOVE -> drag(event)
            MotionEvent.ACTION_UP -> finishDrag(event)
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> cancelDrag(animateBack = true)
        }
        return true
    }

    private fun begin(event: MotionEvent) {
        content.animate().cancel()
        backdrop.animate().cancel()
        startX = event.rawX
        startY = event.rawY
        lastDx = 0f
        armedHapticSent = false
        currentBackdropMode = BACKDROP_NONE
        velocityTracker?.recycle()
        velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
        val threshold = maxOf(minimumDistance, width * 0.28f)
        gesture = AlertSwipeGesture(
            touchSlop = touchSlop,
            dismissDistance = threshold,
            allowLeftDismiss = onReformulate == null,
            allowRightDismiss = true,
            allowLeftReformulate = onReformulate != null,
        )
    }

    private fun drag(event: MotionEvent): Boolean {
        val activeGesture = gesture ?: return false
        velocityTracker?.addMovement(event)
        val dx = event.rawX - startX
        if (!activeGesture.isHorizontal(dx, event.rawY - startY)) return false
        parent?.requestDisallowInterceptTouchEvent(true)
        lastDx = dx

        val visualDx = activeGesture.visualTranslationX(dx)
        val progress = activeGesture.progress(dx)
        val armed = activeGesture.isArmed(dx)
        if (armed && !armedHapticSent) {
            armedHapticSent = true
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        } else if (!armed) {
            armedHapticSent = false
        }

        content.translationX = visualDx
        content.alpha = activeGesture.foregroundAlpha(dx, width.toFloat())
        updateDraggingCardSurface(active = abs(visualDx) > 1f)
        updateBackdrop(dx, progress, armed)
        return true
    }

    private fun finishDrag(event: MotionEvent) {
        val activeGesture = gesture
        velocityTracker?.addMovement(event)
        velocityTracker?.computeCurrentVelocity(1000)
        val velocityX = velocityTracker?.xVelocity ?: 0f
        val dx = event.rawX - startX
        val action = activeGesture?.actionForOffset(dx, velocityX, minFlingVelocity) ?: SwipeAction.NONE
        releaseTracker()
        gesture = null

        when (action) {
            SwipeAction.DISMISS_RIGHT -> animateDismissOut(direction = 1f)
            SwipeAction.DISMISS_LEFT -> animateDismissOut(direction = -1f)
            SwipeAction.REFORMULATE_LEFT -> animateReformulateSpringBack()
            SwipeAction.NONE -> cancelDrag(animateBack = true)
        }
    }

    private fun cancelDrag(animateBack: Boolean) {
        releaseTracker()
        gesture = null
        armedHapticSent = false
        if (!animateBack || !ValueAnimator.areAnimatorsEnabled() || abs(content.translationX) < 1f) {
            content.translationX = 0f
            content.alpha = 1f
            backdrop.visibility = View.INVISIBLE
            backdrop.alpha = 0f
            updateDraggingCardSurface(active = false)
            return
        }
        content.animate()
            .translationX(0f)
            .alpha(1f)
            .setDuration(200L)
            .setInterpolator(DecelerateInterpolator(1.6f))
            .withEndAction {
                backdrop.visibility = View.INVISIBLE
                backdrop.alpha = 0f
                updateDraggingCardSurface(active = false)
            }
            .start()
        backdrop.animate()
            .alpha(0f)
            .setDuration(160L)
            .start()
    }

    /** Flies the row off-screen in the swipe direction, then collapses its height cleanly. */
    private fun animateDismissOut(direction: Float) {
        settling = true
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        if (!ValueAnimator.areAnimatorsEnabled()) {
            onDismiss()
            return
        }
        val travel = maxOf(width.toFloat(), 260f * density) + dp(24)
        content.animate()
            .translationX(direction * travel)
            .alpha(0f)
            .setDuration(190L)
            .setInterpolator(PathInterpolator(0.35f, 0f, 1f, 0.7f))
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    collapseHeightAndCommit(onDismiss)
                }
            })
            .start()
        backdrop.animate()
            .alpha(0.35f)
            .setDuration(190L)
            .start()
    }

    private fun collapseHeightAndCommit(commit: () -> Unit) {
        val initialHeight = height
        if (initialHeight <= 0) {
            commit()
            return
        }
        val params = layoutParams ?: LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            initialHeight,
        )
        ValueAnimator.ofInt(initialHeight, 0).apply {
            duration = 150L
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener { anim ->
                val next = anim.animatedValue as Int
                params.height = next
                layoutParams = params
                alpha = (next.toFloat() / initialHeight.toFloat()).coerceIn(0f, 1f)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    commit()
                }
            })
            start()
        }
    }

    /** Springs the suggestion card smoothly back to center and fires [onReformulate]. */
    private fun animateReformulateSpringBack() {
        val callback = onReformulate ?: run {
            cancelDrag(animateBack = true)
            return
        }
        settling = true
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        if (!ValueAnimator.areAnimatorsEnabled()) {
            content.translationX = 0f
            content.alpha = 1f
            backdrop.visibility = View.INVISIBLE
            updateDraggingCardSurface(active = false)
            settling = false
            callback()
            return
        }
        content.animate()
            .translationX(0f)
            .alpha(1f)
            .setDuration(230L)
            .setInterpolator(OvershootInterpolator(0.8f))
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    backdrop.visibility = View.INVISIBLE
                    backdrop.alpha = 0f
                    updateDraggingCardSurface(active = false)
                    settling = false
                    callback()
                }
            })
            .start()
        backdrop.animate()
            .alpha(0f)
            .setDuration(180L)
            .start()
    }

    private fun updateBackdrop(dx: Float, progress: Float, armed: Boolean) {
        if (abs(dx) < 1f) {
            backdrop.visibility = View.INVISIBLE
            return
        }
        val isReformulate = dx < 0f && onReformulate != null
        val mode = when {
            isReformulate -> BACKDROP_REFORMULATE
            dx > 0f -> BACKDROP_DISMISS_RIGHT
            else -> BACKDROP_DISMISS_LEFT
        }
        if (mode != currentBackdropMode) {
            currentBackdropMode = mode
            val lp = backdropPill.layoutParams as LayoutParams
            lp.gravity = Gravity.CENTER_VERTICAL or if (dx > 0f) Gravity.START else Gravity.END
            backdropPill.layoutParams = lp
            if (isReformulate) {
                backdropIcon.setImageResource(R.drawable.ic_bubble_reformulate)
                backdropIcon.imageTintList = ColorStateList.valueOf(style.onPrimary)
                backdropLabel.text = "Reformular"
                backdropLabel.setTextColor(style.onPrimary)
            } else {
                backdropIcon.setImageResource(R.drawable.ic_inbox_clear)
                backdropIcon.imageTintList = ColorStateList.valueOf(0xFFFFFFFF.toInt())
                backdropLabel.text = "Descartar"
                backdropLabel.setTextColor(0xFFFFFFFF.toInt())
            }
        }

        val baseColor = if (isReformulate) style.primary else style.error
        val fillAlpha = if (armed) 0.50f else (0.16f + 0.24f * progress)
        val rimAlpha = if (armed) 0.75f else (0.28f + 0.30f * progress)
        backdrop.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(12).toFloat()
            setColor(BubbleGlassStyle.withAlpha(baseColor, fillAlpha))
            setStroke(dp(1), BubbleGlassStyle.withAlpha(baseColor, rimAlpha))
        }
        backdrop.visibility = View.VISIBLE
        backdrop.alpha = (0.35f + 0.65f * progress).coerceIn(0f, 1f)

        val cueScale = if (armed) 1.12f else (0.82f + 0.22f * progress)
        backdropIcon.scaleX = cueScale
        backdropIcon.scaleY = cueScale
        backdropIcon.rotation = if (isReformulate) -180f * progress else 0f
    }

    private fun updateDraggingCardSurface(active: Boolean) {
        if (!active) {
            content.background = null
            return
        }
        if (content.background != null) return
        content.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(12).toFloat()
            setColor(BubbleGlassStyle.withAlpha(style.card, 0.92f))
            setStroke(dp(1), style.glassOutline)
        }
    }

    private fun releaseTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    private fun dp(value: Int): Int = (value * density).toInt()

    private companion object {
        const val BACKDROP_NONE = 0
        const val BACKDROP_DISMISS_RIGHT = 1
        const val BACKDROP_DISMISS_LEFT = 2
        const val BACKDROP_REFORMULATE = 3
    }
}
