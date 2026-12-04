package com.idupi.app.ui.iducar

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Stop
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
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
import kotlin.math.roundToInt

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
    placeOptions: List<IduCarPlaceOption> = emptyList(),
    onPlaceOptionSelected: (Int) -> Unit = {},
    onTypedPrompt: (String) -> Unit = {},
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
    val odometerChip = chips.firstOrNull { it.id == "km" }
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
        val compact = compactWidth || compactHeight
        val gap = if (compactWidth) 8.dp else 16.dp
        val rightColumnWidth = if (compactWidth) 176.dp else 232.dp
        val piles = IduCarHomeLayout.pileHeights(
            homeHeightDp = maxHeight.value.roundToInt(),
            gapDp = gap.value.roundToInt(),
            compact = compact,
        )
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
                    onTypedPrompt = onTypedPrompt,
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
                    .width(rightColumnWidth)
                    .fillMaxHeight()
                    // The dock sits [gap] above the stage bottom. The matching
                    // bottom padding puts the alerts pile on that same line
                    // without spending an extra spacedBy gap on a spacer.
                    .padding(bottom = gap),
                verticalArrangement = Arrangement.spacedBy(gap),
            ) {
                SpeedPanel(
                    modifier = Modifier.height(piles.speedDp.dp).fillMaxWidth(),
                    palette = palette,
                    speedChip = speedChip,
                    odometerChip = odometerChip,
                    compact = compact,
                )
                MapPanel(
                    modifier = Modifier.height(piles.mapDp.dp).fillMaxWidth(),
                    palette = palette,
                    content = mapContent,
                )
                HomeAlertsPile(
                    modifier = Modifier.height(piles.alertsDp.dp).fillMaxWidth(),
                    palette = palette,
                    alertsChip = chips.firstOrNull { it.id == "alerts" },
                    maintenanceChip = when {
                        vehicle != null -> IduCarHomeStatus.maintenanceChip(vehicle, records, todayIso)
                            ?: noMaintenanceChip()
                        else -> noMaintenanceChip()
                    },
                    compact = compact,
                    onDetail = { onSelectTab(CockpitTab.DETAIL) },
                )
            }
        }

        // A result list grows from the map pile's left edge, above the dock.
        // Its AnimatedVisibility is finite: no idle animation or frame loop.
        AnimatedVisibility(
            visible = placeOptions.isNotEmpty(),
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(
                    end = rightColumnWidth + gap + 8.dp,
                    bottom = (piles.alertsDp + piles.bottomInsetDp + gap.value.roundToInt()).dp,
                )
                .width(if (compactWidth) 200.dp else 248.dp),
            enter = slideInHorizontally(
                animationSpec = tween(durationMillis = 200),
                initialOffsetX = { it },
            ) + fadeIn(animationSpec = tween(durationMillis = 200)),
            exit = slideOutHorizontally(
                animationSpec = tween(durationMillis = 200),
                targetOffsetX = { it },
            ) + fadeOut(animationSpec = tween(durationMillis = 200)),
        ) {
            PlaceOptionsPanel(
                options = placeOptions,
                palette = palette,
                onSelected = onPlaceOptionSelected,
            )
        }
    }
}

@Composable
private fun SpeedPanel(
    modifier: Modifier,
    palette: CockpitPalette,
    speedChip: IduCarHomeChip,
    odometerChip: IduCarHomeChip?,
    compact: Boolean,
) {
    val shape = RoundedCornerShape(IduCarTokens.largeRadius)
    Column(
        modifier = modifier
            .clip(shape)
            .background(palette.surface)
            .padding(horizontal = if (compact) 12.dp else 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = speedChip.value,
                color = palette.textPrimary,
                fontSize = if (compact) 38.sp else 44.sp,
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
        }
        Text(
            text = odometerChip?.let { "${it.label} ${it.value}" } ?: "Kilometraje —",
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

/**
 * R9b: the bottom pile. It shows only the alerts count and the maintenance
 * status, and the whole pile keeps the old "Ver detalle" action. Its height
 * comes from [IduCarHomeLayout.pileHeights] so it matches the voice dock.
 */
@Composable
private fun HomeAlertsPile(
    modifier: Modifier,
    palette: CockpitPalette,
    alertsChip: IduCarHomeChip?,
    maintenanceChip: IduCarHomeChip,
    compact: Boolean,
    onDetail: () -> Unit,
) {
    val shape = RoundedCornerShape(IduCarTokens.largeRadius)
    Column(
        modifier = modifier
            .clip(shape)
            .background(palette.surface)
            .clickable(onClick = onDetail)
            .padding(horizontal = if (compact) 12.dp else 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "Alertas",
                color = palette.textSecondary,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = alertsChip?.value ?: "0",
                color = chipToneColor(alertsChip?.tone, palette),
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "${maintenanceChip.label}:",
                color = palette.textSecondary,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = maintenanceChip.value,
                color = chipToneColor(maintenanceChip.tone, palette),
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun noMaintenanceChip(): IduCarHomeChip = IduCarHomeChip(
    id = "maintenance",
    label = "Mantención",
    value = "Sin datos",
    tone = IduCarChipTone.NEUTRAL,
)

private fun chipToneColor(tone: IduCarChipTone?, palette: CockpitPalette): Color = when (tone) {
    IduCarChipTone.OK -> palette.success
    IduCarChipTone.WARN -> palette.warning
    IduCarChipTone.DANGER -> palette.danger
    IduCarChipTone.ACCENT -> palette.accent
    IduCarChipTone.NEUTRAL, null -> palette.textPrimary
}

/**
 * R9b: destination candidates slide out of the map pile's left edge. Up to
 * three rows, 48 dp minimum, with the first candidate highlighted. The panel
 * is finite: its [AnimatedVisibility] owner runs a 200 ms slide plus fade and
 * never loops, so the parked idle rule still holds.
 */
@Composable
private fun PlaceOptionsPanel(
    options: List<IduCarPlaceOption>,
    palette: CockpitPalette,
    onSelected: (Int) -> Unit,
) {
    val shape = RoundedCornerShape(IduCarTokens.largeRadius)
    val rowShape = RoundedCornerShape(IduCarTokens.mediumRadius)
    Column(
        modifier = Modifier
            .clip(shape)
            .background(palette.surfaceElevated)
            .border(1.dp, palette.border, shape)
            .padding(4.dp),
    ) {
        IduCarHomeLayout.visiblePlaceOptions(options).forEachIndexed { index, option ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(rowShape)
                    .background(
                        if (index == 0) {
                            palette.accent.copy(alpha = 0.16f)
                        } else {
                            Color.Transparent
                        },
                    )
                    .then(
                        if (index == 0) {
                            Modifier.border(1.dp, palette.accent.copy(alpha = 0.55f), rowShape)
                        } else {
                            Modifier
                        },
                    )
                    .clickable { onSelected(index) }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = option.label,
                        color = palette.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (option.detail.isNotBlank()) {
                        Text(
                            text = option.detail,
                            color = palette.textSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                option.distanceText?.let { distance ->
                    Text(
                        text = distance,
                        color = palette.textSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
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
    onOrbCancel: () -> Unit,
    onTypedPrompt: (String) -> Unit,
) {
    var cancelDragActive by remember { mutableStateOf(false) }
    // R9b: typing swaps the transcript for one single-line field. The state
    // lives here so the keyboard button, the field and the send action stay
    // together and the dock still owns the swipe-to-cancel gesture.
    var typing by remember { mutableStateOf(false) }
    var typedText by remember { mutableStateOf("") }
    val typedFocus = remember { FocusRequester() }
    LaunchedEffect(typing) {
        if (typing) runCatching { typedFocus.requestFocus() }
    }
    val submitTyped = {
        val prompt = IduCarHomeLayout.typedPrompt(typedText)
        if (prompt != null) {
            onTypedPrompt(prompt)
            typedText = ""
            typing = false
        }
    }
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
            if (typing) {
                BasicTextField(
                    value = typedText,
                    onValueChange = { typedText = it },
                    modifier = Modifier
                        .weight(1f)
                        .focusRequester(typedFocus)
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.surfaceElevated)
                        .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    singleLine = true,
                    textStyle = TextStyle(color = palette.textPrimary, fontSize = 13.sp),
                    cursorBrush = SolidColor(palette.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { submitTyped() }),
                    decorationBox = { inner ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (typedText.isEmpty()) {
                                Text(
                                    text = "Escribe al asistente",
                                    color = palette.textSecondary,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            inner()
                        }
                    },
                )
                Box(
                    modifier = Modifier
                        .height(48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.accent)
                        .clickable { submitTyped() }
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Send,
                            contentDescription = "Enviar",
                            tint = Color.White,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Enviar",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }
            } else {
                Text(
                    text = caption,
                    color = palette.textPrimary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable { typing = true },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.Keyboard,
                        contentDescription = "Escribir al asistente",
                        tint = palette.textSecondary,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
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

// --- Previews ---------------------------------------------------------------

@Preview(name = "Place options day", widthDp = 280, heightDp = 200, showBackground = true)
@Composable
private fun PlaceOptionsPanelPreview() {
    val palette = cockpitPalette(nightMode = false)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.bg)
            .padding(12.dp),
    ) {
        PlaceOptionsPanel(
            options = listOf(
                IduCarPlaceOption(
                    label = "Costanera Center",
                    detail = "Av. Andrés Bello 2425, Providencia",
                    distanceText = "4,2 km",
                ),
                IduCarPlaceOption(
                    label = "Punta Arenas",
                    detail = "Magallanes, Chile",
                    distanceText = "2.180 km",
                ),
                IduCarPlaceOption(
                    label = "Aeropuerto Carriel Sur",
                    detail = "Concepción",
                    distanceText = null,
                ),
            ),
            palette = palette,
            onSelected = {},
        )
    }
}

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
