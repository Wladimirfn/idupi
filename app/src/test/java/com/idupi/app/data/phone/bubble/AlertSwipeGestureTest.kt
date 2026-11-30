package com.idupi.app.data.phone.bubble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertSwipeGestureTest {

    @Test
    fun `a horizontal swipe past the threshold dismisses to either side on alerts`() {
        for (direction in listOf(-1f, 1f)) {
            val gesture = AlertSwipeGesture(touchSlop = 8f, dismissDistance = 60f)

            assertFalse(gesture.isHorizontal(4f * direction, 1f))
            assertTrue(gesture.isHorizontal(20f * direction, 2f))
            assertFalse(gesture.shouldDismiss(59f * direction))
            assertTrue(gesture.shouldDismiss(60f * direction))
        }
    }

    @Test
    fun `a vertical scroll cannot turn into a dismissal`() {
        val gesture = AlertSwipeGesture(touchSlop = 8f, dismissDistance = 60f)

        assertFalse(gesture.isHorizontal(2f, 16f))
        assertFalse(gesture.isHorizontal(80f, 24f))
        assertFalse(gesture.shouldDismiss(80f))
    }

    @Test
    fun `a tap or a horizontal swipe brought back to the start does not dismiss`() {
        val gesture = AlertSwipeGesture(touchSlop = 8f, dismissDistance = 60f)

        assertFalse(gesture.shouldDismiss(0f))
        assertTrue(gesture.isHorizontal(85f, 12f))
        assertFalse(gesture.shouldDismiss(2f))
    }

    @Test
    fun `suggestion swipe dismisses right and reformulates left`() {
        val right = AlertSwipeGesture(
            touchSlop = 8f,
            dismissDistance = 60f,
            allowLeftDismiss = false,
            allowRightDismiss = true,
            allowLeftReformulate = true,
        )
        assertTrue(right.isHorizontal(24f, 2f))
        assertEquals(SwipeAction.DISMISS_RIGHT, right.actionForOffset(64f))
        assertTrue(right.shouldDismiss(64f))

        val left = AlertSwipeGesture(
            touchSlop = 8f,
            dismissDistance = 60f,
            allowLeftDismiss = false,
            allowRightDismiss = true,
            allowLeftReformulate = true,
        )
        assertTrue(left.isHorizontal(-24f, 2f))
        assertEquals(SwipeAction.REFORMULATE_LEFT, left.actionForOffset(-64f))
        assertFalse(left.shouldDismiss(-64f))
    }

    @Test
    fun `a brisk horizontal fling commits even before full distance`() {
        val gesture = AlertSwipeGesture(touchSlop = 8f, dismissDistance = 100f)
        assertTrue(gesture.isHorizontal(30f, 1f))
        assertEquals(
            SwipeAction.DISMISS_RIGHT,
            gesture.actionForOffset(dx = 40f, velocityX = 900f, minFlingVelocity = 500f),
        )
        assertEquals(
            SwipeAction.NONE,
            gesture.actionForOffset(dx = 40f, velocityX = -900f, minFlingVelocity = 500f),
        )
    }

    @Test
    fun `dismiss drags fade foreground alpha while reformulate drags damp movement and stay legible`() {
        val suggestion = AlertSwipeGesture(
            touchSlop = 8f,
            dismissDistance = 60f,
            allowLeftDismiss = false,
            allowRightDismiss = true,
            allowLeftReformulate = true,
        )
        assertTrue(suggestion.foregroundAlpha(120f, 260f) < 0.7f)
        assertTrue(suggestion.foregroundAlpha(-120f, 260f) >= 0.85f)
        assertTrue(kotlin.math.abs(suggestion.visualTranslationX(-140f)) < 140f)
    }
}
