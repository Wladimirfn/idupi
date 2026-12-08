package com.idupi.app.ui.iducar

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Mic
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.idupi.app.data.vehicle.IduCarCarHealth
import com.idupi.app.data.vehicle.IduCarCarHealthPolicy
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
 * is a compact orb/dock. R9c: the right column is two piles, the map on top and
 * the speed aligned with the dock at the bottom. The rail bell keeps the alert
 * count and the detail tab still shows alerts and maintenance.
 *
 * R9f: tapping the map (via [mapContent]) toggles a focus mode. The map grows
 * over the whole home, the car stays composed but hidden behind it, the voice
 * dock collapses to its orb on the bottom-start corner and the speed pile
 * shrinks into a translucent chip on the bottom-end corner. A second map tap
 * restores the normal layout. The map content keeps its composition identity
 * (the WebView is never reloaded) while the container animates.
 *
 * A5 seam: [modelRenderer] replaces the Canvas car. R10a: tapping the speed /
 * car-data pile opens [CockpitTab.DETAIL], the read-only vehicle data view.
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
    mapContent: (@Composable (focused: Boolean, onMapTap: () -> Unit) -> Unit)? = null,
    placeOptions: List<IduCarPlaceOption> = emptyList(),
    onPlaceOptionSelected: (Int) -> Unit = {},
    onTypingRequested: () -> Unit = {},
    trip: IduCarTripState? = null,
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
    // R9g: the small right-hand rows reuse the existing odometer, the R9g trip
    // accumulator and the existing maintenance policy. The maintenance
    // reminders are sorted and parsed, so they are not recomputed every second.
    val nextService = remember(vehicle, records, todayIso) {
        vehicle?.let { IduCarHomeStatus.nextServiceChip(it, records, todayIso) }
    }
    val tripDurationMs = trip?.startElapsedMs?.let { start ->
        (SystemClock.elapsedRealtime() - start).coerceAtLeast(0L)
    }
    val carData = IduCarCarDataPolicy.build(
        odometerKm = vehicle?.odometerKm,
        tripDistanceMeters = if (trip?.startElapsedMs != null) trip?.distanceMeters else null,
        tripDurationMillis = tripDurationMs,
        nextServiceText = nextService?.value,
    )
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

    // R9f: the map tap toggles focus; the first orb tap then opens the full
    // agent pile over the map and the orb behaves normally.
    var mapFocused by remember { mutableStateOf(false) }
    var agentExpanded by remember { mutableStateOf(false) }
    val toggleMapFocus: () -> Unit = {
        mapFocused = IduCarMapFocusPolicy.nextFocused(mapFocused)
        agentExpanded = false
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
        )
        val outerPadding = if (compactWidth) 8.dp else 16.dp
        // R9f: the focused map covers the home; the overlay lives at one stable
        // call site, so the Leaflet WebView keeps its state while it animates.
        val focusLayout = IduCarMapFocusPolicy.layout(
            homeWidthDp = maxWidth.value.roundToInt(),
            homeHeightDp = maxHeight.value.roundToInt(),
        )
        val focusProgress by animateFloatAsState(
            targetValue = if (mapFocused) 1f else 0f,
            animationSpec = tween(durationMillis = IduCarMapFocusPolicy.ANIMATION_MS),
            label = "mapFocusProgress",
        )
        val mapWidth by animateDpAsState(
            targetValue = if (mapFocused) maxWidth else rightColumnWidth,
            animationSpec = tween(durationMillis = IduCarMapFocusPolicy.ANIMATION_MS),
            label = "mapFocusWidth",
        )
        val mapHeight by animateDpAsState(
            targetValue = if (mapFocused) maxHeight else piles.mapDp.dp,
            animationSpec = tween(durationMillis = IduCarMapFocusPolicy.ANIMATION_MS),
            label = "mapFocusHeight",
        )
        val mapOffsetX by animateDpAsState(
            targetValue = if (mapFocused) 0.dp else (maxWidth - rightColumnWidth).coerceAtLeast(0.dp),
            animationSpec = tween(durationMillis = IduCarMapFocusPolicy.ANIMATION_MS),
            label = "mapFocusOffset",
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
                    // R9f: the car stays composed (the Filament view is never
                    // destroyed) but fades away behind the focused map.
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .alpha(1f - focusProgress),
                    ) {
                        stageRenderer(health, speed?.value)
                    }
                }
                // R9c: turn guidance moved to the top media pill, so the stage
                // keeps the car and the voice dock only.
                VoiceDock(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        // R9f: the dock collapses into the focus orb.
                        .alpha(1f - focusProgress)
                        // Before padding, so the reported y is the dock's top in
                        // the stage, not the padded content's origin.
                        .onGloballyPositioned { dockTopPx = it.positionInParent().y }
                        .padding(outerPadding),
                    palette = palette,
                    voiceState = voiceState,
                    liveTranscript = liveTranscript,
                    statusBanner = statusBanner,
                    isRecording = isRecording,
                    replyTarget = replyTarget,
                    onOrbClick = onOrbClick,
                    onOrbCancel = onOrbCancel,
                    onTypingRequested = onTypingRequested,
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
                    // bottom padding puts the speed pile on that same line
                    // without spending an extra spacedBy gap on a spacer.
                    .padding(bottom = gap),
                verticalArrangement = Arrangement.spacedBy(gap),
            ) {
                MapPanel(
                    modifier = Modifier.height(piles.mapDp.dp).fillMaxWidth(),
                    palette = palette,
                    // R9f: the live map is drawn by the focus overlay; this
                    // box only reserves the pile space in normal mode.
                    content = null,
                )
                SpeedPanel(
                    modifier = Modifier.height(piles.speedDp.dp).fillMaxWidth(),
                    palette = palette,
                    speedChip = speedChip,
                    carData = carData,
                    compact = compact,
                    onClick = { onSelectTab(CockpitTab.DETAIL) },
                )
            }
        }

        // R9f: one stable map call site. It sits above the stage and the right
        // column, so the focused map covers the car and the piles; the
        // Leaflet WebView is never recreated by the resize.
        val mapLayer = mapContent
        if (mapLayer != null) {
            MapPanel(
                modifier = Modifier
                    .offset(x = mapOffsetX, y = 0.dp)
                    .size(width = mapWidth, height = mapHeight),
                palette = palette,
                content = { mapLayer(mapFocused, toggleMapFocus) },
            )
        }

        if (mapFocused || focusProgress > 0.01f) {
            // The speed pile shrinks toward its nearest edge (bottom end) and
            // turns translucent, but stays readable over the tiles.
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(outerPadding)
                    .alpha(focusProgress),
            ) {
                SpeedPanel(
                    modifier = Modifier
                        .width(focusLayout.speedWidthDp.dp)
                        .height(focusLayout.speedHeightDp.dp),
                    palette = palette,
                    speedChip = speedChip,
                    carData = carData,
                    compact = true,
                    focus = true,
                    translucent = true,
                    onClick = { onSelectTab(CockpitTab.DETAIL) },
                )
            }
            if (agentExpanded) {
                // The full agent pile over the map; its orb works normally.
                VoiceDock(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .padding(outerPadding)
                        // Leave room for the translucent speed chip.
                        .padding(end = focusLayout.speedWidthDp.dp + gap),
                    palette = palette,
                    voiceState = voiceState,
                    liveTranscript = liveTranscript,
                    statusBanner = statusBanner,
                    isRecording = isRecording,
                    replyTarget = replyTarget,
                    onOrbClick = onOrbClick,
                    onOrbCancel = onOrbCancel,
                    onTypingRequested = onTypingRequested,
                )
            } else {
                // Collapsed: the mic orb and the keyboard button float on the
                // corner nearest the old voice dock. The orb's first tap
                // expands the pile; the keyboard opens the phone input.
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(outerPadding)
                        .alpha(focusProgress),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    IduCarVoiceOrb(
                        palette = palette,
                        voiceState = voiceState,
                        isRecording = isRecording,
                        onClick = { agentExpanded = true },
                    )
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(
                                palette.surface.copy(
                                    alpha = IduCarMapFocusPolicy.SPEED_BACKGROUND_ALPHA,
                                ),
                            )
                            .clickable(onClick = onTypingRequested),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Keyboard,
                            contentDescription = "Escribir al asistente",
                            tint = palette.textPrimary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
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
                    bottom = (piles.speedDp + piles.bottomInsetDp + gap.value.roundToInt()).dp,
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

/**
 * R9c: the bottom pile. The speed, its unit and the odometer fill the dock's
 * exact height ([IduCarHomeLayout.DOCK_HEIGHT_DP]) so the pile's top and bottom
 * edges sit on the voice dock's lines. The fonts are sized to fit that height
 * without clipping, so the speed stays the largest number on the home.
 *
 * R9g: the big km/h stays on the left and the spare room on the right stacks
 * right-aligned rows (odometer, this drive's trip, next service).
 *
 * R10a: labels and values are much larger; the compact home drops the lowest
 * priority row instead of shrinking the type. The focus mode reuses the same
 * composable as a smaller, translucent chip with its own fixed size from
 * [IduCarMapFocusPolicy] and keeps the odometer and the trip rows. Tapping the
 * pile opens the vehicle data view ([CockpitTab.DETAIL]).
 */
@Composable
private fun SpeedPanel(
    modifier: Modifier,
    palette: CockpitPalette,
    speedChip: IduCarHomeChip,
    carData: IduCarCarData,
    compact: Boolean,
    focus: Boolean = false,
    translucent: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(IduCarTokens.largeRadius)
    val background = if (translucent) {
        palette.surface.copy(alpha = IduCarMapFocusPolicy.SPEED_BACKGROUND_ALPHA)
    } else {
        palette.surface
    }
    val style = IduCarCarDataPolicy.style(compact = compact, focus = focus)
    val rows = IduCarCarDataPolicy.visibleRows(carData.rows(), style.maxRows)
    Column(
        modifier = modifier
            .clip(shape)
            .background(background)
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        onClickLabel = "Abrir datos del vehículo",
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            )
            .padding(
                horizontal = style.horizontalPaddingDp.dp,
                vertical = 2.dp,
            ),
        verticalArrangement = Arrangement.Center,
    ) {
        if (focus) {
            SpeedReadout(
                palette = palette,
                speedChip = speedChip,
                fontSize = style.speedSp.sp,
                unitFontSize = style.unitSp.sp,
                unitBottomPadding = 1.dp,
            )
            if (rows.isNotEmpty()) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(style.rowSpacingDp.dp),
                ) {
                    rows.forEach { row ->
                        CarDataRow(row = row, palette = palette, style = style)
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // R9g: the unit sits under the number instead of beside it, so
                // the right-hand rows keep the width they need at 533x320.
                Column(horizontalAlignment = Alignment.Start) {
                    Text(
                        text = speedChip.value,
                        color = palette.textPrimary,
                        fontSize = style.speedSp.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                    Text(
                        text = "km/h",
                        color = palette.textSecondary,
                        fontSize = style.unitSp.sp,
                        maxLines = 1,
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(style.rowSpacingDp.dp),
                ) {
                    rows.forEach { row ->
                        CarDataRow(row = row, palette = palette, style = style)
                    }
                }
            }
        }
    }
}

@Composable
private fun SpeedReadout(
    palette: CockpitPalette,
    speedChip: IduCarHomeChip,
    fontSize: TextUnit,
    unitFontSize: TextUnit,
    unitBottomPadding: Dp,
) {
    Row(verticalAlignment = Alignment.Bottom) {
        Text(
            text = speedChip.value,
            color = palette.textPrimary,
            fontSize = fontSize,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = "km/h",
            color = palette.textSecondary,
            fontSize = unitFontSize,
            maxLines = 1,
            modifier = Modifier.padding(bottom = unitBottomPadding),
        )
    }
}

/**
 * R9g: one car-data row. The label yields space first (ellipsis) and the value
 * stays right-aligned, so the row never clips vertically inside the pile.
 *
 * R10a: sizes come from [IduCarCarDataPolicy.style]; the old 7/8 sp rows were
 * unreadable while driving.
 */
@Composable
private fun CarDataRow(
    row: IduCarCarDataRow,
    palette: CockpitPalette,
    style: IduCarCarDataPolicy.IduCarCarDataStyle,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = row.label,
            color = palette.textSecondary,
            fontSize = style.labelSp.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = row.value,
            color = palette.textPrimary,
            fontSize = style.valueSp.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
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

/**
 * R9f: the mic orb extracted so the focus mode can float it alone over the map
 * while the full dock stays composed underneath the focused map.
 */
@Composable
private fun IduCarVoiceOrb(
    modifier: Modifier = Modifier,
    palette: CockpitPalette,
    voiceState: CockpitVoiceState,
    isRecording: Boolean,
    onClick: () -> Unit,
) {
    val orbColor = voiceOrbColor(palette, voiceState, isRecording)
    Box(
        modifier = modifier
            .size(56.dp)
            .clip(CircleShape)
            .background(
                Brush.radialGradient(
                    listOf(orbColor, orbColor.copy(alpha = 0.35f)),
                ),
            )
            .border(2.dp, palette.glassHighlight.copy(alpha = 0.55f), CircleShape)
            .clickable(onClick = onClick),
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
}

private fun voiceOrbColor(
    palette: CockpitPalette,
    voiceState: CockpitVoiceState,
    isRecording: Boolean,
): Color = when {
    isRecording -> palette.danger
    voiceState == CockpitVoiceState.LISTENING -> palette.success
    voiceState == CockpitVoiceState.THINKING -> palette.warning
    voiceState == CockpitVoiceState.SPEAKING -> palette.accentSecondary
    else -> palette.accent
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
    onTypingRequested: () -> Unit,
) {
    var cancelDragActive by remember { mutableStateOf(false) }
    val cancelHintVisible = cancelDragActive &&
        (voiceState == CockpitVoiceState.THINKING || voiceState == CockpitVoiceState.LISTENING)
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
            IduCarVoiceOrb(
                palette = palette,
                voiceState = voiceState,
                isRecording = isRecording,
                onClick = onOrbClick,
            )
            Text(
                text = caption,
                color = palette.textPrimary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            // R9c: the car display has no practical keyboard; the host opens
            // the phone-side input screen on the phone's default display.
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onTypingRequested),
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
        records = listOf(
            MaintenanceRecord(
                id = "rec-preview",
                vehicleId = vehicle.id,
                title = "Cambio de aceite",
                dateIso = "2026-10-01",
                nextDueKm = 13_500,
            ),
        ),
        todayIso = "2026-12-03",
        alertsCount = 2,
        voiceState = CockpitVoiceState.IDLE,
        liveTranscript = "",
        statusBanner = "Toca el orbe o el botón del volante",
        isRecording = false,
        replyTarget = null,
        trip = IduCarTripState(
            startElapsedMs = SystemClock.elapsedRealtime() - 24 * 60_000L,
            distanceMeters = 12_340.0,
        ),
        modelRenderer = if (model) fakeModel else null,
        onSelectTab = {},
        onOrbClick = {},
    )
}
