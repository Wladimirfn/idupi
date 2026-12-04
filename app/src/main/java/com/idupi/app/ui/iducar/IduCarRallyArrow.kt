package com.idupi.app.ui.iducar

import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.idupi.app.data.vehicle.nav.IduCarManeuver
import com.idupi.app.data.vehicle.nav.IduCarNavGuidanceBus
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlinx.coroutines.delay

/**
 * The rally-style next-turn card on the stage: a Canvas-drawn maneuver arrow,
 * the distance in large type, the street and the source.
 *
 * It renders nothing while the guidance bus has no reading, and a one-second
 * ticker keeps freshness honest: the bus drops a navigation app reading after
 * [IduCarNavGuidanceBus.APP_FRESH_MS] and falls back to IDUCar's own route.
 *
 * The card is a solid surface on purpose: glass over the 3D stage showed the
 * view edge as a white band in the day theme.
 */
@Composable
internal fun IduCarRallyArrow(
    modifier: Modifier = Modifier,
    palette: CockpitPalette,
    compact: Boolean = false,
) {
    val turn by IduCarNavGuidanceBus.current.collectAsState()

    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000L)
            IduCarNavGuidanceBus.refresh(SystemClock.elapsedRealtime())
        }
    }

    val guidance = turn ?: return
    val distanceText = IduCarNavTextFormatter.distanceText(guidance.distanceMeters)
    val caption = IduCarNavTextFormatter.maneuverCaption(
        maneuver = guidance.maneuver,
        roundaboutExit = guidance.roundaboutExit,
    )
    val sourceCaption = IduCarNavTextFormatter.sourceCaption(guidance.source)
    val urgent = (guidance.distanceMeters ?: Int.MAX_VALUE) < 100
    val detail = guidance.street ?: if (distanceText != null) caption else null
    val description = listOfNotNull(caption, distanceText, guidance.street)
        .joinToString(", ")
    val shape = RoundedCornerShape(IduCarTokens.largeRadius)

    Row(
        modifier = modifier
            .widthIn(max = if (compact) 220.dp else 300.dp)
            .clip(shape)
            .background(palette.surface)
            .border(1.dp, palette.border.copy(alpha = 0.7f), shape)
            .padding(
                horizontal = if (compact) 10.dp else 14.dp,
                vertical = if (compact) 8.dp else 12.dp,
            )
            .semantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp),
    ) {
        Canvas(modifier = Modifier.size(if (compact) 44.dp else 62.dp)) {
            drawRallyManeuver(
                maneuver = guidance.maneuver,
                roundaboutExit = guidance.roundaboutExit,
                color = palette.accent,
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                text = distanceText ?: caption,
                color = if (urgent) palette.warning else palette.textPrimary,
                fontSize = if (compact) 22.sp else 30.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (detail != null) {
                Text(
                    text = detail,
                    color = palette.textPrimary,
                    fontSize = if (compact) 12.sp else 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = sourceCaption,
                color = palette.textSecondary,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Draws one maneuver inside a square box normalized to [0,1]. The incoming
 * stem always comes from the bottom; the turn angle is what separates slight
 * (42°), normal (90°) and sharp (140°) turns, so the three read differently at
 * a glance without an icon library.
 */
private fun DrawScope.drawRallyManeuver(
    maneuver: IduCarManeuver,
    roundaboutExit: Int?,
    color: Color,
) {
    val side = min(size.width, size.height)
    val originX = (size.width - side) / 2f
    val originY = (size.height - side) / 2f
    val stroke = side * 0.14f
    val headLength = side * 0.17f
    val headHalfWidth = side * 0.085f

    fun at(x: Float, y: Float): Offset = Offset(originX + x * side, originY + y * side)

    fun unit(from: Offset, to: Offset): Offset {
        val delta = to - from
        val length = delta.getDistance()
        return if (length > 0f) delta / length else Offset(0f, -1f)
    }

    fun head(tip: Offset, direction: Offset) {
        val dir = unit(Offset.Zero, direction)
        val base = tip - dir * headLength
        val normal = Offset(-dir.y, dir.x) * headHalfWidth
        drawPath(
            path = Path().apply {
                moveTo(tip.x, tip.y)
                lineTo(base.x + normal.x, base.y + normal.y)
                lineTo(base.x - normal.x, base.y - normal.y)
                close()
            },
            color = color,
        )
    }

    fun label(text: String, center: Offset, sizePx: Float) {
        val paint = Paint()
        paint.isAntiAlias = true
        paint.color = color.toArgb()
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        paint.textSize = sizePx
        drawContext.canvas.nativeCanvas.drawText(
            text,
            center.x,
            center.y + paint.textSize * 0.36f,
            paint,
        )
    }

    fun turn(degrees: Float, isLeft: Boolean, smooth: Boolean) {
        val pivot = at(0.5f, 0.58f)
        val bottom = at(0.5f, 0.94f)
        val radians = degrees * PI.toFloat() / 180f
        val direction = if (isLeft) {
            Offset(-sin(radians), -cos(radians))
        } else {
            Offset(sin(radians), -cos(radians))
        }
        val tip = pivot + direction * side * 0.30f
        val base = tip - direction * headLength
        drawPath(
            path = Path().apply {
                moveTo(bottom.x, bottom.y)
                if (smooth) {
                    val elbow = Offset(pivot.x, pivot.y + side * 0.10f)
                    lineTo(elbow.x, elbow.y)
                    quadraticBezierTo(pivot.x, pivot.y, base.x, base.y)
                } else {
                    lineTo(pivot.x, pivot.y)
                    lineTo(base.x, base.y)
                }
            },
            color = color,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        head(tip, direction)
    }

    fun straight() {
        val tip = at(0.5f, 0.16f)
        val direction = Offset(0f, -1f)
        val base = tip - direction * headLength
        drawLine(
            color = color,
            start = at(0.5f, 0.94f),
            end = base,
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        head(tip, direction)
    }

    fun uTurn() {
        val radius = side * 0.12f
        val center = at(0.62f, 0.48f)
        val tailTip = at(0.74f, 0.82f)
        val direction = Offset(0f, 1f)
        val base = tailTip - direction * headLength
        drawPath(
            path = Path().apply {
                moveTo(at(0.5f, 0.94f).x, at(0.5f, 0.94f).y)
                lineTo(at(0.5f, 0.48f).x, at(0.5f, 0.48f).y)
                arcTo(
                    rect = Rect(center, radius),
                    startAngleDegrees = 180f,
                    sweepAngleDegrees = 180f,
                    forceMoveTo = false,
                )
                lineTo(base.x, base.y)
            },
            color = color,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        head(tailTip, direction)
    }

    fun roundabout(exit: Int?) {
        val center = at(0.5f, 0.57f)
        val radius = side * 0.22f
        drawCircle(
            color = color,
            radius = radius,
            center = center,
            style = Stroke(width = stroke * 0.7f),
        )
        val direction = Offset(0.7071f, -0.7071f)
        val tip = center + direction * (radius + side * 0.24f)
        val base = tip - direction * headLength
        drawLine(
            color = color,
            start = center + direction * radius,
            end = base,
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        head(tip, direction)
        if (exit != null) label(exit.toString(), center, side * 0.24f)
    }

    fun merge() {
        drawLine(
            color = color.copy(alpha = 0.4f),
            start = at(0.76f, 0.94f),
            end = at(0.76f, 0.16f),
            strokeWidth = stroke * 0.7f,
            cap = StrokeCap.Round,
        )
        val start = at(0.22f, 0.94f)
        val control = at(0.30f, 0.56f)
        val tip = at(0.66f, 0.30f)
        val direction = unit(control, tip)
        val base = tip - direction * headLength
        drawPath(
            path = Path().apply {
                moveTo(start.x, start.y)
                quadraticBezierTo(control.x, control.y, base.x, base.y)
            },
            color = color,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        head(tip, direction)
    }

    fun fork(isLeft: Boolean) {
        val bottom = at(0.5f, 0.94f)
        val split = at(0.5f, 0.58f)
        val chosen = if (isLeft) at(0.22f, 0.22f) else at(0.78f, 0.22f)
        val other = if (isLeft) at(0.78f, 0.22f) else at(0.22f, 0.22f)
        drawPath(
            path = Path().apply {
                moveTo(bottom.x, bottom.y)
                lineTo(split.x, split.y)
                lineTo(other.x, other.y)
            },
            color = color.copy(alpha = 0.35f),
            style = Stroke(
                width = stroke * 0.8f,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            ),
        )
        val direction = unit(split, chosen)
        val base = chosen - direction * headLength
        drawPath(
            path = Path().apply {
                moveTo(bottom.x, bottom.y)
                lineTo(split.x, split.y)
                lineTo(base.x, base.y)
            },
            color = color,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        head(chosen, direction)
    }

    fun arrive() {
        val poleBottom = at(0.4f, 0.92f)
        val poleTop = at(0.4f, 0.16f)
        drawLine(
            color = color,
            start = poleBottom,
            end = poleTop,
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawPath(
            path = Path().apply {
                moveTo(poleTop.x, poleTop.y)
                lineTo(at(0.78f, 0.28f).x, at(0.78f, 0.28f).y)
                lineTo(poleTop.x, at(0.4f, 0.42f).y)
                close()
            },
            color = color,
        )
    }

    when (maneuver) {
        IduCarManeuver.STRAIGHT -> straight()
        IduCarManeuver.SLIGHT_LEFT -> turn(degrees = 42f, isLeft = true, smooth = true)
        IduCarManeuver.LEFT -> turn(degrees = 90f, isLeft = true, smooth = false)
        IduCarManeuver.SHARP_LEFT -> turn(degrees = 140f, isLeft = true, smooth = false)
        IduCarManeuver.SLIGHT_RIGHT -> turn(degrees = 42f, isLeft = false, smooth = true)
        IduCarManeuver.RIGHT -> turn(degrees = 90f, isLeft = false, smooth = false)
        IduCarManeuver.SHARP_RIGHT -> turn(degrees = 140f, isLeft = false, smooth = false)
        IduCarManeuver.U_TURN -> uTurn()
        IduCarManeuver.ROUNDABOUT -> roundabout(roundaboutExit)
        IduCarManeuver.MERGE -> merge()
        IduCarManeuver.FORK_LEFT -> fork(isLeft = true)
        IduCarManeuver.FORK_RIGHT -> fork(isLeft = false)
        IduCarManeuver.ARRIVE -> arrive()
        IduCarManeuver.UNKNOWN -> {
            val center = at(0.5f, 0.5f)
            drawCircle(
                color = color,
                radius = side * 0.30f,
                center = center,
                style = Stroke(width = stroke * 0.8f),
            )
            label("?", center, side * 0.32f)
        }
    }
}
