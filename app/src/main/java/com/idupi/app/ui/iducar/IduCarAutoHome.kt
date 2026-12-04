package com.idupi.app.ui.iducar

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.idupi.app.data.vehicle.IduCarCarHealth
import com.idupi.app.data.vehicle.IduCarCarHealthPolicy
import com.idupi.app.data.vehicle.IduCarChipTone
import com.idupi.app.data.vehicle.IduCarHomeChip
import com.idupi.app.data.vehicle.IduCarHomeInput
import com.idupi.app.data.vehicle.IduCarHomeStatus
import com.idupi.app.data.vehicle.IduCarPaint
import com.idupi.app.data.vehicle.IduCarSignal
import com.idupi.app.data.vehicle.IduCarSignalBus
import com.idupi.app.data.vehicle.IduCarSignalSource as SignalSource
import com.idupi.app.data.vehicle.MaintenanceRecord
import com.idupi.app.data.vehicle.VehicleProfile
import com.idupi.app.data.vehicle.obd.ObdState
import com.idupi.app.ui.iducar.model.IduCarModelView
import com.idupi.app.ui.iducar.model.IduCarStageDrag
import com.idupi.app.ui.iducar.model.iduCarStageDrag
import kotlinx.coroutines.delay

/**
 * A3 "Mi Auto" home for the projected cockpit. The car is the hero; the voice
 * is a compact orb/dock, the speed is a compact gauge and the rest of the car
 * state lives in chips. Alerts keep their tab and badge; the home only carries
 * an "Alertas N" chip.
 *
 * A5 seam: [modelRenderer] replaces the Canvas car. A4 seam: "Ver detalle"
 * opens [CockpitTab.DETAIL], whose panel accepts extra sections.
 */
@Composable
internal fun IduCarAutoHome(
    modifier: Modifier = Modifier,
    bus: IduCarSignalBus,
    palette: CockpitPalette,
    nightMode: Boolean,
    obdEnabled: Boolean,
    obdState: ObdState?,
    gpsSpeedPermissionGranted: Boolean,
    vehicle: VehicleProfile?,
    records: List<MaintenanceRecord>,
    todayIso: String,
    alertsCount: Int,
    voiceState: CockpitVoiceState,
    liveTranscript: String,
    statusBanner: String,
    isRecording: Boolean,
    replyTarget: PendingVoiceReply?,
    milOn: Boolean = false,
    tyreWarning: Boolean = false,
    modelPath: String? = null,
    modelVersion: Long = 0L,
    modelCredit: String? = null,
    modelPaint: IduCarPaint = IduCarPaint.SILVER,
    modelRenderer: (@Composable (IduCarCarHealth, Float?) -> Unit)? = null,
    mapContent: (@Composable () -> Unit)? = null,
    onSelectTab: (CockpitTab) -> Unit,
    onOrbClick: () -> Unit,
    onOrbCancel: () -> Unit = onOrbClick,
) {
    val snapshot by bus.snapshot.collectAsState()
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000L)
            nowMillis = System.currentTimeMillis()
        }
    }
    val speed = snapshot.fresh(IduCarSignal.SPEED_KMH, nowMillis)
    val coolant = snapshot.fresh(IduCarSignal.COOLANT_C, nowMillis)
    val voltage = snapshot.fresh(IduCarSignal.VOLTAGE_V, nowMillis)
    val rpm = snapshot.fresh(IduCarSignal.RPM, nowMillis)

    // OBD polls only what the visible home needs (A2 demand).
    DisposableEffect(bus) {
        bus.want(IduCarSignal.SPEED_KMH)
        bus.want(IduCarSignal.COOLANT_C)
        bus.want(IduCarSignal.VOLTAGE_V)
        bus.want(IduCarSignal.RPM)
        onDispose {
            bus.unwant(IduCarSignal.SPEED_KMH)
            bus.unwant(IduCarSignal.COOLANT_C)
            bus.unwant(IduCarSignal.VOLTAGE_V)
            bus.unwant(IduCarSignal.RPM)
        }
    }

    val health = IduCarCarHealthPolicy.reduce(
        coolantC = coolant?.value,
        voltageV = voltage?.value,
        rpm = rpm?.value,
        speedKmh = speed?.value,
        milOn = milOn,
        tyreWarning = tyreWarning,
    )
    val input = IduCarHomeInput(
        speedKmh = speed?.value,
        speedSource = speed?.source,
        gpsPermissionGranted = gpsSpeedPermissionGranted,
        coolantC = coolant?.value,
        voltageV = voltage?.value,
        rpm = rpm?.value,
        obdEnabled = obdEnabled,
        obdState = obdState ?: ObdState.Off,
        vehicle = vehicle,
        records = records,
        todayIso = todayIso,
        alertsCount = alertsCount,
        health = health,
    )
    val speedChip = IduCarHomeStatus.speed(input)
    val chips = IduCarHomeStatus.chips(input)
    // R8b: the stage owns one drag detector for the parked car. The model view
    // publishes its renderer here, and the dock's top edge keeps the dock's own
    // swipe working.
    val stageDrag = remember { IduCarStageDrag() }
    var dockTopPx by remember { mutableFloatStateOf(Float.MAX_VALUE) }
    val latestDockTopPx = rememberUpdatedState(dockTopPx)
    val stageRenderer: (@Composable (IduCarCarHealth, Float?) -> Unit)? = when {
        modelRenderer != null -> modelRenderer
        modelPath != null -> { healthState, speedState ->
            IduCarModelView(
                modelPath = modelPath,
                modelVersion = modelVersion,
                projectedCarDisplay = true,
                nightMode = nightMode,
                speedKmh = speedState,
                health = healthState,
                palette = palette,
                modifier = Modifier.fillMaxSize(),
                paint = modelPaint,
                modelDragTarget = stageDrag,
            )
        }
        else -> null
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val compactWidth = maxWidth < 680.dp
        val compactHeight = maxHeight < 360.dp
        val gap = if (compactWidth) 8.dp else 16.dp
        val maxChips = if (compactWidth) 3 else 4
        val stageShape = RoundedCornerShape(IduCarTokens.stageRadius)
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(gap),
        ) {
            // The stage has no card border: light and the floor define its area.
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                palette.accent.copy(alpha = 0.12f),
                                palette.accent.copy(alpha = 0.055f),
                                Color.Transparent,
                            ),
                            center = Offset(0.5f, 0.64f),
                            radius = 0.72f,
                        ),
                        shape = stageShape,
                    )
                    .clip(stageShape)
                    .iduCarStageDrag(stageDrag) { latestDockTopPx.value },
            ) {
                if (stageRenderer != null) {
                    stageRenderer(health, speed?.value)
                }
                // R7b: rally arrow while Waze, Google Maps or the own route
                // has a reading. TopStart keeps it clear of the voice dock.
                IduCarRallyArrow(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(if (compactWidth || compactHeight) 12.dp else 16.dp),
                    palette = palette,
                    compact = compactWidth || compactHeight,
                )
                VoiceDock(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        // Before padding, so the reported y is the dock's top in
                        // the stage, not the padded content's origin.
                        .onGloballyPositioned { dockTopPx = it.positionInParent().y }
                        .padding(if (compactWidth) 8.dp else 16.dp),
                    palette = palette,
                    voiceState = voiceState,
                    liveTranscript = liveTranscript,
                    statusBanner = statusBanner,
                    isRecording = isRecording,
                    replyTarget = replyTarget,
                    onOrbClick = onOrbClick,
                    onOrbCancel = onOrbCancel,
                )
                if (!modelCredit.isNullOrBlank() && stageRenderer != null) {
                    Text(
                        text = "Modelo: $modelCredit",
                        color = palette.textPrimary,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(
                                end = if (compactWidth) 8.dp else 10.dp,
                                bottom = if (compactWidth) 80.dp else 96.dp,
                            )
                            .clip(RoundedCornerShape(8.dp))
                            .background(palette.surfaceElevated)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .width(if (compactWidth) 176.dp else 232.dp)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(gap),
            ) {
                StatusPanel(
                    modifier = Modifier.weight(0.72f).fillMaxWidth(),
                    palette = palette,
                    speed = speed?.value,
                    speedChip = speedChip,
                    chips = chips.take(maxChips),
                    compact = compactHeight || compactWidth,
                    onAlerts = { onSelectTab(CockpitTab.ALERTS) },
                    onDetail = { onSelectTab(CockpitTab.DETAIL) },
                )
                MapPanel(
                    modifier = Modifier.weight(0.28f).fillMaxWidth(),
                    palette = palette,
                    content = mapContent,
                )
            }
        }
    }
}

@Composable
private fun StatusPanel(
    modifier: Modifier,
    palette: CockpitPalette,
    speed: Float?,
    speedChip: IduCarHomeChip,
    chips: List<IduCarHomeChip>,
    compact: Boolean,
    onAlerts: () -> Unit,
    onDetail: () -> Unit,
) {
    val shape = RoundedCornerShape(IduCarTokens.largeRadius)
    Column(
        modifier = modifier
            .clip(shape)
            .background(palette.surface)
            .padding(horizontal = if (compact) 12.dp else 16.dp),
    ) {
        HomeSpeedReadout(
            speed = speed,
            speedChip = speedChip,
            palette = palette,
            compact = compact,
            modifier = Modifier.fillMaxWidth(),
        )
        HorizontalDivider(color = palette.border.copy(alpha = 0.65f))
        chips.forEach { chip ->
            HomeChipRow(
                chip = chip,
                palette = palette,
                compact = compact,
                onClick = if (chip.id == "alerts") onAlerts else null,
            )
            HorizontalDivider(color = palette.border.copy(alpha = 0.5f))
        }
        Spacer(modifier = Modifier.weight(1f))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (compact) 40.dp else 44.dp)
                .clip(CircleShape)
                .background(palette.surfaceElevated)
                .clickable(onClick = onDetail),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Text(
                text = "Ver detalle",
                color = palette.textPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
        }
        Spacer(modifier = Modifier.height(if (compact) 4.dp else 8.dp))
    }
}

@Composable
private fun HomeSpeedReadout(
    speed: Float?,
    speedChip: IduCarHomeChip,
    palette: CockpitPalette,
    compact: Boolean,
    modifier: Modifier,
) {
    val display = speed?.takeUnless { it.isNaN() }?.toInt()?.toString() ?: "—"
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.Center,
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = display,
                color = palette.textPrimary,
                fontSize = if (compact) 40.sp else 48.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "km/h",
                color = palette.textSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                modifier = Modifier.padding(bottom = 6.dp),
            )
            Spacer(modifier = Modifier.weight(1f))
            if (speedChip.tag != null) {
                Text(
                    text = speedChip.tag,
                    color = palette.accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
            }
        }
        Text(
            text = speedChip.hint ?: "Velocidad",
            color = palette.textSecondary,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun MapPanel(
    modifier: Modifier,
    palette: CockpitPalette,
    content: (@Composable () -> Unit)?,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(IduCarTokens.largeRadius))
            .background(palette.surface),
    ) {
        if (content != null) {
            content()
        } else {
            Text(
                text = "Mapa",
                color = palette.textSecondary,
                fontSize = 12.sp,
                modifier = Modifier.align(Alignment.Center),
            )
        }
    }
}

@Composable
private fun VoiceDock(
    modifier: Modifier,
    palette: CockpitPalette,
    voiceState: CockpitVoiceState,
    liveTranscript: String,
    statusBanner: String,
    isRecording: Boolean,
    replyTarget: PendingVoiceReply?,
    onOrbClick: () -> Unit,
    onOrbCancel: () -> Unit,
) {
    var cancelDragActive by remember { mutableStateOf(false) }
    val cancelHintVisible = cancelDragActive &&
        (voiceState == CockpitVoiceState.THINKING || voiceState == CockpitVoiceState.LISTENING)
    val orbColor = when {
        isRecording -> palette.danger
        voiceState == CockpitVoiceState.LISTENING -> palette.success
        voiceState == CockpitVoiceState.THINKING -> palette.warning
        voiceState == CockpitVoiceState.SPEAKING -> palette.accentSecondary
        else -> palette.accent
    }
    val caption = when {
        liveTranscript.isNotBlank() -> "«$liveTranscript»"
        replyTarget != null -> "Respondiendo a ${replyTarget.senderLabel}"
        isRecording -> "Grabando nota de voz"
        voiceState == CockpitVoiceState.LISTENING -> "Escuchando… habla ahora"
        voiceState == CockpitVoiceState.THINKING -> "Pensando…"
        voiceState == CockpitVoiceState.SPEAKING -> "Hablando (toca para callar)"
        statusBanner.isNotBlank() && statusBanner != IduCarCockpitHost.IDLE_STATUS_BANNER -> statusBanner
        else -> "Toca el orbe o el botón del volante"
    }
    Column(
        modifier = modifier
            .cockpitGlass(palette, RoundedCornerShape(IduCarTokens.largeRadius), opaque = true)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            // The whole dock row takes the swipe, not only the orb.
            modifier = Modifier
                .fillMaxWidth()
                .orbCancelGesture(
                    onDraggingChanged = { cancelDragActive = it },
                    onCancel = onOrbCancel,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            listOf(orbColor, orbColor.copy(alpha = 0.35f)),
                        ),
                    )
                    .border(2.dp, palette.glassHighlight.copy(alpha = 0.55f), CircleShape)
                    .clickable(onClick = onOrbClick),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (voiceState == CockpitVoiceState.SPEAKING) {
                        Icons.AutoMirrored.Filled.VolumeUp
                    } else {
                        Icons.Default.Mic
                    },
                    contentDescription = "Hablar con IDUPI",
                    tint = Color.White,
                    modifier = Modifier.size(26.dp),
                )
            }
            Text(
                text = caption,
                color = palette.textPrimary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        if (cancelHintVisible) {
            Text(
                text = "Desliza para cancelar",
                color = palette.textSecondary,
                fontSize = 11.sp,
            )
        }
    }
}

@Composable
private fun HomeChipRow(
    chip: IduCarHomeChip,
    palette: CockpitPalette,
    compact: Boolean,
    onClick: (() -> Unit)?,
) {
    val tone = when (chip.tone) {
        IduCarChipTone.NEUTRAL -> palette.textPrimary
        IduCarChipTone.OK -> palette.success
        IduCarChipTone.WARN -> palette.warning
        IduCarChipTone.DANGER -> palette.danger
        IduCarChipTone.ACCENT -> palette.accent
    }
    val valueColor = tone
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // Only tappable rows need the full touch target; read-only rows stay
            // short so every row and "Ver detalle" fit the panel at 800x480.
            .height(if (onClick != null) 44.dp else if (compact) 30.dp else 34.dp)
            .then(if (onClick != null) Modifier.clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = chip.label,
            color = palette.textSecondary,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = chip.value,
            color = valueColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
        if (chip.tag != null) {
            Text(
                text = " ${chip.tag}",
                color = palette.accentSecondary,
                fontSize = 9.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

// --- Previews ---------------------------------------------------------------

@Preview(name = "Home night 800x480 with model", widthDp = 800, heightDp = 480, showBackground = true)
@Composable
private fun IduCarAutoHomeWithModelWidePreview() {
    AutoHomePreview(model = true, nightMode = true)
}

@Preview(name = "Home day 800x480 without model", widthDp = 800, heightDp = 480, showBackground = true)
@Composable
private fun IduCarAutoHomeBlankWidePreview() {
    AutoHomePreview(model = false, nightMode = false)
}

@Preview(name = "Home night 533x320 with model", widthDp = 533, heightDp = 320, showBackground = true)
@Composable
private fun IduCarAutoHomeWithModelCompactPreview() {
    AutoHomePreview(model = true, nightMode = true)
}

@Preview(name = "Home day 533x320 without model", widthDp = 533, heightDp = 320, showBackground = true)
@Composable
private fun IduCarAutoHomeBlankCompactPreview() {
    AutoHomePreview(model = false, nightMode = false)
}

@Preview(name = "Home day 800x480 with model", widthDp = 800, heightDp = 480, showBackground = true)
@Composable
private fun IduCarAutoHomeDayWidePreview() {
    AutoHomePreview(model = true, nightMode = false)
}

@Composable
private fun AutoHomePreview(model: Boolean, nightMode: Boolean) {
    val now = remember { System.currentTimeMillis() }
    val bus = remember {
        IduCarSignalBus().apply {
            publish(IduCarSignal.SPEED_KMH, 47f, SignalSource.OBD, now)
            publish(IduCarSignal.COOLANT_C, 88f, SignalSource.OBD, now)
            publish(IduCarSignal.VOLTAGE_V, 13.8f, SignalSource.OBD, now)
            publish(IduCarSignal.RPM, 2100f, SignalSource.OBD, now)
        }
    }
    val palette = cockpitPalette(nightMode = nightMode)
    val vehicle = remember {
        VehicleProfile(id = "veh-preview", name = "Celerio", odometerKm = 12_340)
    }
    val fakeModel: @Composable (IduCarCarHealth, Float?) -> Unit = { _, _ ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.linearGradient(
                        listOf(palette.surfaceElevated, palette.surface),
                    ),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Default.DirectionsCar,
                contentDescription = null,
                tint = palette.accent.copy(alpha = 0.55f),
                modifier = Modifier.size(120.dp),
            )
        }
    }
    IduCarAutoHome(
        modifier = Modifier.fillMaxSize(),
        bus = bus,
        palette = palette,
        nightMode = nightMode,
        obdEnabled = true,
        obdState = ObdState.On("ELM327 v1.5", "A6"),
        gpsSpeedPermissionGranted = true,
        vehicle = vehicle,
        records = emptyList(),
        todayIso = "2026-12-03",
        alertsCount = 2,
        voiceState = CockpitVoiceState.IDLE,
        liveTranscript = "",
        statusBanner = "Toca el orbe o el botón del volante",
        isRecording = false,
        replyTarget = null,
        modelRenderer = if (model) fakeModel else null,
        onSelectTab = {},
        onOrbClick = {},
    )
}
