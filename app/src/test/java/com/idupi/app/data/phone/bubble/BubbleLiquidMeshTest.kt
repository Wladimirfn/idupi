package com.idupi.app.data.phone.bubble

import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BubbleLiquidMeshTest {
    private val frame = LiquidPanelRect(120f, 90f, 800f, 1050f)

    @Test
    fun `the open mesh matches the window and every closed boundary point lands on the actual bubble`() {
        for (anchor in listOf(
            LiquidAnchor(35f, 240f, 32f),
            LiquidAnchor(1000f, 620f, 34f),
            LiquidAnchor(520f, 30f, 32f),
            LiquidAnchor(510f, 1280f, 32f),
        )) {
            val mesh = BubbleLiquidMesh(frame, anchor)
            val open = FloatArray(mesh.vertexValueCount)
            val closed = FloatArray(mesh.vertexValueCount)
            mesh.write(0f, open)
            mesh.write(1f, closed)
            assertEquals(frame.left, open[0], 0.001f)
            assertEquals(frame.top, open[1], 0.001f)
            assertEquals(frame.left + frame.width, open[open.size - 2], 0.001f)
            assertEquals(frame.top + frame.height, open.last(), 0.001f)
            for (row in 0..mesh.rows) for (column in 0..mesh.columns) {
                val i = (row * (mesh.columns + 1) + column) * 2
                val distance = hypot(closed[i] - anchor.x, closed[i + 1] - anchor.y)
                assertTrue(distance <= anchor.radius + 0.001f)
                if (row == 0 || row == mesh.rows || column == 0 || column == mesh.columns) {
                    assertEquals(anchor.radius, distance, 0.001f)
                }
            }
        }
    }

    @Test
    fun `the side nearest the bubble narrows sooner than the far side`() {
        for (anchor in listOf(LiquidAnchor(32f, 330f, 30f), LiquidAnchor(1040f, 330f, 30f))) {
            val mesh = BubbleLiquidMesh(frame, anchor)
            val vertices = FloatArray(mesh.vertexValueCount)
            mesh.write(0.47f, vertices)
            val leftHeight = vertices[mesh.rows * (mesh.columns + 1) * 2 + 1] - vertices[1]
            val rightHeight = vertices.last() - vertices[mesh.columns * 2 + 1]
            assertTrue(if (anchor.x < frame.left) leftHeight < rightHeight else rightHeight < leftHeight)
            assertTrue(vertices.all(Float::isFinite))
        }
    }
}
