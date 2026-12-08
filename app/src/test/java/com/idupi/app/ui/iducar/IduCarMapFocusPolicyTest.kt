package com.idupi.app.ui.iducar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarMapFocusPolicyTest {

    // The projected home gets 700 x 308 dp at 800x400 after the rail, the
    // paddings and the top bar.
    private val wide = IduCarMapFocusPolicy.layout(homeWidthDp = 700, homeHeightDp = 308)

    // The compact home gets 453 x 246 dp at 533x320.
    private val compact = IduCarMapFocusPolicy.layout(homeWidthDp = 453, homeHeightDp = 246)

    @Test
    fun `800x400 focus map fills the home area`() {
        assertEquals(700, wide.mapWidthDp)
        assertEquals(308, wide.mapHeightDp)
        assertEquals(IduCarHomeCorner.BOTTOM_START, wide.orbCorner)
        assertEquals(IduCarHomeCorner.BOTTOM_END, wide.speedCorner)
        assertEquals(0.6f, wide.speedBackgroundAlpha, 1e-4f)
    }

    @Test
    fun `533x320 focus map fills the home area`() {
        assertEquals(453, compact.mapWidthDp)
        assertEquals(246, compact.mapHeightDp)
        assertEquals(IduCarHomeCorner.BOTTOM_START, compact.orbCorner)
        assertEquals(IduCarHomeCorner.BOTTOM_END, compact.speedCorner)
    }

    @Test
    fun `the focused map covers the resting map pile at both screen sizes`() {
        val widePiles = IduCarHomeLayout.pileHeights(homeHeightDp = 308, gapDp = 16)
        val compactPiles = IduCarHomeLayout.pileHeights(homeHeightDp = 246, gapDp = 8)

        assertTrue(wide.mapWidthDp > 232)
        assertTrue(wide.mapHeightDp > widePiles.mapDp)
        assertTrue(compact.mapWidthDp > 176)
        assertTrue(compact.mapHeightDp > compactPiles.mapDp)
    }

    @Test
    fun `the speed chip shrinks but stays tappable-sized at both screen sizes`() {
        assertTrue(wide.speedWidthDp < 232)
        assertTrue(wide.speedHeightDp < IduCarHomeLayout.DOCK_HEIGHT_DP)
        assertTrue(compact.speedWidthDp < 176)
        assertTrue(compact.speedHeightDp < IduCarHomeLayout.DOCK_HEIGHT_DP)
        assertTrue(compact.speedWidthDp >= 128)
        assertTrue(compact.speedHeightDp >= 48)
        assertTrue(compact.speedBackgroundAlpha < 1f)
    }

    @Test
    fun `the compact home uses the compact speed width`() {
        assertEquals(IduCarMapFocusPolicy.COMPACT_SPEED_WIDTH_DP, compact.speedWidthDp)
        assertEquals(IduCarMapFocusPolicy.WIDE_SPEED_WIDTH_DP, wide.speedWidthDp)
    }

    @Test
    fun `the recenter button is a comfortable car touch target`() {
        assertTrue(IduCarMapFocusPolicy.RECENTER_BUTTON_SIZE_DP >= 44)
    }

    @Test
    fun `a map tap toggles the focus mode`() {
        assertTrue(IduCarMapFocusPolicy.nextFocused(focused = false))
        assertFalse(IduCarMapFocusPolicy.nextFocused(focused = true))
    }

    @Test
    fun `a second map tap inside 600 ms is ignored`() {
        assertTrue(IduCarMapFocusPolicy.shouldHandleTap(lastTapElapsedMs = null, nowElapsedMs = 1_000L))
        assertFalse(IduCarMapFocusPolicy.shouldHandleTap(1_000L, 1_000L))
        assertFalse(IduCarMapFocusPolicy.shouldHandleTap(1_000L, 1_599L))
    }

    @Test
    fun `a tap after the debounce window toggles again`() {
        assertTrue(IduCarMapFocusPolicy.shouldHandleTap(1_000L, 1_600L))
        assertTrue(IduCarMapFocusPolicy.shouldHandleTap(1_000L, 5_000L))
    }

    @Test
    fun `a backwards clock does not lock the map`() {
        assertTrue(IduCarMapFocusPolicy.shouldHandleTap(5_000L, 1_000L))
    }
}
