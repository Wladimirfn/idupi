package com.idupi.app.ui.iducar

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Power
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.idupi.app.data.car.CarAlertGroup
import com.idupi.app.data.inbox.ReplyActionRegistry
import com.idupi.app.data.lan.LanAction
import com.idupi.app.data.lan.LanDevice
import com.idupi.app.domain.model.InboxImportance

/**
 * R8: 850 ms breathing scale for the voice orb. Only composed while the
 * assistant is listening or thinking; at idle the orb is static.
 */
@Composable
private fun rememberOrbPulse(): Float {
    val transition = rememberInfiniteTransition(label = "orb_pulse")
    val pulse by transition.animateFloat(
        initialValue = 1f,
        targetValue = 1.09f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "orb_scale",
    )
    return pulse
}

@Composable
internal fun VoiceCoreStage(
    modifier: Modifier,
    palette: CockpitPalette,
    voiceState: CockpitVoiceState,
    liveTranscript: String,
    statusBanner: String,
    isRecording: Boolean,
    replyTarget: PendingVoiceReply?,
    compact: Boolean,
    projectedCarDisplay: Boolean,
    onOrbClick: () -> Unit,
    onOrbCancel: () -> Unit,
    onReadSummary: () -> Unit,
    onToggleRecorder: () -> Unit,
    onVehicleStatus: () -> Unit,
) {
    var cancelDragActive by remember { mutableStateOf(false) }
    val cancelHintVisible = cancelDragActive &&
        (voiceState == CockpitVoiceState.THINKING || voiceState == CockpitVoiceState.LISTENING)
    // R8: the pulse only exists while the assistant is listening or thinking.
    // An infinite transition left running at idle keeps the whole stage
    // recomposing every frame, which is exactly the parked idle cost this
    // task removes.
    val pulseActive = voiceState == CockpitVoiceState.LISTENING ||
        voiceState == CockpitVoiceState.THINKING
    val pulseScale = if (pulseActive) rememberOrbPulse() else 1f

    val orbColor = when {
        isRecording -> palette.danger
        voiceState == CockpitVoiceState.LISTENING -> palette.success
        voiceState == CockpitVoiceState.THINKING -> palette.warning
        voiceState == CockpitVoiceState.SPEAKING -> palette.accentSecondary
        else -> palette.accent
    }
    val orbCaption = when {
        replyTarget != null -> "Respondiendo a ${replyTarget.senderLabel}"
        isRecording -> "Grabando nota de voz"
        voiceState == CockpitVoiceState.LISTENING -> "Escuchando… habla ahora"
        voiceState == CockpitVoiceState.THINKING -> "Pensando…"
        voiceState == CockpitVoiceState.SPEAKING -> "Hablando (toca para callar)"
        else -> "Toca o pulsa el volante"
    }

    Card(
        modifier = modifier,
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = palette.surface),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(if (compact) 12.dp else 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp),
            ) {
                val orbInteraction = remember { MutableInteractionSource() }
                Box(
                    modifier = Modifier
                        .size(if (compact) 92.dp else 124.dp)
                        .scale(pulseScale)
                        .clip(CircleShape)
                        .background(Brush.radialGradient(listOf(orbColor, orbColor.copy(alpha = 0.35f))))
                        .border(2.5.dp, Color.White.copy(alpha = 0.35f), CircleShape)
                        .then(Modifier.carFocusRing(orbInteraction, CircleShape, palette.accentSecondary, width = 3.dp))
                        .orbCancelGesture(
                            onDraggingChanged = { cancelDragActive = it },
                            onCancel = onOrbCancel,
                        )
                        .clickable(
                            interactionSource = orbInteraction,
                            indication = LocalIndication.current,
                            onClick = onOrbClick,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = when (voiceState) {
                            CockpitVoiceState.SPEAKING -> Icons.AutoMirrored.Filled.VolumeUp
                            else -> Icons.Default.Mic
                        },
                        contentDescription = "Hablar con IDUPI",
                        tint = Color.White,
                        modifier = Modifier.size(if (compact) 42.dp else 54.dp),
                    )
                }
                Text(
                    text = orbCaption,
                    color = orbColor,
                    fontSize = if (compact) 14.sp else 16.sp,
                    fontWeight = FontWeight.Bold,
                )
                if (cancelHintVisible) {
                    Text(
                        text = "Desliza para cancelar",
                        color = palette.textSecondary,
                        fontSize = 11.sp,
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(vertical = 6.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(palette.surfaceElevated)
                    .padding(12.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (liveTranscript.isNotBlank()) {
                    Text(
                        text = "«$liveTranscript»",
                        color = palette.accentSecondary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Text(
                    text = statusBanner,
                    color = palette.textPrimary,
                    fontSize = if (compact) 14.sp else 16.sp,
                    lineHeight = if (compact) 19.sp else 22.sp,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                CockpitActionPill(
                    modifier = Modifier.weight(1f),
                    icon = Icons.AutoMirrored.Filled.VolumeUp,
                    label = if (compact) "Resumen" else "Resumen IA",
                    containerColor = palette.accent.copy(alpha = 0.2f),
                    contentColor = palette.textPrimary,
                    compact = compact,
                    projectedCarDisplay = projectedCarDisplay,
                    onClick = onReadSummary,
                )
                CockpitActionPill(
                    modifier = Modifier.weight(1f),
                    icon = if (isRecording) Icons.Default.Stop else Icons.Default.FiberManualRecord,
                    label = if (isRecording) "Parar" else "Grabar",
                    containerColor = if (isRecording) palette.danger else palette.surfaceElevated,
                    contentColor = if (isRecording) Color.White else palette.textPrimary,
                    compact = compact,
                    projectedCarDisplay = projectedCarDisplay,
                    onClick = onToggleRecorder,
                )
                CockpitActionPill(
                    modifier = Modifier.weight(1f),
                    icon = Icons.Default.DirectionsCar,
                    label = if (compact) "Auto" else "Mi auto",
                    containerColor = palette.surfaceElevated,
                    contentColor = palette.textPrimary,
                    compact = compact,
                    projectedCarDisplay = projectedCarDisplay,
                    onClick = onVehicleStatus,
                )
            }
        }
    }
}

@Composable
private fun CockpitActionPill(
    modifier: Modifier,
    icon: ImageVector,
    label: String,
    containerColor: Color,
    contentColor: Color,
    compact: Boolean,
    projectedCarDisplay: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .height(if (projectedCarDisplay) 56.dp else if (compact) 44.dp else 50.dp)
            .clip(shape)
            .background(containerColor)
            .then(Modifier.carFocusRing(interaction, shape, contentColor))
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                onClick = onClick,
            )
            .padding(horizontal = if (compact) 6.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = label, tint = contentColor, modifier = Modifier.size(if (compact) 17.dp else 20.dp))
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = label,
            color = contentColor,
            fontSize = if (compact) 12.sp else 13.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun AlertsPanel(
    modifier: Modifier,
    palette: CockpitPalette,
    groups: List<CarAlertGroup>,
    remoteReplyableKeys: Set<String>?,
    filteredNoiseCount: Int,
    compact: Boolean,
    projectedCarDisplay: Boolean,
    onReadAlert: (CarAlertGroup) -> Unit,
    onVoiceReplyAlert: (CarAlertGroup) -> Unit,
    onDismissAlert: (CarAlertGroup) -> Unit,
    onDismissAll: () -> Unit,
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = palette.surface),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(if (compact) 10.dp else 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (groups.isEmpty()) "Sin alertas pendientes" else "Alertas (${groups.size})",
                        color = palette.textPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    if (filteredNoiseCount > 0) {
                        Text(
                            text = "$filteredNoiseCount avisos de ruido filtrados",
                            color = palette.textSecondary,
                            fontSize = 12.sp,
                        )
                    }
                }
                if (groups.isNotEmpty()) {
                    val clearShape = RoundedCornerShape(12.dp)
                    val clearInteraction = remember { MutableInteractionSource() }
                    OutlinedButton(
                        onClick = onDismissAll,
                        modifier = Modifier
                            .then(if (projectedCarDisplay) Modifier.heightIn(min = 56.dp) else Modifier)
                            .then(Modifier.carFocusRing(clearInteraction, clearShape, palette.accentSecondary)),
                        shape = clearShape,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        interactionSource = clearInteraction,
                    ) {
                        Text("Limpiar", color = palette.textSecondary, fontSize = 12.sp)
                    }
                }
            }

            if (groups.isEmpty()) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(Icons.Default.Check, contentDescription = null, tint = palette.success, modifier = Modifier.size(38.dp))
                        Text("Camino despejado · Sin mensajes pendientes", color = palette.textSecondary, fontSize = 15.sp)
                    }
                }
            } else {
                LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(groups, key = { it.conversationKey }) { group ->
                        val canReply = if (remoteReplyableKeys != null) {
                            group.conversationKey in remoteReplyableKeys
                        } else {
                            ReplyActionRegistry.has(group.conversationKey)
                        }
                        DrivingAlertCard(
                            group = group,
                            palette = palette,
                            canReply = canReply,
                            compact = compact,
                            projectedCarDisplay = projectedCarDisplay,
                            onRead = { onReadAlert(group) },
                            onReply = { onVoiceReplyAlert(group) },
                            onDismiss = { onDismissAlert(group) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DrivingAlertCard(
    group: CarAlertGroup,
    palette: CockpitPalette,
    canReply: Boolean,
    compact: Boolean,
    projectedCarDisplay: Boolean,
    onRead: () -> Unit,
    onReply: () -> Unit,
    onDismiss: () -> Unit,
) {
    val isHigh = group.newest.importance == InboxImportance.HIGH
    val borderColor = if (isHigh) palette.danger.copy(alpha = 0.7f) else palette.border
    val preview = group.newest.summary.ifBlank { group.newest.text }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(palette.surfaceElevated)
            .border(1.dp, borderColor, RoundedCornerShape(16.dp))
            .padding(if (compact) 9.dp else 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = group.senderLabel,
                color = palette.textPrimary,
                fontSize = if (compact) 14.sp else 16.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            val effectiveCount = maxOf(group.count, group.newest.stackCount)
            Text(
                text = if (effectiveCount > 1) "${group.appLabel} · $effectiveCount" else group.appLabel,
                color = if (isHigh) palette.danger else palette.textSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Text(
            text = preview,
            color = palette.textSecondary,
            fontSize = if (compact) 12.sp else 14.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val readShape = RoundedCornerShape(12.dp)
            val readInteraction = remember { MutableInteractionSource() }
            Button(
                onClick = onRead,
                shape = readShape,
                contentPadding = PaddingValues(horizontal = if (compact) 8.dp else 12.dp, vertical = 6.dp),
                colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = Color.White),
                modifier = Modifier
                    .weight(1f)
                    .then(if (projectedCarDisplay) Modifier.heightIn(min = 56.dp) else Modifier)
                    .then(Modifier.carFocusRing(readInteraction, readShape, palette.accentSecondary)),
                interactionSource = readInteraction,
            ) {
                Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Leer", fontSize = if (compact) 12.sp else 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
            }
            if (canReply) {
                val replyShape = RoundedCornerShape(12.dp)
                val replyInteraction = remember { MutableInteractionSource() }
                Button(
                    onClick = onReply,
                    shape = replyShape,
                    contentPadding = PaddingValues(horizontal = if (compact) 8.dp else 12.dp, vertical = 6.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = palette.success, contentColor = Color.White),
                    modifier = Modifier
                        .weight(1.1f)
                        .then(if (projectedCarDisplay) Modifier.heightIn(min = 56.dp) else Modifier)
                        .then(Modifier.carFocusRing(replyInteraction, replyShape, palette.accentSecondary)),
                    interactionSource = replyInteraction,
                ) {
                    Icon(Icons.AutoMirrored.Filled.Reply, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        if (compact) "Resp." else "Responder",
                        fontSize = if (compact) 12.sp else 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            val dismissShape = RoundedCornerShape(12.dp)
            val dismissInteraction = remember { MutableInteractionSource() }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .size(if (projectedCarDisplay) 56.dp else if (compact) 38.dp else 44.dp)
                    .clip(dismissShape)
                    .background(palette.surface)
                    .then(Modifier.carFocusRing(dismissInteraction, dismissShape, palette.accentSecondary)),
                interactionSource = dismissInteraction,
            ) {
                Icon(Icons.Default.Check, contentDescription = "Descartar", tint = palette.textSecondary)
            }
        }
    }
}

@Composable
internal fun CarHomeControlPanel(
    modifier: Modifier,
    palette: CockpitPalette,
    devices: List<LanDevice>,
    feedback: String?,
    projectedCarDisplay: Boolean,
    onRunAction: (LanDevice, LanAction) -> Unit,
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = palette.surface),
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Hogar desde el auto",
                    color = palette.textPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                if (!feedback.isNullOrBlank()) {
                    Text(
                        text = feedback,
                        color = palette.accentSecondary,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (devices.isEmpty()) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(
                        "Sin equipos domóticos detectados aún. Escanea tu Wi-Fi en la pestaña Hogar.",
                        color = palette.textSecondary,
                        fontSize = 15.sp,
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 220.dp),
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(devices, key = { it.id }) { device ->
                        Column(
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(palette.surfaceElevated)
                                .border(1.dp, palette.border, RoundedCornerShape(16.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = device.name,
                                color = palette.textPrimary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${device.kind.label} · ${device.ip}",
                                color = palette.textSecondary,
                                fontSize = 12.sp,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if ("power_on" in device.capabilities) {
                                    val onShape = RoundedCornerShape(12.dp)
                                    val onInteraction = remember { MutableInteractionSource() }
                                    Button(
                                        onClick = { onRunAction(device, LanAction.PowerOn) },
                                        shape = onShape,
                                        colors = ButtonDefaults.buttonColors(containerColor = palette.success, contentColor = Color.White),
                                        modifier = Modifier
                                            .weight(1f)
                                            .then(if (projectedCarDisplay) Modifier.heightIn(min = 56.dp) else Modifier)
                                            .then(Modifier.carFocusRing(onInteraction, onShape, palette.accentSecondary)),
                                        interactionSource = onInteraction,
                                    ) {
                                        Icon(Icons.Default.Power, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("ON", fontWeight = FontWeight.Bold)
                                    }
                                }
                                if ("power_off" in device.capabilities) {
                                    val offShape = RoundedCornerShape(12.dp)
                                    val offInteraction = remember { MutableInteractionSource() }
                                    Button(
                                        onClick = { onRunAction(device, LanAction.PowerOff) },
                                        shape = offShape,
                                        colors = ButtonDefaults.buttonColors(containerColor = palette.surface, contentColor = palette.textPrimary),
                                        modifier = Modifier
                                            .weight(1f)
                                            .then(if (projectedCarDisplay) Modifier.heightIn(min = 56.dp) else Modifier)
                                            .then(Modifier.carFocusRing(offInteraction, offShape, palette.accentSecondary)),
                                        interactionSource = offInteraction,
                                    ) {
                                        Icon(Icons.Default.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("OFF", fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * R7d: a short drag in any direction that starts on the voice dock cancels
 * the request in flight. [onDraggingChanged] reports the drag so the dock can
 * show the "Desliza para cancelar" hint only while THINKING/LISTENING.
 *
 * The gesture measures the straight distance from the first touch, so slow
 * projected touch streams still count. Its callbacks are read through
 * rememberUpdatedState: keying pointerInput on a fresh lambda restarted the
 * detector on every recomposition and dropped the drag halfway.
 */
@Composable
internal fun Modifier.orbCancelGesture(
    onDraggingChanged: (Boolean) -> Unit,
    onCancel: () -> Unit,
): Modifier {
    val thresholdPx = with(LocalDensity.current) { ORB_CANCEL_DRAG_DP.dp.toPx() }
    val latestDragging by rememberUpdatedState(onDraggingChanged)
    val latestCancel by rememberUpdatedState(onCancel)
    return pointerInput(thresholdPx) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var dragging = false
            var distance = 0f
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                distance = (change.position - down.position).getDistance()
                if (!dragging && distance > viewConfiguration.touchSlop) {
                    dragging = true
                    latestDragging(true)
                }
                // Consuming the moves cancels the orb's own click.
                if (dragging) change.consume()
                if (!change.pressed) break
            }
            if (dragging) {
                latestDragging(false)
                if (distance >= thresholdPx) latestCancel()
            }
        }
    }
}

private const val ORB_CANCEL_DRAG_DP = 36
