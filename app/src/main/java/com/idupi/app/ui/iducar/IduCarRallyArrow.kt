package com.idupi.app.ui.iducar

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.idupi.app.data.vehicle.nav.IduCarManeuver
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * R9c: the rally maneuver arrow. One shared bold rounded stroke and a filled,
 * slightly rounded arrowhead, drawn only with Canvas and no assets.
 *
 * The geometry lives in [IduCarManeuverGeometry], a pure helper, so every
 * maneuver can be unit-tested outside Compose. The arrow is shown inside the
 * top media pill next to the distance and the street.
 */
@Composable
internal fun IduCarManeuverArrow(
    maneuver: IduCarManeuver,
    roundaboutExit: Int?,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        drawRallyManeuver(maneuver = maneuver, roundaboutExit = roundaboutExit, color = color)
    }
}

/** One point in the normalized [0,1] box the arrow is drawn in. */
internal data class IduCarManeuverPoint(val x: Float, val y: Float)

/** One stroked polyline. [alpha] fades the secondary branches (fork, merge lane). */
internal data class IduCarManeuverLine(
    val points: List<IduCarManeuverPoint>,
    val alpha: Float = 1f,
)

/** A stroked circle in the normalized box, used by roundabout and arrival. */
internal data class IduCarManeuverCircle(
    val center: IduCarManeuverPoint,
    val radius: Float,
    val strokeScale: Float = 1f,
)

internal data class IduCarManeuverArrowhead(
    val tip: IduCarManeuverPoint,
    /** Unit vector the head points along, in screen coordinates (y grows down). */
    val direction: IduCarManeuverPoint,
)

internal data class IduCarManeuverLabel(
    val text: String,
    val center: IduCarManeuverPoint,
    /** Text size as a fraction of the arrow side. */
    val size: Float = 0.24f,
)

internal data class IduCarManeuverDrawing(
    val lines: List<IduCarManeuverLine>,
    val circles: List<IduCarManeuverCircle> = emptyList(),
    /** Filled discs: the arrival pin's centre. */
    val dots: List<IduCarManeuverCircle> = emptyList(),
    val arrowhead: IduCarManeuverArrowhead? = null,
    val label: IduCarManeuverLabel? = null,
)

/**
 * Pure geometry for every maneuver. All points are normalized to a square
 * [0,1] box whose bottom is the incoming road, so the same drawing scales to
 * the pill's small arrow and to any preview.
 */
internal object IduCarManeuverGeometry {

    /** Shared stroke width as a fraction of the arrow side. */
    const val STROKE = 0.135f

    /** Filled head length and half width, as fractions of the arrow side. */
    const val HEAD_LENGTH = 0.20f
    const val HEAD_HALF_WIDTH = 0.125f

    const val HEAD_ROUNDING = 0.35f

    /**
     * R9f: length of the final leg from the elbow to the head tip. Long enough
     * that a left/right turn reads like "->" at a glance, with the head tip
     * still inside the normalized box.
     */
    const val TURN_LEG = 0.46f

    fun drawing(maneuver: IduCarManeuver, roundaboutExit: Int?): IduCarManeuverDrawing =
        when (maneuver) {
            IduCarManeuver.STRAIGHT -> straight()
            IduCarManeuver.SLIGHT_LEFT -> turn(isLeft = true, degrees = 42f)
            IduCarManeuver.LEFT -> turn(isLeft = true, degrees = 90f)
            IduCarManeuver.SHARP_LEFT -> turn(isLeft = true, degrees = 140f)
            IduCarManeuver.SLIGHT_RIGHT -> turn(isLeft = false, degrees = 42f)
            IduCarManeuver.RIGHT -> turn(isLeft = false, degrees = 90f)
            IduCarManeuver.SHARP_RIGHT -> turn(isLeft = false, degrees = 140f)
            IduCarManeuver.U_TURN -> uTurn()
            IduCarManeuver.ROUNDABOUT -> roundabout(roundaboutExit)
            IduCarManeuver.MERGE -> merge()
            IduCarManeuver.FORK_LEFT -> fork(isLeft = true)
            IduCarManeuver.FORK_RIGHT -> fork(isLeft = false)
            IduCarManeuver.ARRIVE -> arrive()
            IduCarManeuver.UNKNOWN -> unknown()
        }

    private fun point(x: Float, y: Float) = IduCarManeuverPoint(x, y)

    private fun unit(x: Float, y: Float): IduCarManeuverPoint {
        val length = kotlin.math.sqrt(x * x + y * y)
        return if (length > 0f) point(x / length, y / length) else point(0f, -1f)
    }

    private fun offset(
        origin: IduCarManeuverPoint,
        direction: IduCarManeuverPoint,
        distance: Float,
    ) = point(origin.x + direction.x * distance, origin.y + direction.y * distance)

    private fun quadratic(
        start: IduCarManeuverPoint,
        control: IduCarManeuverPoint,
        end: IduCarManeuverPoint,
        steps: Int = 16,
    ): List<IduCarManeuverPoint> = (0..steps).map { index ->
        val t = index.toFloat() / steps
        val u = 1f - t
        point(
            x = u * u * start.x + 2f * u * t * control.x + t * t * end.x,
            y = u * u * start.y + 2f * u * t * control.y + t * t * end.y,
        )
    }

    private fun arc(
        center: IduCarManeuverPoint,
        radius: Float,
        startDegrees: Float,
        sweepDegrees: Float,
        steps: Int = 24,
    ): List<IduCarManeuverPoint> = (0..steps).map { index ->
        val degrees = startDegrees + sweepDegrees * index / steps
        val radians = degrees * PI.toFloat() / 180f
        point(
            x = center.x + radius * cos(radians),
            y = center.y + radius * sin(radians),
        )
    }

    private fun straight(): IduCarManeuverDrawing {
        val base = point(0.5f, 0.30f)
        return IduCarManeuverDrawing(
            lines = listOf(IduCarManeuverLine(listOf(point(0.5f, 0.96f), base))),
            arrowhead = IduCarManeuverArrowhead(
                tip = point(0.5f, 0.10f),
                direction = point(0f, -1f),
            ),
        )
    }

    /**
     * Slight turns curve out of the stem; normal turns make a square elbow so
     * the head reads horizontally; sharp turns hook back down. The angle is
     * the turn's rotation from "straight up", so 42/90/140 draw three clearly
     * different shapes. R9f keeps one long final leg for every variant, so the
     * turn direction is obvious even in the small media-pill arrow.
     */
    private fun turn(isLeft: Boolean, degrees: Float): IduCarManeuverDrawing {
        val sign = if (isLeft) -1f else 1f
        val radians = degrees * PI.toFloat() / 180f
        val direction = point(sign * sin(radians), -cos(radians))
        val bottom = point(0.5f, 0.96f)
        val pivot = point(0.5f, if (degrees <= 60f) 0.58f else 0.56f)
        val tip = offset(pivot, direction, TURN_LEG)
        val base = offset(tip, direction, -HEAD_LENGTH)

        val stem = if (degrees <= 60f) {
            // Curved shaft; the control at the pivot makes the shaft meet the
            // head along its own direction.
            quadratic(bottom, control = pivot, end = base)
        } else {
            // Vertical stem and a rounded elbow at the pivot, then one long
            // final leg along the head's direction (square for a normal turn,
            // hooking back down for a sharp one).
            listOf(bottom, pivot, base)
        }

        return IduCarManeuverDrawing(
            lines = listOf(IduCarManeuverLine(stem)),
            arrowhead = IduCarManeuverArrowhead(tip = tip, direction = direction),
        )
    }

    private fun uTurn(): IduCarManeuverDrawing {
        val up = point(0.5f, 0.52f)
        val loop = arc(
            center = point(0.34f, 0.52f),
            radius = 0.16f,
            startDegrees = 0f,
            sweepDegrees = -180f,
        )
        val tail = point(0.18f, 0.72f)
        return IduCarManeuverDrawing(
            lines = listOf(
                IduCarManeuverLine(listOf(point(0.5f, 0.96f), up) + loop + listOf(tail)),
            ),
            arrowhead = IduCarManeuverArrowhead(
                tip = point(0.18f, 0.92f),
                direction = point(0f, 1f),
            ),
        )
    }

    private fun roundabout(exit: Int?): IduCarManeuverDrawing {
        val center = point(0.5f, 0.50f)
        val radius = 0.23f
        val direction = point(0.7071f, -0.7071f)
        val edge = offset(center, direction, radius)
        val tip = offset(center, direction, 0.52f)
        val base = offset(tip, direction, -HEAD_LENGTH)
        return IduCarManeuverDrawing(
            lines = listOf(
                IduCarManeuverLine(listOf(point(0.5f, 0.96f), point(0.5f, 0.73f))),
                IduCarManeuverLine(listOf(edge, base)),
            ),
            circles = listOf(IduCarManeuverCircle(center = center, radius = radius)),
            arrowhead = IduCarManeuverArrowhead(tip = tip, direction = direction),
            label = exit?.let {
                IduCarManeuverLabel(text = it.toString(), center = center, size = 0.24f)
            },
        )
    }

    private fun merge(): IduCarManeuverDrawing {
        val start = point(0.27f, 0.96f)
        val control = point(0.34f, 0.56f)
        val tip = point(0.72f, 0.16f)
        val direction = unit(tip.x - control.x, tip.y - control.y)
        val base = offset(tip, direction, -HEAD_LENGTH)
        return IduCarManeuverDrawing(
            lines = listOf(
                IduCarManeuverLine(
                    points = listOf(point(0.75f, 0.96f), point(0.75f, 0.10f)),
                    alpha = 0.38f,
                ),
                IduCarManeuverLine(quadratic(start, control, base)),
            ),
            arrowhead = IduCarManeuverArrowhead(tip = tip, direction = direction),
        )
    }

    private fun fork(isLeft: Boolean): IduCarManeuverDrawing {
        val bottom = point(0.5f, 0.96f)
        val split = point(0.5f, 0.56f)
        val chosen = if (isLeft) point(0.18f, 0.14f) else point(0.82f, 0.14f)
        val other = if (isLeft) point(0.82f, 0.14f) else point(0.18f, 0.14f)
        val direction = unit(chosen.x - split.x, chosen.y - split.y)
        val base = offset(chosen, direction, -HEAD_LENGTH)
        return IduCarManeuverDrawing(
            lines = listOf(
                IduCarManeuverLine(listOf(bottom, split, other), alpha = 0.32f),
                IduCarManeuverLine(listOf(bottom, split, base)),
            ),
            arrowhead = IduCarManeuverArrowhead(tip = chosen, direction = direction),
        )
    }

    /** A destination pin: ring, tapered tail and a filled centre. */
    private fun arrive(): IduCarManeuverDrawing {
        val center = point(0.5f, 0.34f)
        val radius = 0.21f
        val tangent = 0.1485f
        val left = point(center.x - tangent, center.y + tangent)
        val right = point(center.x + tangent, center.y + tangent)
        return IduCarManeuverDrawing(
            lines = listOf(
                IduCarManeuverLine(listOf(left, point(0.5f, 0.94f), right)),
            ),
            circles = listOf(IduCarManeuverCircle(center = center, radius = radius)),
            dots = listOf(IduCarManeuverCircle(center = center, radius = 0.085f)),
        )
    }

    private fun unknown(): IduCarManeuverDrawing {
        val center = point(0.5f, 0.5f)
        return IduCarManeuverDrawing(
            lines = emptyList(),
            circles = listOf(IduCarManeuverCircle(center = center, radius = 0.30f)),
            label = IduCarManeuverLabel(text = "?", center = center, size = 0.32f),
        )
    }
}

private fun DrawScope.drawRallyManeuver(
    maneuver: IduCarManeuver,
    roundaboutExit: Int?,
    color: Color,
) {
    val side = min(size.width, size.height)
    val originX = (size.width - side) / 2f
    val originY = (size.height - side) / 2f
    val stroke = side * IduCarManeuverGeometry.STROKE
    val drawing = IduCarManeuverGeometry.drawing(maneuver, roundaboutExit)

    fun at(point: IduCarManeuverPoint): Offset =
        Offset(originX + point.x * side, originY + point.y * side)

    drawing.lines.forEach { line ->
        if (line.points.size < 2) return@forEach
        val path = Path().apply {
            line.points.forEachIndexed { index, point ->
                val offset = at(point)
                if (index == 0) moveTo(offset.x, offset.y) else lineTo(offset.x, offset.y)
            }
        }
        drawPath(
            path = path,
            color = color.copy(alpha = color.alpha * line.alpha),
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }

    drawing.circles.forEach { circle ->
        drawCircle(
            color = color,
            radius = circle.radius * side,
            center = at(circle.center),
            style = Stroke(width = stroke * circle.strokeScale),
        )
    }

    drawing.dots.forEach { dot ->
        drawCircle(
            color = color,
            radius = dot.radius * side,
            center = at(dot.center),
        )
    }

    drawing.arrowhead?.let { head ->
        val tip = at(head.tip)
        val direction = Offset(head.direction.x, head.direction.y)
        val base = tip - direction * (side * IduCarManeuverGeometry.HEAD_LENGTH)
        val normal = Offset(-direction.y, direction.x) *
            (side * IduCarManeuverGeometry.HEAD_HALF_WIDTH)
        val path = Path().apply {
            moveTo(tip.x, tip.y)
            lineTo(base.x + normal.x, base.y + normal.y)
            lineTo(base.x - normal.x, base.y - normal.y)
            close()
        }
        drawPath(path = path, color = color)
        // A thin round outline rounds the triangle's corners, so the filled
        // head belongs to the same bold rounded family as the stroke.
        drawPath(
            path = path,
            color = color,
            style = Stroke(
                width = stroke * IduCarManeuverGeometry.HEAD_ROUNDING,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            ),
        )
    }

    drawing.label?.let { label ->
        val paint = Paint()
        paint.isAntiAlias = true
        paint.color = color.toArgb()
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        paint.textSize = label.size * side
        val center = at(label.center)
        drawContext.canvas.nativeCanvas.drawText(
            label.text,
            center.x,
            center.y + paint.textSize * 0.36f,
            paint,
        )
    }
}

// --- Previews ---------------------------------------------------------------

@Preview(name = "Maneuver gallery", widthDp = 480, heightDp = 240, showBackground = true)
@Composable
private fun IduCarManeuverGalleryPreview() {
    val palette = cockpitPalette(nightMode = true)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.bg)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        IduCarManeuver.entries.chunked(7).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { maneuver ->
                    Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                        IduCarManeuverArrow(
                            maneuver = maneuver,
                            roundaboutExit = if (maneuver == IduCarManeuver.ROUNDABOUT) 3 else null,
                            color = palette.accent,
                            modifier = Modifier.size(48.dp),
                        )
                        Text(
                            text = maneuver.name.take(8),
                            color = palette.textSecondary,
                            fontSize = 8.sp,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
