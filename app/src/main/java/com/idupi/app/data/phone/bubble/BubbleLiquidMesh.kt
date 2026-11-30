package com.idupi.app.data.phone.bubble

import kotlin.math.abs
import kotlin.math.sqrt

internal data class LiquidPanelRect(val left: Float, val top: Float, val width: Float, val height: Float)
internal data class LiquidAnchor(val x: Float, val y: Float, val radius: Float)

/** A rectangular mesh narrows toward the nearest side of the actual bubble. */
internal class BubbleLiquidMesh(
    private val panel: LiquidPanelRect,
    private val anchor: LiquidAnchor,
    val columns: Int = 16,
    val rows: Int = 24,
) {
    private val dx = (anchor.x - panel.left - panel.width / 2f) / panel.width
    private val dy = (anchor.y - panel.top - panel.height / 2f) / panel.height
    private val horizontal = abs(dx) >= abs(dy)
    private val towardLowEdge = (if (horizontal) dx else dy) <= 0f
    val vertexValueCount = (columns + 1) * (rows + 1) * 2

    private val disk = FloatArray(vertexValueCount).also { points ->
        for (row in 0..rows) for (column in 0..columns) {
            val u = 2f * column / columns - 1f
            val v = 2f * row / rows - 1f
            val i = (row * (columns + 1) + column) * 2
            // Square-to-disk mapping keeps even the corners inside the meniscus.
            points[i] = anchor.x + anchor.radius * u * sqrt(1f - v * v / 2f)
            points[i + 1] = anchor.y + anchor.radius * v * sqrt(1f - u * u / 2f)
        }
    }

    /** 0 is the expanded frame; 1 is the bubble. Opening reverses the same mesh. */
    fun write(progress: Float, vertices: FloatArray) {
        val t = progress.coerceIn(0f, 1f)
        val travel = t * t * (3f - 2f * t)
        var i = 0
        for (row in 0..rows) for (column in 0..columns) {
            val u = column.toFloat() / columns
            val v = row.toFloat() / rows
            val axis = if (horizontal) u else v
            val depth = if (towardLowEdge) axis else 1f - axis
            // The S-shaped neck rolls inward instead of folding on a straight diagonal.
            val curvedDepth = depth * depth * (3f - 2f * depth)
            val neck = (travel + 1.9f * travel * (1f - travel) * (0.5f - curvedDepth))
                .coerceIn(0f, 1f)
            vertices[i] = lerp(panel.left + panel.width * u, disk[i], if (horizontal) travel else neck)
            vertices[i + 1] = lerp(panel.top + panel.height * v, disk[i + 1], if (horizontal) neck else travel)
            i += 2
        }
    }

    private fun lerp(start: Float, end: Float, t: Float): Float = start + (end - start) * t
}
