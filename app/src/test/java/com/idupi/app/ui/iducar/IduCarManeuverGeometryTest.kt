package com.idupi.app.ui.iducar

import com.idupi.app.data.vehicle.nav.IduCarManeuver
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarManeuverGeometryTest {

    private fun drawing(maneuver: IduCarManeuver, roundaboutExit: Int? = null) =
        IduCarManeuverGeometry.drawing(maneuver, roundaboutExit)

    @Test
    fun `every maneuver keeps its geometry inside the normalized box`() {
        IduCarManeuver.entries.forEach { maneuver ->
            val drawing = drawing(maneuver, roundaboutExit = 3)
            drawing.lines.flatMap { it.points }.forEach { point ->
                assertTrue("$maneuver x out of box: ${point.x}", point.x in -0.001f..1.001f)
                assertTrue("$maneuver y out of box: ${point.y}", point.y in -0.001f..1.001f)
            }
            drawing.arrowhead?.let { head ->
                assertTrue(head.tip.x in 0f..1f && head.tip.y in 0f..1f)
                assertEquals(
                    1f,
                    head.direction.x * head.direction.x + head.direction.y * head.direction.y,
                    1e-3f,
                )
            }
            drawing.circles.forEach { circle ->
                assertTrue(circle.center.x - circle.radius >= -0.001f)
                assertTrue(circle.center.x + circle.radius <= 1.001f)
                assertTrue(circle.center.y - circle.radius >= -0.001f)
                assertTrue(circle.center.y + circle.radius <= 1.001f)
            }
        }
    }

    @Test
    fun `straight points up from the bottom of the box`() {
        val drawing = drawing(IduCarManeuver.STRAIGHT)

        val head = requireNotNull(drawing.arrowhead)
        assertEquals(0.5f, head.tip.x, 1e-3f)
        assertTrue("head must sit in the top half", head.tip.y < 0.2f)
        assertTrue("head must point up", head.direction.y < -0.99f)
        val start = drawing.lines.single().points.first()
        assertTrue("shaft must start at the incoming road", start.y > 0.9f)
    }

    @Test
    fun `left and right turns mirror each other`() {
        val left = requireNotNull(drawing(IduCarManeuver.LEFT).arrowhead)
        val right = requireNotNull(drawing(IduCarManeuver.RIGHT).arrowhead)

        assertTrue(left.tip.x < 0.5f)
        assertTrue(right.tip.x > 0.5f)
        assertEquals(1f - left.tip.x, right.tip.x, 1e-3f)
        assertEquals(-left.direction.x, right.direction.x, 1e-3f)
        assertEquals(left.direction.y, right.direction.y, 1e-3f)
    }

    @Test
    fun `left and right turns draw a long horizontal final leg`() {
        val left = drawing(IduCarManeuver.LEFT)
        val right = drawing(IduCarManeuver.RIGHT)
        val leftTip = requireNotNull(left.arrowhead).tip
        val rightTip = requireNotNull(right.arrowhead).tip
        val leftReach = abs(leftTip.x - 0.5f)
        val rightReach = abs(rightTip.x - 0.5f)

        // The final leg plus head must span at least 0.45 of the box, so the
        // turn reads like "->" even at the media-pill size.
        assertTrue("left final leg is too short: $leftReach", leftReach >= 0.45f)
        assertTrue("right final leg is too short: $rightReach", rightReach >= 0.45f)
        assertEquals(leftReach, rightReach, 1e-3f)
        // The vertical stem joins the long leg at the centre line.
        assertTrue(
            "left stem must stay on the centre line",
            left.lines.single().points.any { abs(it.x - 0.5f) < 1e-3f && it.y < 0.7f },
        )
        assertTrue(
            "right stem must stay on the centre line",
            right.lines.single().points.any { abs(it.x - 0.5f) < 1e-3f && it.y < 0.7f },
        )
    }

    @Test
    fun `every turn variant keeps a long final leg inside the box`() {
        listOf(
            IduCarManeuver.SLIGHT_LEFT,
            IduCarManeuver.LEFT,
            IduCarManeuver.SHARP_LEFT,
            IduCarManeuver.SLIGHT_RIGHT,
            IduCarManeuver.RIGHT,
            IduCarManeuver.SHARP_RIGHT,
        ).forEach { maneuver ->
            val head = requireNotNull(drawing(maneuver).arrowhead)
            val reach = abs(head.tip.x - 0.5f)
            assertTrue("$maneuver barely leaves the centre: $reach", reach > 0.15f)
            assertEquals(
                1f,
                head.direction.x * head.direction.x + head.direction.y * head.direction.y,
                1e-3f,
            )
        }
        assertTrue(IduCarManeuverGeometry.TURN_LEG in 0.44f..0.50f)
        assertEquals(
            IduCarManeuverGeometry.TURN_LEG,
            abs(requireNotNull(drawing(IduCarManeuver.LEFT).arrowhead).tip.x - 0.5f),
            1e-3f,
        )
    }

    @Test
    fun `slight normal and sharp turns read as three different angles`() {
        val slight = requireNotNull(drawing(IduCarManeuver.SLIGHT_LEFT).arrowhead)
        val normal = requireNotNull(drawing(IduCarManeuver.LEFT).arrowhead)
        val sharp = requireNotNull(drawing(IduCarManeuver.SHARP_LEFT).arrowhead)

        assertTrue("slight turn still moves mostly up", slight.direction.y < -0.6f)
        assertTrue("normal turn points sideways", abs(normal.direction.y) < 0.05f)
        assertTrue("sharp turn hooks back down", sharp.direction.y > 0.6f)
    }

    @Test
    fun `u-turn loops around and points back down`() {
        val drawing = drawing(IduCarManeuver.U_TURN)

        val head = requireNotNull(drawing.arrowhead)
        assertTrue("the head must end low", head.tip.y > 0.85f)
        assertTrue("the head must point down", head.direction.y > 0.99f)
        val points = drawing.lines.single().points
        assertTrue("the shaft must arc above the head", points.minOf { it.y } < 0.45f)
    }

    @Test
    fun `roundabout draws the ring and the exit number`() {
        val withExit = drawing(IduCarManeuver.ROUNDABOUT, roundaboutExit = 3)
        assertEquals(1, withExit.circles.size)
        assertEquals("3", requireNotNull(withExit.label).text)
        assertNotNull(withExit.arrowhead)

        assertNull(drawing(IduCarManeuver.ROUNDABOUT, roundaboutExit = null).label)
    }

    @Test
    fun `merge keeps a faint lane and points up-right`() {
        val drawing = drawing(IduCarManeuver.MERGE)

        assertEquals(2, drawing.lines.size)
        assertTrue("one branch must fade", drawing.lines.any { it.alpha < 1f })
        val head = requireNotNull(drawing.arrowhead)
        assertTrue(head.tip.x > 0.5f)
        assertTrue(head.tip.y < 0.3f)
    }

    @Test
    fun `forks mirror and fade the branch not taken`() {
        val left = drawing(IduCarManeuver.FORK_LEFT)
        val right = drawing(IduCarManeuver.FORK_RIGHT)

        val leftHead = requireNotNull(left.arrowhead)
        val rightHead = requireNotNull(right.arrowhead)
        assertTrue(leftHead.tip.x < 0.5f)
        assertTrue(rightHead.tip.x > 0.5f)
        assertEquals(1f - leftHead.tip.x, rightHead.tip.x, 1e-3f)
        assertTrue(left.lines.any { it.alpha < 1f })
        assertTrue(right.lines.any { it.alpha < 1f })
    }

    @Test
    fun `arrive draws a destination pin with a filled centre`() {
        val drawing = drawing(IduCarManeuver.ARRIVE)

        assertNull("arrival is a pin, not an arrow", drawing.arrowhead)
        assertEquals(1, drawing.circles.size)
        assertEquals(1, drawing.dots.size)
        assertTrue("the pin tail must reach the bottom", drawing.lines.single().points.any { it.y > 0.9f })
    }

    @Test
    fun `unknown fallback still shows a question mark`() {
        val drawing = drawing(IduCarManeuver.UNKNOWN)

        assertEquals("?", requireNotNull(drawing.label).text)
        assertEquals(1, drawing.circles.size)
    }

    @Test
    fun `the shared stroke and head keep readable proportions`() {
        assertTrue(IduCarManeuverGeometry.STROKE in 0.10f..0.18f)
        assertTrue(IduCarManeuverGeometry.HEAD_LENGTH in 0.16f..0.26f)
        assertTrue(
            IduCarManeuverGeometry.HEAD_HALF_WIDTH < IduCarManeuverGeometry.HEAD_LENGTH,
        )
        assertTrue(IduCarManeuverGeometry.TURN_LEG > IduCarManeuverGeometry.HEAD_LENGTH)
    }
}
