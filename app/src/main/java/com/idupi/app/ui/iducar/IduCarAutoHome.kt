package com.idupi.app.ui.iducar

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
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
import com.idupi.app.data.vehicle.IduCarSignal
import com.idupi.app.data.vehicle.IduCarSignalBus
import com.idupi.app.data.vehicle.IduCarSignalSource as SignalSource
import com.idupi.app.data.vehicle.MaintenanceRecord
import com.idupi.app.data.vehicle.VehicleProfile
import com.idupi.app.data.vehicle.obd.ObdState
import com.idupi.app.ui.iducar.model.IduCarModelView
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
    modelRenderer: (@Composable (IduCarCarHealth, Float?) -> Unit)? = null,
    onSelectTab: (CockpitTab) -> Unit,
    onOrbClick: () -> Unit,
    onReadSummary: () -> Unit,
    onToggleRecorder: () -> Unit,
    onVehicleStatus: () -> Unit,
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
                fallback = {
                    IduCarCarStage(
                        modifier = Modifier.fillMaxSize(),
                        palette = palette,
                        health = healthState,
                        speedKmh = speedState,
                        nightMode = nightMode,
                    )
                },
            )
        }
        else -> null
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val compactWidth = maxWidth < 680.dp
        val compactHeight = maxHeight < 500.dp
        val visibleChips = chips.take(
            if (compactWidth) IduCarHomeStatus.COMPACT_CHIP_LIMIT else 7,
        )
        val dockHeight = if (compactHeight) 104.dp else 110.dp
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(if (compactWidth) 8.dp else 14.dp),
        ) {
            Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                Card(
                    modifier = Modifier.fillMaxSize(),
                    shape = RoundedCornerShape(IduCarTokens.stageRadius),
                    colors = CardDefaults.cardColors(containerColor = palette.surface),
                ) {
                    IduCarCarStage(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(bottom = dockHeight + 4.dp),
                        palette = palette,
                        health = health,
                        speedKmh = speed?.value,
                        nightMode = nightMode,
                        modelRenderer = stageRenderer,
                    )
                }
                if (!modelCredit.isNullOrBlank() && modelPath != null) {
                    Text(
                        text = "Modelo: $modelCredit",
                        color = palette.textSecondary,
                        fontSize = 9.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 8.dp, bottom = dockHeight + 10.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(palette.bg.copy(alpha = 0.55f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                VoiceDock(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .padding(if (compactWidth) 6.dp else 8.dp),
                    palette = palette,
                    voiceState = voiceState,
                    liveTranscript = liveTranscript,
                    statusBanner = statusBanner,
                    isRecording = isRecording,
                    replyTarget = replyTarget,
                    onOrbClick = onOrbClick,
                    onReadSummary = onReadSummary,
                    onToggleRecorder = onToggleRecorder,
                    onVehicleStatus = onVehicleStatus,
                )
            }

            Column(
                modifier = Modifier
                    .width(if (compactWidth) 172.dp else 220.dp)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(if (compactHeight) 3.dp else 4.dp),
            ) {
                IduCarGauge(
                    value = speed?.value,
                    maxValue = 200f,
                    label = "Velocidad",
                    unit = "km/h",
                    palette = palette,
                    tag = speedChip.tag,
                    hint = speedChip.hint,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(if (compactHeight) 52.dp else 64.dp),
                )
                visibleChips.forEach { chip ->
                    HomeChipRow(
                        chip = chip,
                        palette = palette,
                        compact = compactHeight,
                        onClick = if (chip.id == "alerts") {
                            { onSelectTab(CockpitTab.ALERTS) }
                        } else {
                            null
                        },
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                OutlinedButton(
                    onClick = { onSelectTab(CockpitTab.DETAIL) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(if (compactHeight) 34.dp else 44.dp),
                    shape = RoundedCornerShape(IduCarTokens.chipRadius),
                    contentPadding = PaddingValues(0.dp),
                ) {
                    Text(
                        text = "Ver detalle",
                        fontSize = if (compactHeight) 11.sp else 12.sp,
                    )
                }
            }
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
    onReadSummary: () -> Unit,
    onToggleRecorder: () -> Unit,
    onVehicleStatus: () -> Unit,
) {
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
            .clip(RoundedCornerShape(16.dp))
            .background(palette.surface.copy(alpha = 0.90f))
            .border(1.dp, palette.border, RoundedCornerShape(16.dp))
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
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
                    .border(2.dp, Color.White.copy(alpha = 0.35f), CircleShape)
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
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            VoiceDockAction(
                modifier = Modifier.weight(1f),
                icon = Icons.AutoMirrored.Filled.VolumeUp,
                label = "Resumen",
                palette = palette,
                onClick = onReadSummary,
            )
            VoiceDockAction(
                modifier = Modifier.weight(1f),
                icon = if (isRecording) Icons.Default.Stop else Icons.Default.FiberManualRecord,
                label = if (isRecording) "Parar" else "Grabar",
                palette = palette,
                active = isRecording,
                onClick = onToggleRecorder,
            )
            VoiceDockAction(
                modifier = Modifier.weight(1f),
                icon = Icons.Default.DirectionsCar,
                label = "Auto",
                palette = palette,
                onClick = onVehicleStatus,
            )
        }
    }
}

@Composable
private fun VoiceDockAction(
    modifier: Modifier,
    icon: ImageVector,
    label: String,
    palette: CockpitPalette,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        modifier = modifier
            .heightIn(min = 30.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(if (active) palette.danger else palette.surfaceElevated)
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = if (active) Color.White else palette.textPrimary,
            modifier = Modifier.size(13.dp),
        )
        Text(
            text = label,
            color = if (active) Color.White else palette.textPrimary,
            fontSize = 9.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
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
    val valueColor = IduCarTokens.readableText(tone, palette.surfaceElevated)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = if (compact) 22.dp else 24.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(palette.surfaceElevated)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 8.dp, vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = chip.label,
            color = palette.textSecondary,
            fontSize = if (compact) 9.sp else 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = chip.value,
            color = valueColor,
            fontSize = if (compact) 11.sp else 12.sp,
            fontWeight = FontWeight.SemiBold,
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

@Preview(name = "Mi Auto 800x400 · estacionado GPS", widthDp = 800, heightDp = 400, showBackground = true)
@Composable
private fun IduCarAutoHomeParkedWidePreview() {
    AutoHomePreview(speedKmh = 0f, source = SignalSource.GPS, obd = false)
}

@Preview(name = "Mi Auto 533x320 · estacionado GPS", widthDp = 533, heightDp = 320, showBackground = true)
@Composable
private fun IduCarAutoHomeParkedCompactPreview() {
    AutoHomePreview(speedKmh = 0f, source = SignalSource.GPS, obd = false)
}

@Preview(name = "Mi Auto 800x400 · andando OBD", widthDp = 800, heightDp = 400, showBackground = true)
@Composable
private fun IduCarAutoHomeMovingWidePreview() {
    AutoHomePreview(speedKmh = 47f, source = SignalSource.OBD, obd = true)
}

@Preview(name = "Mi Auto 533x320 · andando OBD", widthDp = 533, heightDp = 320, showBackground = true)
@Composable
private fun IduCarAutoHomeMovingCompactPreview() {
    AutoHomePreview(speedKmh = 47f, source = SignalSource.OBD, obd = true)
}

@Preview(name = "Mi Auto 800x400 · refrigerante caliente", widthDp = 800, heightDp = 400, showBackground = true)
@Composable
private fun IduCarAutoHomeHotWidePreview() {
    AutoHomePreview(speedKmh = 62f, source = SignalSource.OBD, obd = true, coolantC = 118f)
}

@Preview(name = "Mi Auto 533x320 · refrigerante caliente", widthDp = 533, heightDp = 320, showBackground = true)
@Composable
private fun IduCarAutoHomeHotCompactPreview() {
    AutoHomePreview(speedKmh = 62f, source = SignalSource.OBD, obd = true, coolantC = 118f)
}

@Composable
private fun AutoHomePreview(
    speedKmh: Float,
    source: SignalSource,
    obd: Boolean,
    coolantC: Float = 88f,
) {
    val now = remember { System.currentTimeMillis() }
    val bus = remember {
        IduCarSignalBus().apply {
            publish(IduCarSignal.SPEED_KMH, speedKmh, source, now)
            if (obd) {
                publish(IduCarSignal.COOLANT_C, coolantC, SignalSource.OBD, now)
                publish(IduCarSignal.VOLTAGE_V, 13.8f, SignalSource.OBD, now)
                publish(IduCarSignal.RPM, 2100f, SignalSource.OBD, now)
            }
        }
    }
    val palette = cockpitPalette(nightMode = false)
    val vehicle = remember {
        VehicleProfile(id = "veh-preview", name = "Celerio", odometerKm = 12_340)
    }
    IduCarAutoHome(
        modifier = Modifier.fillMaxSize(),
        bus = bus,
        palette = palette,
        nightMode = false,
        obdEnabled = obd,
        obdState = if (obd) ObdState.On("ELM327 v1.5", "A6") else null,
        gpsSpeedPermissionGranted = true,
        vehicle = vehicle,
        records = emptyList(),
        todayIso = "2026-12-03",
        alertsCount = if (obd) 2 else 0,
        voiceState = CockpitVoiceState.IDLE,
        liveTranscript = "",
        statusBanner = "Toca el orbe o el botón del volante",
        isRecording = false,
        replyTarget = null,
        onSelectTab = {},
        onOrbClick = {},
        onReadSummary = {},
        onToggleRecorder = {},
        onVehicleStatus = {},
    )
}
