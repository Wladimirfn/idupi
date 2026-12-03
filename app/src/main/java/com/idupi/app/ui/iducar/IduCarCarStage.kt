package com.idupi.app.ui.iducar

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.idupi.app.data.vehicle.IduCarCarHealth
import com.idupi.app.data.vehicle.IduCarCarSeverity
import com.idupi.app.data.vehicle.IduCarCarZone
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * A3 hero: our own stylised side-view city hatchback (Suzuki Celerio-like) drawn
 * with Paths. The wheels spin with the bus speed, the body idles when parked,
 * the headlights glow at night and the fixed anchors pulse per
 * [IduCarCarHealth].
 *
 * A5 seam: when [modelRenderer] is non-null it replaces the Canvas car entirely
 * and receives the same health and speed.
 */
@Composable
internal fun IduCarCarStage(
    modifier: Modifier = Modifier,
    palette: CockpitPalette,
    health: IduCarCarHealth,
    speedKmh: Float?,
    nightMode: Boolean,
    modelRenderer: (@Composable (IduCarCarHealth, Float?) -> Unit)? = null,
) {
    if (modelRenderer != null) {
        androidx.compose.foundation.layout.Box(modifier = modifier) {
            modelRenderer(health, speedKmh)
        }
        return
    }

    val idle = rememberInfiniteTransition(label = "car_idle")
    val breathing by idle.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4_000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "car_breathing",
    )
    val pulse by idle.animateFloat(
        initialValue = 0.85f,
        targetValue = 1.18f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1_400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "car_alert_pulse",
    )

    var wheelAngle by remember { mutableFloatStateOf(0f) }
    val currentSpeed by rememberUpdatedState(speedKmh)
    LaunchedEffect(Unit) {
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val seconds = ((now - last) / 1_000_000_000.0).toFloat().coerceIn(0f, 0.1f)
            last = now
            val kmh = (currentSpeed ?: 0f).takeIf { !it.isNaN() }?.coerceIn(0f, 240f) ?: 0f
            // A 0.29 m wheel: revolutions/s = v / circumference.
            val revolutionsPerSecond = (kmh / 3.6f) / (2f * PI.toFloat() * 0.29f)
            wheelAngle = (wheelAngle + revolutionsPerSecond * 360f * seconds) % 360f
        }
    }

    val moving = (speedKmh ?: 0f) > 1f
    Canvas(modifier = modifier) {
        drawCar(
            palette = palette,
            health = health,
            breathing = breathing,
            pulse = pulse,
            wheelAngle = wheelAngle,
            moving = moving,
            nightMode = nightMode,
        )
    }
}

private fun DrawScope.drawCar(
    palette: CockpitPalette,
    health: IduCarCarHealth,
    breathing: Float,
    pulse: Float,
    wheelAngle: Float,
    moving: Boolean,
    nightMode: Boolean,
) {
    if (size.width < 40f || size.height < 30f) return

    val carWidth = minOf(size.width * 0.90f, size.height * 1.95f)
    val carHeight = carWidth / 2.15f
    val left = (size.width - carWidth) / 2f
    val baseTop = (size.height - carHeight) / 2f
    val bob = if (moving) 0f else breathing * 1.6.dp.toPx()
    val top = baseTop + bob

    fun x(fraction: Float) = left + fraction * carWidth
    fun y(fraction: Float) = top + fraction * carHeight
    fun point(fx: Float, fy: Float) = Offset(x(fx), y(fy))

    val wheelRadius = carHeight * 0.20f
    val rearWheel = Offset(x(0.24f), y(0.72f))
    val frontWheel = Offset(x(0.74f), y(0.72f))

    // Breathing shadow.
    val shadowAlpha = if (moving) 0.20f else 0.14f + breathing * 0.10f
    drawOval(
        color = Color.Black.copy(alpha = shadowAlpha),
        topLeft = Offset(x(0.08f), y(0.78f)),
        size = androidx.compose.ui.geometry.Size(carWidth * 0.84f, carHeight * 0.10f),
    )

    // Wheels first so the body arches overlap them.
    drawWheel(
        center = rearWheel,
        radius = wheelRadius,
        angle = wheelAngle,
        palette = palette,
    )
    drawWheel(
        center = frontWheel,
        radius = wheelRadius,
        angle = wheelAngle,
        palette = palette,
    )

    val body = Path().apply {
        moveTo(x(0.03f), y(0.62f))
        lineTo(x(0.02f), y(0.43f))
        cubicTo(x(0.02f), y(0.36f), x(0.05f), y(0.33f), x(0.10f), y(0.32f))
        lineTo(x(0.22f), y(0.30f))
        lineTo(x(0.31f), y(0.10f))
        cubicTo(x(0.34f), y(0.05f), x(0.40f), y(0.03f), x(0.48f), y(0.03f))
        lineTo(x(0.62f), y(0.06f))
        cubicTo(x(0.70f), y(0.09f), x(0.74f), y(0.14f), x(0.78f), y(0.22f))
        lineTo(x(0.90f), y(0.26f))
        cubicTo(x(0.97f), y(0.28f), x(1.00f), y(0.33f), x(1.00f), y(0.42f))
        lineTo(x(0.99f), y(0.62f))
        cubicTo(x(0.99f), y(0.70f), x(0.94f), y(0.72f), x(0.90f), y(0.72f))
        lineTo(x(0.86f), y(0.72f))
        cubicTo(x(0.86f), y(0.62f), x(0.80f), y(0.58f), x(0.72f), y(0.58f))
        cubicTo(x(0.64f), y(0.58f), x(0.58f), y(0.62f), x(0.58f), y(0.72f))
        lineTo(x(0.38f), y(0.72f))
        cubicTo(x(0.38f), y(0.62f), x(0.32f), y(0.58f), x(0.24f), y(0.58f))
        cubicTo(x(0.16f), y(0.58f), x(0.10f), y(0.62f), x(0.10f), y(0.72f))
        lineTo(x(0.03f), y(0.72f))
        close()
    }
    drawPath(body, color = palette.accent.copy(alpha = 0.92f))
    drawPath(
        path = body,
        color = palette.border,
        style = Stroke(width = 1.6.dp.toPx()),
    )

    // Lower body shade.
    val sill = Path().apply {
        moveTo(x(0.05f), y(0.62f))
        lineTo(x(0.10f), y(0.63f))
        lineTo(x(0.10f), y(0.70f))
        lineTo(x(0.03f), y(0.70f))
        close()
    }
    drawPath(sill, color = palette.accent.copy(alpha = 0.55f))

    // Side glass: windshield and two side panes.
    val glass = Color(0xFF0B1220).copy(alpha = 0.78f)
    val windshield = Path().apply {
        moveTo(x(0.33f), y(0.13f))
        lineTo(x(0.47f), y(0.13f))
        lineTo(x(0.52f), y(0.29f))
        lineTo(x(0.29f), y(0.29f))
        close()
    }
    val rearSide = Path().apply {
        moveTo(x(0.25f), y(0.13f))
        lineTo(x(0.31f), y(0.13f))
        lineTo(x(0.39f), y(0.28f))
        lineTo(x(0.22f), y(0.28f))
        close()
    }
    val frontSide = Path().apply {
        moveTo(x(0.50f), y(0.13f))
        lineTo(x(0.62f), y(0.15f))
        lineTo(x(0.72f), y(0.28f))
        lineTo(x(0.53f), y(0.28f))
        close()
    }
    listOf(windshield, rearSide, frontSide).forEach { path ->
        drawPath(path, color = glass)
        drawPath(path, color = palette.textSecondary.copy(alpha = 0.25f), style = Stroke(1.dp.toPx()))
    }

    // Pillar highlight and door line.
    drawLine(
        color = palette.textSecondary.copy(alpha = 0.35f),
        start = point(0.50f, 0.30f),
        end = point(0.49f, 0.58f),
        strokeWidth = 1.dp.toPx(),
    )

    // Headlight and taillight.
    drawCircle(
        color = if (nightMode) palette.warning else palette.textSecondary.copy(alpha = 0.75f),
        radius = carHeight * 0.045f,
        center = point(0.965f, 0.40f),
    )
    drawCircle(
        color = palette.danger.copy(alpha = 0.8f),
        radius = carHeight * 0.035f,
        center = point(0.035f, 0.42f),
    )

    if (nightMode) {
        val glowCenter = point(0.99f, 0.40f)
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(palette.warning.copy(alpha = 0.32f), Color.Transparent),
                center = glowCenter,
                radius = carWidth * 0.16f,
            ),
            radius = carWidth * 0.16f,
            center = glowCenter,
        )
    }

    // Alert zones at fixed anchors.
    val engine = health.severity(IduCarCarZone.ENGINE)
    val battery = health.severity(IduCarCarZone.BATTERY)
    val coolant = health.severity(IduCarCarZone.COOLANT)
    val tyres = health.severity(IduCarCarZone.TYRES)

    drawAlertHalo(point(0.86f, 0.31f), engine, carWidth, pulse, palette)
    drawAlertHalo(point(0.92f, 0.52f), battery, carWidth, pulse, palette)
    drawAlertHalo(point(0.78f, 0.35f), coolant, carWidth, pulse, palette)
    drawAlertHalo(rearWheel, tyres, carWidth, pulse, palette)
    drawAlertHalo(frontWheel, tyres, carWidth, pulse, palette)
}

private fun DrawScope.drawWheel(
    center: Offset,
    radius: Float,
    angle: Float,
    palette: CockpitPalette,
) {
    drawCircle(color = Color(0xFF111827), radius = radius, center = center)
    drawCircle(
        color = palette.textSecondary.copy(alpha = 0.65f),
        radius = radius * 0.62f,
        center = center,
        style = Stroke(width = radius * 0.10f),
    )
    val rimColor = palette.textSecondary.copy(alpha = 0.9f)
    val inner = radius * 0.20f
    val outer = radius * 0.50f
    repeat(4) { index ->
        val radians = Math.toRadians((angle + index * 90f).toDouble())
        val direction = Offset(cos(radians).toFloat(), sin(radians).toFloat())
        drawLine(
            color = rimColor,
            start = center + direction * inner,
            end = center + direction * outer,
            strokeWidth = radius * 0.10f,
        )
    }
    drawCircle(color = rimColor, radius = radius * 0.14f, center = center)
}

private fun DrawScope.drawAlertHalo(
    center: Offset,
    severity: IduCarCarSeverity,
    carWidth: Float,
    pulse: Float,
    palette: CockpitPalette,
) {
    if (severity == IduCarCarSeverity.OK) return
    val color = if (severity == IduCarCarSeverity.DANGER) palette.danger else palette.warning
    val radius = carWidth * 0.055f * pulse
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(color.copy(alpha = 0.42f), Color.Transparent),
            center = center,
            radius = radius,
        ),
        radius = radius,
        center = center,
    )
    drawCircle(
        color = color,
        radius = carWidth * 0.010f,
        center = center,
    )
}
