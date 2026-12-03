package com.idupi.app.data.vehicle

import org.junit.Assert.assertEquals
import org.junit.Test

class IduCarBubbleGeometryTest {

    @Test
    fun `edges map to the surface sides and clamp when the bubble is wider`() {
        assertEquals(
            0f,
            IduCarBubbleGeometry.edgeToX(IduCarBubbleEdge.LEFT, 800f, 56f),
        )
        assertEquals(
            744f,
            IduCarBubbleGeometry.edgeToX(IduCarBubbleEdge.RIGHT, 800f, 56f),
        )
        assertEquals(
            0f,
            IduCarBubbleGeometry.edgeToX(IduCarBubbleEdge.RIGHT, 40f, 56f),
        )
    }

    @Test
    fun `snap picks the nearest edge by the bubble center`() {
        assertEquals(
            IduCarBubbleEdge.LEFT,
            IduCarBubbleGeometry.snapEdge(centerXPx = 100f, containerWidthPx = 800f),
        )
        assertEquals(
            IduCarBubbleEdge.RIGHT,
            IduCarBubbleGeometry.snapEdge(centerXPx = 700f, containerWidthPx = 800f),
        )
        assertEquals(
            IduCarBubbleEdge.LEFT,
            IduCarBubbleGeometry.snapEdge(centerXPx = 399f, containerWidthPx = 800f),
        )
        assertEquals(
            IduCarBubbleEdge.RIGHT,
            IduCarBubbleGeometry.snapEdge(centerXPx = 400f, containerWidthPx = 800f),
        )
    }

    @Test
    fun `clamping keeps the bubble inside the surface`() {
        assertEquals(0f, IduCarBubbleGeometry.clampX(-10f, 800f, 56f))
        assertEquals(744f, IduCarBubbleGeometry.clampX(900f, 800f, 56f))
        assertEquals(120f, IduCarBubbleGeometry.clampX(120f, 800f, 56f))

        assertEquals(0f, IduCarBubbleGeometry.clampY(-5f, 400f, 56f))
        assertEquals(344f, IduCarBubbleGeometry.clampY(999f, 400f, 56f))
    }

    @Test
    fun `fraction to pixels and back round-trips`() {
        val height = 400f
        val bubble = 56f
        assertEquals(0f, IduCarBubbleGeometry.fractionToY(0f, height, bubble))
        assertEquals(172f, IduCarBubbleGeometry.fractionToY(0.5f, height, bubble))
        assertEquals(344f, IduCarBubbleGeometry.fractionToY(1f, height, bubble))
        assertEquals(344f, IduCarBubbleGeometry.fractionToY(2f, height, bubble))

        val y = IduCarBubbleGeometry.fractionToY(
            IduCarBubbleGeometry.DEFAULT_Y_FRACTION,
            height,
            bubble,
        )
        assertEquals(
            IduCarBubbleGeometry.DEFAULT_Y_FRACTION,
            IduCarBubbleGeometry.yToFraction(y, height, bubble),
            0.0001f,
        )
    }

    @Test
    fun `a zero travel range does not divide by zero`() {
        assertEquals(0f, IduCarBubbleGeometry.fractionToY(0.7f, 56f, 56f))
        assertEquals(0f, IduCarBubbleGeometry.yToFraction(30f, 56f, 56f))
    }
}
