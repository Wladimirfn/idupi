package com.idupi.app.data.vehicle

import kotlinx.serialization.Serializable

/** Edge the immersive web bubble snaps to. */
@Serializable
enum class IduCarBubbleEdge {
    LEFT,
    RIGHT,
}

/**
 * Pure geometry for the draggable immersive bubble (T4i).
 *
 * The persisted position is an edge plus a vertical fraction, so it survives
 * resolution and orientation changes: the bubble always hugs its edge and keeps
 * the same relative height inside the surface.
 */
object IduCarBubbleGeometry {

    /** Right edge, slightly above the middle: clears YouTube's top search and
     * its bottom player controls. */
    const val DEFAULT_Y_FRACTION = 0.45f

    fun edgeToX(edge: IduCarBubbleEdge, containerWidthPx: Float, bubbleWidthPx: Float): Float =
        when (edge) {
            IduCarBubbleEdge.LEFT -> 0f
            IduCarBubbleEdge.RIGHT -> maxX(containerWidthPx, bubbleWidthPx)
        }

    /** Nearest edge by the bubble's horizontal center. */
    fun snapEdge(centerXPx: Float, containerWidthPx: Float): IduCarBubbleEdge =
        if (centerXPx < containerWidthPx / 2f) IduCarBubbleEdge.LEFT else IduCarBubbleEdge.RIGHT

    fun clampX(xPx: Float, containerWidthPx: Float, bubbleWidthPx: Float): Float =
        xPx.coerceIn(0f, maxX(containerWidthPx, bubbleWidthPx))

    fun clampY(yPx: Float, containerHeightPx: Float, bubbleHeightPx: Float): Float =
        yPx.coerceIn(0f, maxY(containerHeightPx, bubbleHeightPx))

    /** Fraction 0 = top, 1 = bottom, over the usable travel range. */
    fun fractionToY(fraction: Float, containerHeightPx: Float, bubbleHeightPx: Float): Float =
        fraction.coerceIn(0f, 1f) * maxY(containerHeightPx, bubbleHeightPx)

    /** Inverse of [fractionToY]; a zero travel range maps to 0. */
    fun yToFraction(yPx: Float, containerHeightPx: Float, bubbleHeightPx: Float): Float {
        val range = maxY(containerHeightPx, bubbleHeightPx)
        return if (range <= 0f) 0f else (yPx / range).coerceIn(0f, 1f)
    }

    private fun maxX(containerWidthPx: Float, bubbleWidthPx: Float): Float =
        (containerWidthPx - bubbleWidthPx).coerceAtLeast(0f)

    private fun maxY(containerHeightPx: Float, bubbleHeightPx: Float): Float =
        (containerHeightPx - bubbleHeightPx).coerceAtLeast(0f)
}
