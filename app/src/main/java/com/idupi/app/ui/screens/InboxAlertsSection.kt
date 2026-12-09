package com.idupi.app.ui.screens

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.idupi.app.data.car.CarConnectionKind
import com.idupi.app.data.edition.EditionFeatures
import com.idupi.app.data.car.CarConnectionMonitor
import com.idupi.app.data.car.CarMessagingBridge
import com.idupi.app.data.inbox.InboxCaptureState
import com.idupi.app.data.inbox.InboxNotificationType
import com.idupi.app.data.inbox.InstalledApp
import com.idupi.app.data.inbox.ai.OnDeviceAiAvailability
import com.idupi.app.data.inbox.ai.OnDeviceAiEngineKind
import com.idupi.app.data.inbox.ai.OnDeviceAiModelPreset
import com.idupi.app.data.inbox.ai.OnDeviceAiState
import com.idupi.app.data.inbox.isInboxListenerEnabled
import com.idupi.app.data.inbox.notificationListenerSettingsIntent
import com.idupi.app.data.inbox.quiet.QuietChannelState
import com.idupi.app.data.settings.SilencedChats
import com.idupi.app.data.inbox.chat.RecentConversation
import com.idupi.app.data.inbox.requestInboxListenerRebind
import com.idupi.app.domain.model.InboxImportance
import com.idupi.app.domain.model.InboxSettings
import com.idupi.app.domain.model.BubbleAlertLevel
import com.idupi.app.ui.screens.settings.SettingsCategoryRow
import com.idupi.app.ui.screens.settings.SettingsRoute
import com.idupi.app.ui.screens.settings.SettingsSubScreen
import com.idupi.app.ui.screens.settings.SettingsSubScreenScaffold
import com.idupi.app.ui.screens.settings.analystSummary
import com.idupi.app.ui.screens.settings.captureStatusSummary
import com.idupi.app.ui.screens.settings.followedAppsSummary
import com.idupi.app.ui.screens.settings.inboxRulesSummary
import com.idupi.app.ui.theme.AppShapes
import com.idupi.app.ui.theme.AppSpacing
import com.idupi.app.ui.theme.AppTypography
import com.idupi.app.ui.theme.PrimaryIndigo
import com.idupi.app.ui.theme.SlateBg
import com.idupi.app.ui.theme.SlateBorder
import com.idupi.app.ui.theme.SlateCard
import com.idupi.app.ui.theme.StatusConnected
import com.idupi.app.ui.theme.StatusError
import com.idupi.app.ui.theme.StatusWorking
import com.idupi.app.ui.theme.TextPrimary
import com.idupi.app.ui.theme.TextSecondary
import com.idupi.app.viewmodel.InboxAgentConfigState
import com.idupi.app.viewmodel.InboxCaptureActionState
import com.idupi.app.viewmodel.InboxSettingsViewModel

/**
 * Ajustes > ALERTAS (phone-inbox T5, settings redesign T4): the settings that
 * need no extra room stay inline — notification access, shade clearing,
 * reminders and auto-reply. The long blocks (followed apps, silenced chats, the
 * PC analyst and capture diagnostics) are rows that open their own screen.
 *
 * Every phone-side switch is persisted on change; the agent/model/effort is
 * read from the server when this section appears and saved with an explicit
 * button because it changes what runs on the owner's PC.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun InboxAlertsSection(
    viewModel: InboxSettingsViewModel,
    onOpenRoute: (SettingsRoute) -> Unit,
) {
    val settings by viewModel.inboxSettings.collectAsState()
    val config by viewModel.agentConfig.collectAsState()
    val captureStatus by viewModel.captureStatus.collectAsState()
    val quietState by viewModel.quietState.collectAsState()
    val onDeviceAiState by viewModel.onDeviceAiState.collectAsState()
    val carConnectionKind by viewModel.carConnectionKind.collectAsState()
    val context = LocalContext.current
    val listenerEnabled = rememberListenerAccess()

    LaunchedEffect(Unit) {
        viewModel.loadConfig()
        viewModel.refreshCaptureStatus()
        viewModel.loadInstalledApps()
        viewModel.refreshOnDeviceAiStatus()
    }

    SettingsSection {
        NotificationAccessCard(
            enabled = listenerEnabled,
            onOpenSettings = {
                val intent = notificationListenerSettingsIntent()
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(intent) }
            }
        )

        SettingsCategoryRow(
            icon = Icons.Default.Visibility,
            title = "Estado de captura",
            summary = captureStatusSummary(captureStatus),
            onClick = { onOpenRoute(SettingsRoute.CaptureStatus) },
        )

        ShadeClearingCard(
            enabled = settings.clearCapturedFromShade,
            onToggle = viewModel::setClearCapturedFromShade
        )

        ShadeToggleCard(
            title = "Ocultar de la barra lo que IDUPI filtra",
            description = "Las promociones, los silenciados y los resúmenes no aparecen en la " +
                "barra del teléfono: quedan solo en IDUPI. Nunca se ocultan llamadas, alarmas, " +
                "navegación, multimedia, códigos de verificación ni lo que marques como importante.",
            enabled = settings.hideFilteredFromShade,
            onToggle = viewModel::setHideFilteredFromShade,
        )

        WaterDropSoundCard(
            enabled = settings.waterDropNotificationsEnabled,
            onToggle = viewModel::setWaterDropNotificationsEnabled
        )

        SettingsCategoryRow(
            icon = Icons.Default.Apps,
            title = "Apps a seguir",
            summary = followedAppsSummary(settings.followedApps.size),
            onClick = { onOpenRoute(SettingsRoute.FollowedApps) },
        )

        // Muting other apps' channels runs through the phone shell.
        if (EditionFeatures.phoneShell) QuietAlertsCard(
            enabled = settings.quietAlertsEnabled,
            state = quietState,
            onToggle = viewModel::setQuietAlertsEnabled,
        )

        SettingsCategoryRow(
            icon = Icons.Default.NotificationsOff,
            title = "Silenciados e importantes",
            summary = inboxRulesSummary(
                silenced = settings.silencedApps.size + settings.silencedConversations.size +
                    settings.silencedTypes.size,
                vip = settings.vipApps.size + settings.vipConversations.size +
                    settings.vipTypes.size,
            ),
            onClick = { onOpenRoute(SettingsRoute.SilencedChats) },
        )

        RemindersCard(
            settings = settings,
            onIntervalSelect = viewModel::setReminderInterval,
            onMinImportanceSelect = viewModel::setRemindMinImportance
        )

        if (EditionFeatures.phoneControl) BubbleAlertsCard(
            level = settings.bubbleAlertLevel,
            onSelect = viewModel::setBubbleAlertLevel
        )

        GroupDigestCard(
            config = config,
            onSelect = viewModel::setGroupDigestMinutes
        )

        AutoReplyCard(
            settings = settings,
            onEnabledChange = viewModel::setAutoReplyEnabled,
            onDelaySelect = viewModel::setAutoReplyDelay,
            onTemplateSave = viewModel::setAutoReplyTemplate
        )

        SettingsCategoryRow(
            icon = Icons.Default.Computer,
            title = "Analista en la PC",
            summary = analystSummary(config),
            onClick = { onOpenRoute(SettingsRoute.AlertAnalyst) },
        )

        OnDeviceAiCard(
            enabled = settings.onDeviceOfflineAiEnabled,
            state = onDeviceAiState,
            onToggle = viewModel::setOnDeviceOfflineAiEnabled,
            onSelectModel = viewModel::selectOnDeviceAiModel,
            onDownload = viewModel::downloadOnDeviceAiModel,
            onCancelDownload = viewModel::cancelOnDeviceAiDownload,
            onDeleteModel = viewModel::deleteOnDeviceAiModel,
            onTest = viewModel::runOnDeviceAiSelfTest,
        )

        if (EditionFeatures.iduCar) AndroidAutoCard(
            connectionKind = carConnectionKind,
            alertsEnabled = settings.androidAutoAlertsEnabled,
            assistantCardEnabled = settings.androidAutoAssistantCardEnabled,
            onAlertsToggle = viewModel::setAndroidAutoAlertsEnabled,
            onAssistantCardToggle = viewModel::setAndroidAutoAssistantCardEnabled,
            onSendTestCard = {
                val posted = CarMessagingBridge.postAssistantCard(
                    context = context,
                    alertUser = true,
                )
                Toast.makeText(
                    context,
                    if (posted) {
                        "Tarjeta de voz enviada. En Android Auto toca Responder para hablarle a IDUPI."
                    } else {
                        "Activa el permiso de notificaciones de IDUPI para enviar tarjetas al auto."
                    },
                    Toast.LENGTH_LONG,
                ).show()
            },
        )
    }
}

@Composable
private fun AndroidAutoCard(
    connectionKind: CarConnectionKind,
    alertsEnabled: Boolean,
    assistantCardEnabled: Boolean,
    onAlertsToggle: (Boolean) -> Unit,
    onAssistantCardToggle: (Boolean) -> Unit,
    onSendTestCard: () -> Unit,
) {
    val isConnected = connectionKind != CarConnectionKind.NOT_CONNECTED
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card,
    ) {
        Column(
            modifier = Modifier
                .padding(AppSpacing.cardPadding)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
        ) {
            Text("Android Auto", style = AppTypography.bodyLarge, color = TextPrimary)
            Text(
                text = CarConnectionMonitor.statusLabel(connectionKind),
                style = AppTypography.bodySmall,
                color = if (isConnected) StatusConnected else TextSecondary,
            )
            Text(
                text = "En Android Auto IDUPI muestra grilla rápida, botones directos en pantalla (Hablar, Resumen IA, Grabar), resumen agrupado con filtro anti-ruido y dictado manos libres con doble toque en Siguiente/Play del volante o con el botón lateral del teléfono.",
                style = AppTypography.bodySmall,
                color = TextSecondary,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Avisos por voz en el auto", style = AppTypography.bodyLarge, color = TextPrimary)
                    Text(
                        text = "Envía alertas como tarjetas de respuesta rápida solo mientras estás conectado.",
                        style = AppTypography.labelSmall,
                        color = TextSecondary,
                    )
                }
                Switch(checked = alertsEnabled, onCheckedChange = onAlertsToggle)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Tarjeta rápida del asistente al conectar", style = AppTypography.bodyLarge, color = TextPrimary)
                    Text(
                        text = "Deja lista una tarjeta de IDUPI para hablarle desde la pantalla del auto.",
                        style = AppTypography.labelSmall,
                        color = TextSecondary,
                    )
                }
                Switch(checked = assistantCardEnabled, onCheckedChange = onAssistantCardToggle)
            }
            OutlinedButton(
                onClick = onSendTestCard,
                modifier = Modifier.fillMaxWidth(),
                shape = AppShapes.button,
            ) {
                Text("Enviar tarjeta de voz ahora", style = AppTypography.bodySmall, color = TextPrimary)
            }
            Text(
                text = "Primera vez (APK fuera de Play Store): entra a Ajustes del teléfono > Dispositivos conectados > Android Auto, toca «Versión» 10 veces, abre ⋮ > Ajustes de desarrollador y activa «Fuentes desconocidas». Luego conecta el cable USB en tu auto.",
                style = AppTypography.labelSmall,
                color = TextSecondary,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OnDeviceAiCard(
    enabled: Boolean,
    state: OnDeviceAiState,
    onToggle: (Boolean) -> Unit,
    onSelectModel: (OnDeviceAiModelPreset) -> Unit,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onDeleteModel: (OnDeviceAiModelPreset) -> Unit,
    onTest: () -> Unit,
) {
    val engineLabel = when (state.engineKind) {
        OnDeviceAiEngineKind.AICORE -> "Gemini Nano (AICore)"
        OnDeviceAiEngineKind.LITERT_GPU -> "LiteRT-LM · GPU"
        OnDeviceAiEngineKind.LITERT_CPU -> "LiteRT-LM · CPU"
        OnDeviceAiEngineKind.NONE -> ""
    }
    val statusText = when (state.availability) {
        OnDeviceAiAvailability.AVAILABLE ->
            if (engineLabel.isNotEmpty()) "Listo · $engineLabel" else "Listo · LiteRT-LM"
        OnDeviceAiAvailability.DOWNLOADABLE ->
            if (state.engineKind == OnDeviceAiEngineKind.AICORE) {
                "Compatible · Gemini Nano listo para descargar"
            } else {
                "Compatible · Listo para descargar (${state.selectedModel.sizeLabel})"
            }
        OnDeviceAiAvailability.DOWNLOADING -> {
            val pct = state.downloadProgressPercent
            val dl = state.downloadedMb
            val tot = state.totalMb
            when {
                pct != null && dl != null && tot != null -> "Descargando ($pct% · $dl / $tot MB)…"
                pct != null -> "Descargando modelo ($pct%)…"
                else -> "Descargando modelo…"
            }
        }
        OnDeviceAiAvailability.CHECKING,
        OnDeviceAiAvailability.UNKNOWN,
        -> "Comprobando hardware del teléfono…"
        OnDeviceAiAvailability.UNAVAILABLE -> "No compatible en este teléfono"
    }
    val statusColor = when (state.availability) {
        OnDeviceAiAvailability.AVAILABLE -> StatusConnected
        OnDeviceAiAvailability.DOWNLOADABLE,
        OnDeviceAiAvailability.DOWNLOADING,
        OnDeviceAiAvailability.CHECKING,
        OnDeviceAiAvailability.UNKNOWN,
        -> StatusWorking
        OnDeviceAiAvailability.UNAVAILABLE -> TextSecondary
    }
    val usesLiteRtPicker = state.isHardwareSupported && state.engineKind != OnDeviceAiEngineKind.AICORE
    var pendingDeletePreset by remember { mutableStateOf<OnDeviceAiModelPreset?>(null) }

    pendingDeletePreset?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeletePreset = null },
            title = { Text("Borrar ${target.shortLabel}", style = AppTypography.titleMedium) },
            text = {
                Text(
                    "Se liberarán ${target.sizeLabel} de almacenamiento interno. Podrás volver a descargarlo cuando quieras.",
                    style = AppTypography.bodySmall,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeletePreset = null
                        onDeleteModel(target)
                    },
                ) {
                    Text("Borrar", color = StatusError)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeletePreset = null }) {
                    Text("Cancelar")
                }
            },
        )
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card
    ) {
        Column(
            modifier = Modifier
                .padding(AppSpacing.cardPadding)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("IA en el dispositivo (offline)", style = AppTypography.bodyLarge, color = TextPrimary)
                    Text(text = statusText, style = AppTypography.bodySmall, color = statusColor)
                    state.hardwareSummary?.takeIf { it.isNotBlank() }?.let { hw ->
                        Text(text = "Equipo: $hw", style = AppTypography.labelSmall, color = TextSecondary)
                    }
                }
                Switch(
                    checked = enabled && state.availability != OnDeviceAiAvailability.UNAVAILABLE,
                    enabled = state.isHardwareSupported,
                    onCheckedChange = onToggle,
                )
            }
            Text(
                text = when (state.availability) {
                    OnDeviceAiAvailability.UNAVAILABLE ->
                        "Requiere un teléfono de 64 bits con al menos 6 GB de RAM. " +
                            "Sin conexión a tu PC, los avisos seguirán guardándose sin resumen local."
                    else ->
                        "Cuando la PC no está conectada, resume conversaciones apiladas directamente en este teléfono sin enviar datos fuera."
                },
                style = AppTypography.bodySmall,
                color = TextSecondary
            )

            if (usesLiteRtPicker) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.xs),
                ) {
                    OnDeviceAiModelPreset.entries.forEach { preset ->
                        val selected = preset == state.selectedModel
                        val downloaded = preset in state.downloadedModels
                        val label = buildString {
                            append(preset.shortLabel)
                            append(" (${preset.sizeLabel})")
                            if (downloaded) append(" ✓")
                        }
                        FilterChip(
                            selected = selected,
                            enabled = state.availability != OnDeviceAiAvailability.DOWNLOADING && !state.isTesting,
                            onClick = { onSelectModel(preset) },
                            label = { Text(label, style = AppTypography.labelSmall) },
                        )
                    }
                }
            }

            if (state.availability == OnDeviceAiAvailability.DOWNLOADING) {
                val pct = state.downloadProgressPercent
                if (pct != null) {
                    LinearProgressIndicator(
                        progress = { (pct / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                        color = PrimaryIndigo,
                        trackColor = SlateBorder,
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = PrimaryIndigo,
                        trackColor = SlateBorder,
                    )
                }
                if (usesLiteRtPicker) {
                    OutlinedButton(
                        onClick = onCancelDownload,
                        modifier = Modifier.fillMaxWidth(),
                        shape = AppShapes.button,
                    ) {
                        Text("Cancelar descarga", style = AppTypography.bodySmall, color = TextPrimary)
                    }
                }
            }

            state.testResult?.takeIf { it.isNotBlank() }?.let { result ->
                Text(text = result, style = AppTypography.bodySmall, color = StatusConnected)
            }
            state.detail?.takeIf { it.isNotBlank() }?.let { detail ->
                Text(text = detail, style = AppTypography.bodySmall, color = StatusError)
            }

            if (state.availability == OnDeviceAiAvailability.DOWNLOADABLE) {
                Button(
                    onClick = onDownload,
                    modifier = Modifier.fillMaxWidth(),
                    shape = AppShapes.button,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PrimaryIndigo,
                        contentColor = Color.White
                    )
                ) {
                    Text(
                        if (state.engineKind == OnDeviceAiEngineKind.AICORE) {
                            "Descargar Gemini Nano (AICore)"
                        } else {
                            "Descargar ${state.selectedModel.shortLabel} (${state.selectedModel.sizeLabel})"
                        },
                        style = AppTypography.bodySmall,
                    )
                }
            }

            if (state.availability == OnDeviceAiAvailability.AVAILABLE) {
                Button(
                    onClick = onTest,
                    enabled = !state.isTesting,
                    modifier = Modifier.fillMaxWidth(),
                    shape = AppShapes.button,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PrimaryIndigo,
                        contentColor = Color.White
                    )
                ) {
                    Text(
                        if (state.isTesting) "Probando…" else "Probar resumen offline",
                        style = AppTypography.bodySmall,
                    )
                }
            }

            if (usesLiteRtPicker && state.downloadedModels.isNotEmpty()) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.xs),
                ) {
                    Text(
                        text = "Modelos descargados en este teléfono",
                        style = AppTypography.labelSmall,
                        color = TextSecondary,
                    )
                    OnDeviceAiModelPreset.entries
                        .filter { it in state.downloadedModels }
                        .forEach { downloadedPreset ->
                            val isActive = downloadedPreset == state.selectedModel
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (isActive) {
                                            "${downloadedPreset.title} · Activo"
                                        } else {
                                            downloadedPreset.title
                                        },
                                        style = AppTypography.bodySmall,
                                        color = TextPrimary,
                                    )
                                    Text(
                                        text = "${downloadedPreset.sizeLabel} en almacenamiento interno",
                                        style = AppTypography.labelSmall,
                                        color = TextSecondary,
                                    )
                                }
                                TextButton(
                                    onClick = { pendingDeletePreset = downloadedPreset },
                                    enabled = state.availability != OnDeviceAiAvailability.DOWNLOADING && !state.isTesting,
                                ) {
                                    Text(
                                        text = "Borrar",
                                        style = AppTypography.labelSmall,
                                        color = StatusError,
                                    )
                                }
                            }
                        }
                }
            }
        }
    }
}

@Composable
private fun NotificationAccessCard(enabled: Boolean, onOpenSettings: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card
    ) {
        Column(
            modifier = Modifier
                .padding(AppSpacing.cardPadding)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .background(SlateBorder, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Notifications,
                        contentDescription = null,
                        tint = if (enabled) StatusConnected else StatusError
                    )
                }
                Spacer(modifier = Modifier.width(AppSpacing.lg))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Acceso a notificaciones",
                        style = AppTypography.bodyLarge,
                        color = TextPrimary
                    )
                    Text(
                        text = if (enabled) "Activado" else "Desactivado",
                        style = AppTypography.bodySmall,
                        color = if (enabled) StatusConnected else StatusError
                    )
                }
            }
            if (!enabled) {
                Text(
                    text = "Necesario para leer las notificaciones de las apps que sigues. " +
                        "Sin acceso, la app no recibe mensajes ni puede responder.",
                    style = AppTypography.bodySmall,
                    color = TextSecondary
                )
                Button(
                    onClick = onOpenSettings,
                    modifier = Modifier.fillMaxWidth(),
                    shape = AppShapes.button,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PrimaryIndigo,
                        contentColor = Color.White
                    )
                ) {
                    Text("Dar acceso a notificaciones", style = AppTypography.bodySmall)
                }
            }
        }
    }
}

/**
 * Live capture state (inbox capture fix T1): whether the listener is really
 * bound, the last capture and upload result, how many retries are waiting, and
 * the two recovery actions. "Escuchando" is diagnostics state, not the
 * permission the access card above shows.
 */
@Composable
private fun CaptureStatusCard(
    enabled: Boolean,
    status: InboxCaptureState,
    action: InboxCaptureActionState,
    onScanNow: () -> Unit,
    onReconnect: () -> Unit
) {
    val now = System.currentTimeMillis()
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card
    ) {
        Column(
            modifier = Modifier
                .padding(AppSpacing.cardPadding)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
        ) {
            Text("Estado de captura", style = AppTypography.bodyLarge, color = TextPrimary)
            Text(
                text = "Escuchando: ${if (status.listenerConnected) "sí" else "no"}",
                style = AppTypography.bodySmall,
                color = if (status.listenerConnected) StatusConnected else StatusError
            )
            if (!status.listenerConnected) {
                Text(
                    text = if (enabled) {
                        "Android desconectó el lector; toca Reconectar"
                    } else {
                        "Sin acceso a notificaciones, el lector no puede escuchar."
                    },
                    style = AppTypography.bodySmall,
                    color = TextSecondary
                )
            }
            Text(
                text = lastCaptureLabel(status, now),
                style = AppTypography.bodySmall,
                color = TextSecondary
            )
            Text(
                text = lastUploadLabel(status, now),
                style = AppTypography.bodySmall,
                color = TextSecondary
            )
            Text(
                text = "Pendientes de reenviar: ${status.pendingRetryCount}",
                style = AppTypography.bodySmall,
                color = TextSecondary
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
            ) {
                Button(
                    onClick = onScanNow,
                    enabled = !action.isScanning,
                    modifier = Modifier.weight(1f),
                    shape = AppShapes.button,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PrimaryIndigo,
                        contentColor = Color.White
                    )
                ) {
                    Text(
                        text = if (action.isScanning) {
                            "Leyendo..."
                        } else {
                            "Leer notificaciones ahora"
                        },
                        style = AppTypography.bodySmall
                    )
                }
                if (!status.listenerConnected && enabled) {
                    Button(
                        onClick = onReconnect,
                        modifier = Modifier.weight(1f),
                        shape = AppShapes.button,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SlateBorder,
                            contentColor = TextPrimary
                        )
                    ) {
                        Text("Reconectar", style = AppTypography.bodySmall)
                    }
                }
            }
            action.scanMessage?.let { message ->
                Text(
                    text = message,
                    style = AppTypography.labelSmall,
                    color = StatusWorking
                )
            }
        }
    }
}

/**
 * notification-flow T7b "Avisos solo de IDUPI": the source apps' channels are
 * lowered through the shell helper, IDUPI posts the audible notice and calls
 * keep ringing. Off by default; without the advanced phone access the card
 * says so and the coordinator retries when the bridge becomes ready.
 */
@Composable
private fun QuietAlertsCard(
    enabled: Boolean,
    state: QuietChannelState,
    onToggle: (Boolean) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card
    ) {
        Column(
            modifier = Modifier
                .padding(AppSpacing.cardPadding)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
            ) {
                Text(
                    text = "Avisos solo de IDUPI",
                    style = AppTypography.bodyLarge,
                    color = TextPrimary,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = enabled,
                    onCheckedChange = onToggle,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = PrimaryIndigo,
                        uncheckedThumbColor = TextSecondary,
                        uncheckedTrackColor = SlateBg,
                        uncheckedBorderColor = SlateBorder
                    )
                )
            }
            Text(
                text = "Las apps que IDUPI sigue llegan en silencio y te avisa IDUPI. " +
                    "Las llamadas siguen sonando.",
                style = AppTypography.bodySmall,
                color = TextSecondary
            )
            if (enabled && !state.bridgeReady) {
                Text(
                    text = "Necesita el acceso avanzado del teléfono",
                    style = AppTypography.bodySmall,
                    color = StatusError
                )
                Text(
                    text = "Actívalo en Ajustes > Acceso avanzado del teléfono; " +
                        "IDUPI lo reintenta cuando el puente está listo.",
                    style = AppTypography.labelSmall,
                    color = TextSecondary
                )
            }
            if (enabled && state.isWorking) {
                Text(
                    text = "Preparando las apps que sigues…",
                    style = AppTypography.labelSmall,
                    color = StatusWorking
                )
            }
        }
    }
}

/**
 * alerts-flow A1: what happens to a notification once IDUPI captured it. Off
 * keeps every capture in the shade; on leaves only IDUPI's silent summary.
 */
@Composable
private fun ShadeClearingCard(enabled: Boolean, onToggle: (Boolean) -> Unit) {
    ShadeToggleCard(
        title = "Quitar de la bandeja lo que IDUPI ya capturó",
        description = "Las notificaciones pasan a Alertas y la bandeja queda limpia. " +
            "Si la PC no responde, se quedan en la bandeja.",
        enabled = enabled,
        onToggle = onToggle,
    )
}

/** B1: one switch row with its explanation, reused by both shade settings. */
@Composable
private fun ShadeToggleCard(
    title: String,
    description: String,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card
    ) {
        Column(
            modifier = Modifier
                .padding(AppSpacing.cardPadding)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
            ) {
                Text(
                    text = title,
                    style = AppTypography.bodyLarge,
                    color = TextPrimary,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = enabled,
                    onCheckedChange = onToggle,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = PrimaryIndigo,
                        uncheckedThumbColor = TextSecondary,
                        uncheckedTrackColor = SlateBg,
                        uncheckedBorderColor = SlateBorder
                    )
                )
            }
            Text(
                text = description,
                style = AppTypography.bodySmall,
                color = TextSecondary
            )
        }
    }
}

/**
 * R10d: IDUPI's water-drop sound for audible notifications. It is immutable
 * per Android channel, so the switch selects between the sound and silent
 * twin channels.
 */
@Composable
private fun WaterDropSoundCard(enabled: Boolean, onToggle: (Boolean) -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card
    ) {
        Column(
            modifier = Modifier
                .padding(AppSpacing.cardPadding)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
            ) {
                Text(
                    text = "Sonido de gota en notificaciones",
                    style = AppTypography.bodyLarge,
                    color = TextPrimary,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = enabled,
                    onCheckedChange = onToggle,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = PrimaryIndigo,
                        uncheckedThumbColor = TextSecondary,
                        uncheckedTrackColor = SlateBg,
                        uncheckedBorderColor = SlateBorder
                    )
                )
            }
            Text(
                text = "Las notificaciones de IDUPI suenan con una gota de agua. " +
                    "Apágalo si prefieres que lleguen en silencio.",
                style = AppTypography.bodySmall,
                color = TextSecondary
            )
        }
    }
}

private fun lastCaptureLabel(status: InboxCaptureState, nowMillis: Long): String {
    val at = status.lastCaptureAtMillis ?: return "Última notificación leída: ninguna todavía"
    val appLabel = status.lastCaptureApp?.let { inboxAppLabel(it) }
    val suffix = if (appLabel.isNullOrBlank()) "" else " ($appLabel)"
    return "Última notificación leída: ${relativeTimeLabel(at, nowMillis)}$suffix"
}

private fun lastUploadLabel(status: InboxCaptureState, nowMillis: Long): String {
    val errorClass = status.lastUploadErrorClass
    val errorAt = status.lastUploadErrorAtMillis
    if (!errorClass.isNullOrBlank() && errorAt != null) {
        return "Último envío al PC: falló: $errorClass ${relativeTimeLabel(errorAt, nowMillis)}"
    }
    val okAt = status.lastUploadOkAtMillis ?: return "Último envío al PC: ninguno todavía"
    return "Último envío al PC: ok ${relativeTimeLabel(okAt, nowMillis)}"
}

/**
 * Settings redesign T4: "Apps a seguir" owns its screen, so the full installed
 * list fits without the old bounded panel. The search field stays visible while
 * the list scrolls, followed apps come first (see [followedFirstApps]), and the
 * route uses [SettingsSubScreenScaffold] because a LazyColumn must not sit
 * inside the shared verticalScroll.
 */
@Composable
internal fun FollowedAppsScreen(
    viewModel: InboxSettingsViewModel,
    onBack: () -> Unit,
) {
    val settings by viewModel.inboxSettings.collectAsState()
    val state by viewModel.installedApps.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    // The followed-first order is taken when the screen opens (or the app list
    // reloads), not on every toggle: a row must not jump away from under the
    // owner's finger. Switches still read the live followed set.
    val orderedBy = remember(state.inventory) { settings.followedApps }
    val rows = remember(state.inventory, orderedBy, query) {
        followedFirstApps(state.inventory, orderedBy, query)
    }

    LaunchedEffect(Unit) {
        viewModel.loadInstalledApps()
    }

    SettingsSubScreenScaffold(title = "Apps a seguir", onBack = onBack) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(horizontal = AppSpacing.screenPadding),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Buscar apps", style = AppTypography.bodySmall) },
                singleLine = true,
                colors = inboxFieldColors(),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = AppSpacing.md)
            )
            Text(
                text = "Activa las apps cuyas notificaciones quieres ver en Alertas.",
                style = AppTypography.bodySmall,
                color = TextSecondary
            )

            if (state.isLoading) {
                Text(
                    text = "Leyendo apps instaladas…",
                    style = AppTypography.bodySmall,
                    color = TextSecondary
                )
            }
            state.errorMessage?.let { message ->
                Text(message, style = AppTypography.bodySmall, color = StatusError)
                TextButton(onClick = { viewModel.loadInstalledApps(force = true) }) {
                    Text("Reintentar", style = AppTypography.labelSmall, color = PrimaryIndigo)
                }
            }

            when {
                state.isLoading -> Unit
                state.inventory.isEmpty -> {
                    if (state.errorMessage == null) {
                        Text(
                            text = "No hay apps instaladas",
                            style = AppTypography.bodySmall,
                            color = TextSecondary
                        )
                    }
                }
                rows.isEmpty() -> Text(
                    text = "No hay apps que coincidan",
                    style = AppTypography.bodySmall,
                    color = TextSecondary
                )
                else -> LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(bottom = AppSpacing.xxxl),
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)
                ) {
                    items(rows, key = { it.packageName }) { app ->
                        AppFollowRow(
                            app = app,
                            followed = settings.followedApps,
                            onToggle = { appId, followed ->
                                viewModel.setAppFollowed(appId, followed)
                            }
                        )
                    }
                }
            }
        }
    }
}

/** Settings redesign T4 / B3 / B5: silence and VIP rules as their own screen. */
@Composable
internal fun SilencedChatsScreen(
    viewModel: InboxSettingsViewModel,
    onBack: () -> Unit,
) {
    val settings by viewModel.inboxSettings.collectAsState()
    var pickerMode by rememberSaveable { mutableStateOf(RulePickerMode.NONE) }
    val existingConversations = settings.silencedConversations + settings.vipConversations
    // Recents are read when a picker opens (and again after every add/remove),
    // so the list never offers a chat that already has a rule.
    val recent = remember(pickerMode, existingConversations) {
        if (pickerMode == RulePickerMode.NONE) {
            emptyList()
        } else {
            viewModel.recentConversations()
                .filterNot { it.conversationKey in existingConversations }
        }
    }

    SettingsSubScreen("Silenciados e importantes", onBack = onBack) {
        SettingsSection {
            InboxRulesCard(
                settings = settings,
                recent = recent,
                pickerMode = pickerMode,
                onTogglePicker = { mode ->
                    pickerMode = if (pickerMode == mode) RulePickerMode.NONE else mode
                },
                onAddSilencedConversation = { conversationKey ->
                    viewModel.setConversationSilenced(conversationKey, silenced = true)
                },
                onAddVipConversation = { conversationKey ->
                    viewModel.setConversationVip(conversationKey, vip = true)
                },
                onRemoveSilencedApp = { app -> viewModel.setAppSilenced(app, silenced = false) },
                onRemoveSilencedConversation = { key ->
                    viewModel.setConversationSilenced(key, silenced = false)
                },
                onRemoveSilencedType = { type -> viewModel.setTypeSilenced(type, silenced = false) },
                onRemoveVipApp = { app -> viewModel.setAppVip(app, vip = false) },
                onRemoveVipConversation = { key ->
                    viewModel.setConversationVip(key, vip = false)
                },
                onRemoveVipType = { type -> viewModel.setTypeVip(type, vip = false) },
            )
        }
    }
}

/** Which recent-conversation picker is open. */
internal enum class RulePickerMode { NONE, SILENCED, VIP }

/** Settings redesign T4: the PC analyst configuration as its own screen. */
@Composable
internal fun AlertAnalystScreen(
    viewModel: InboxSettingsViewModel,
    onBack: () -> Unit,
) {
    val config by viewModel.agentConfig.collectAsState()

    LaunchedEffect(Unit) {
        viewModel.loadConfig()
    }

    SettingsSubScreen("Analista en la PC", onBack = onBack) {
        SettingsSection {
            AgentConfigCard(
                config = config,
                onAgentSelect = viewModel::setAgent,
                onModelChange = viewModel::setModel,
                onEffortSelect = viewModel::setEffort,
                onProactiveChange = viewModel::setProactive,
                onSave = viewModel::saveConfig
            )
        }
    }
}

/** Settings redesign T4: capture diagnostics and their recovery actions. */
@Composable
internal fun CaptureStatusScreen(
    viewModel: InboxSettingsViewModel,
    onBack: () -> Unit,
) {
    val captureStatus by viewModel.captureStatus.collectAsState()
    val captureAction by viewModel.captureAction.collectAsState()
    val context = LocalContext.current
    val listenerEnabled = rememberListenerAccess()

    LaunchedEffect(Unit) {
        viewModel.refreshCaptureStatus()
    }

    SettingsSubScreen("Estado de captura", onBack = onBack) {
        SettingsSection {
            CaptureStatusCard(
                enabled = listenerEnabled,
                status = captureStatus,
                action = captureAction,
                onScanNow = {
                    // "Instead of scanning" a dead listener, ask the system to
                    // rebind it; the card still shows the requested status below.
                    if (!captureStatus.listenerConnected && listenerEnabled) {
                        requestInboxListenerRebind(context)
                        Toast.makeText(context, "Reconectando el lector", Toast.LENGTH_SHORT).show()
                    }
                    viewModel.scanNow()
                },
                onReconnect = {
                    val requested = requestInboxListenerRebind(context)
                    Toast.makeText(
                        context,
                        if (requested) {
                            "Reconectando el lector"
                        } else {
                            "No se pudo reconectar el lector"
                        },
                        Toast.LENGTH_SHORT
                    ).show()
                }
            )
        }
    }
}

/**
 * Notification access is granted in the system settings: re-check it every time
 * the owner comes back instead of trusting the initial value.
 */
@Composable
private fun rememberListenerAccess(): Boolean {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var enabled by remember { mutableStateOf(isInboxListenerEnabled(context)) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                enabled = isInboxListenerEnabled(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    return enabled
}

@Composable
private fun AppFollowRow(
    app: InstalledApp,
    followed: Set<String>,
    onToggle: (String, Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = AppSpacing.xxs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = app.displayLabel,
                style = AppTypography.bodySmall,
                color = TextPrimary
            )
            // The package is what the server stores as the id for non-presets,
            // so showing it keeps the row unambiguous.
            if (app.preset == null) {
                Text(
                    text = app.packageName,
                    style = AppTypography.labelSmall,
                    color = TextSecondary
                )
            }
        }
        Switch(
            checked = app.appId in followed,
            onCheckedChange = { onToggle(app.appId, it) },
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = PrimaryIndigo,
                uncheckedThumbColor = TextSecondary,
                uncheckedTrackColor = SlateBg,
                uncheckedBorderColor = SlateBorder
            )
        )
    }
}

/**
 * B3/B5: the silence and VIP rules the owner can review and remove. Apps,
 * conversations and notification types are listed together; "Agregar chat"
 * picks a recent conversation, and the app/type actions live in the Alertas
 * card menu. IDUPI can only read a chat the source app does not mute, so the
 * hint explains where to un-mute it.
 */
@Composable
private fun InboxRulesCard(
    settings: InboxSettings,
    recent: List<RecentConversation>,
    pickerMode: RulePickerMode,
    onTogglePicker: (RulePickerMode) -> Unit,
    onAddSilencedConversation: (String) -> Unit,
    onAddVipConversation: (String) -> Unit,
    onRemoveSilencedApp: (String) -> Unit,
    onRemoveSilencedConversation: (String) -> Unit,
    onRemoveSilencedType: (String) -> Unit,
    onRemoveVipApp: (String) -> Unit,
    onRemoveVipConversation: (String) -> Unit,
    onRemoveVipType: (String) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card
    ) {
        Column(
            modifier = Modifier
                .padding(AppSpacing.cardPadding)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)
        ) {
            Text("Silenciados", style = AppTypography.bodyLarge, color = TextPrimary)
            Text(
                text = "No suenan ni aparecen en la barra: quedan en Resúmenes. Para que IDUPI " +
                    "lea un grupo silenciado, quítale el silencio en la app original y silencia " +
                    "la conversación aquí.",
                style = AppTypography.bodySmall,
                color = TextSecondary
            )
            val silencedRules = settings.silencedApps
                .map { appRuleLabel(it) to { onRemoveSilencedApp(it) } } +
                settings.silencedConversations
                    .sortedBy { silencedConversationLabel(it) }
                    .map { silencedConversationLabel(it) to { onRemoveSilencedConversation(it) } } +
                settings.silencedTypes
                    .sortedBy { InboxNotificationType.label(it) }
                    .map { InboxNotificationType.label(it) to { onRemoveSilencedType(it) } }
            if (silencedRules.isEmpty()) {
                Text(
                    text = "Todavía no hay nada silenciado. Silencia una app, una persona o un " +
                        "tipo desde los tres puntos de una alerta.",
                    style = AppTypography.bodySmall,
                    color = TextSecondary
                )
            } else {
                silencedRules.forEach { (label, remove) ->
                    RuleRow(label = label, onRemove = remove)
                }
            }
            TextButton(
                onClick = { onTogglePicker(RulePickerMode.SILENCED) },
                contentPadding = PaddingValues(horizontal = AppSpacing.xs)
            ) {
                Text(
                    text = if (pickerMode == RulePickerMode.SILENCED) "Cerrar" else "Agregar chat",
                    style = AppTypography.labelSmall,
                    color = PrimaryIndigo
                )
            }

            Text(
                text = "Importantes para mí",
                style = AppTypography.bodyLarge,
                color = TextPrimary,
                modifier = Modifier.padding(top = AppSpacing.sm)
            )
            Text(
                text = "Siempre avisan, aunque estén silenciados como app o tipo. Una promoción " +
                    "clasificada como tal nunca avisa.",
                style = AppTypography.bodySmall,
                color = TextSecondary
            )
            val vipRules = settings.vipApps
                .map { appRuleLabel(it) to { onRemoveVipApp(it) } } +
                settings.vipConversations
                    .sortedBy { silencedConversationLabel(it) }
                    .map { silencedConversationLabel(it) to { onRemoveVipConversation(it) } } +
                settings.vipTypes
                    .sortedBy { InboxNotificationType.label(it) }
                    .map { InboxNotificationType.label(it) to { onRemoveVipType(it) } }
            if (vipRules.isEmpty()) {
                Text(
                    text = "Todavía no hay apps ni personas importantes. Márcalas desde los tres " +
                        "puntos de una alerta.",
                    style = AppTypography.bodySmall,
                    color = TextSecondary
                )
            } else {
                vipRules.forEach { (label, remove) ->
                    RuleRow(label = label, onRemove = remove)
                }
            }
            TextButton(
                onClick = { onTogglePicker(RulePickerMode.VIP) },
                contentPadding = PaddingValues(horizontal = AppSpacing.xs)
            ) {
                Text(
                    text = if (pickerMode == RulePickerMode.VIP) {
                        "Cerrar"
                    } else {
                        "Agregar persona importante"
                    },
                    style = AppTypography.labelSmall,
                    color = PrimaryIndigo
                )
            }

            if (pickerMode != RulePickerMode.NONE) {
                if (recent.isEmpty()) {
                    Text(
                        text = "No hay conversaciones recientes para agregar. Marca una desde " +
                            "una alerta o espera a que IDUPI capture una.",
                        style = AppTypography.bodySmall,
                        color = TextSecondary
                    )
                } else {
                    recent.forEach { conversation ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (pickerMode == RulePickerMode.SILENCED) {
                                        onAddSilencedConversation(conversation.conversationKey)
                                    } else {
                                        onAddVipConversation(conversation.conversationKey)
                                    }
                                }
                                .padding(vertical = AppSpacing.xs),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${conversation.appLabel} · ${conversation.title}",
                                    style = AppTypography.bodySmall,
                                    color = TextPrimary
                                )
                                Text(
                                    text = if (pickerMode == RulePickerMode.SILENCED) {
                                        "Toca para silenciarla"
                                    } else {
                                        "Toca para marcarla como importante"
                                    },
                                    style = AppTypography.labelSmall,
                                    color = TextSecondary
                                )
                            }
                            Text(
                                text = "+",
                                style = AppTypography.bodyLarge,
                                color = PrimaryIndigo
                            )
                        }
                    }
                }
            }
        }
    }
}

/** One removable rule row. */
@Composable
private fun RuleRow(label: String, onRemove: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = AppTypography.bodySmall,
            color = TextPrimary,
            modifier = Modifier.weight(1f)
        )
        TextButton(onClick = onRemove) {
            Text(
                text = "Quitar",
                style = AppTypography.labelSmall,
                color = PrimaryIndigo
            )
        }
    }
}

/** App rule label: preset label or package name, never a bare id when known. */
private fun appRuleLabel(app: String): String =
    com.idupi.app.domain.model.InboxApp.fromId(app)?.label ?: app

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RemindersCard(
    settings: InboxSettings,
    onIntervalSelect: (Int) -> Unit,
    onMinImportanceSelect: (String) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card
    ) {
        Column(
            modifier = Modifier
                .padding(AppSpacing.cardPadding)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
        ) {
            Text("Recordatorios", style = AppTypography.bodyLarge, color = TextPrimary)
            Text(
                text = "Mientras un mensaje importante siga sin responder.",
                style = AppTypography.bodySmall,
                color = TextSecondary
            )
            Text("Avisarme cada", style = AppTypography.bodySmall, color = TextSecondary)
            MinutesChips(
                options = REMINDER_INTERVAL_OPTIONS,
                selected = settings.reminderIntervalMinutes,
                onSelect = onIntervalSelect
            )
            Text("Importancia mínima", style = AppTypography.bodySmall, color = TextSecondary)
            Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
                InboxChoiceChip(
                    label = "Alta",
                    selected = settings.remindMinImportance == InboxImportance.HIGH,
                    onClick = { onMinImportanceSelect(InboxImportance.HIGH) }
                )
                InboxChoiceChip(
                    label = "Media y alta",
                    selected = settings.remindMinImportance == InboxImportance.MEDIUM,
                    onClick = { onMinImportanceSelect(InboxImportance.MEDIUM) }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BubbleAlertsCard(
    level: String,
    onSelect: (String) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card
    ) {
        Column(
            modifier = Modifier
                .padding(AppSpacing.cardPadding)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
        ) {
            Text("Avisos en la burbuja", style = AppTypography.bodyLarge, color = TextPrimary)
            Text(
                text = "La burbuja se mueve y muestra un chip cuando llega una alerta. " +
                    "Con la segunda opción también avisa por mensajes que ya tienen respuesta lista.",
                style = AppTypography.bodySmall,
                color = TextSecondary
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)
            ) {
                InboxChoiceChip(
                    label = "Solo importantes",
                    selected = level == BubbleAlertLevel.HIGH,
                    onClick = { onSelect(BubbleAlertLevel.HIGH) }
                )
                InboxChoiceChip(
                    label = "Medios e importantes + mensajes",
                    selected = level == BubbleAlertLevel.MEDIUM_HIGH_MESSAGES,
                    onClick = { onSelect(BubbleAlertLevel.MEDIUM_HIGH_MESSAGES) }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GroupDigestCard(
    config: InboxAgentConfigState,
    onSelect: (Int) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card
    ) {
        Column(
            modifier = Modifier
                .padding(AppSpacing.cardPadding)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
        ) {
            Text("Resumen de grupos", style = AppTypography.bodyLarge, color = TextPrimary)
            Text(
                text = "Cada cuánto la PC resume los grupos abiertos. Los chats de una sola " +
                    "persona se resumen al responder.",
                style = AppTypography.bodySmall,
                color = TextSecondary
            )
            if (config.isLoading) {
                Text("Cargando configuración…", style = AppTypography.bodySmall, color = TextSecondary)
            } else {
                MinutesChips(
                    options = GROUP_DIGEST_INTERVAL_OPTIONS,
                    selected = config.groupDigestMinutes,
                    onSelect = onSelect
                )
            }
            if (config.isSaving) {
                Text("Guardando…", style = AppTypography.labelSmall, color = StatusWorking)
            }
            config.errorMessage?.let { message ->
                Text(message, style = AppTypography.bodySmall, color = StatusError)
            }
            config.successMessage?.let { message ->
                Text(message, style = AppTypography.bodySmall, color = StatusConnected)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AutoReplyCard(
    settings: InboxSettings,
    onEnabledChange: (Boolean) -> Unit,
    onDelaySelect: (Int) -> Unit,
    onTemplateSave: (String) -> Unit
) {
    val context = LocalContext.current
    var templateDraft by remember(settings.autoReplyTemplate) {
        mutableStateOf(settings.autoReplyTemplate)
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card
    ) {
        Column(
            modifier = Modifier
                .padding(AppSpacing.cardPadding)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Respuesta automática",
                    style = AppTypography.bodyLarge,
                    color = TextPrimary,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = settings.autoReplyEnabled,
                    onCheckedChange = onEnabledChange,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = PrimaryIndigo,
                        uncheckedThumbColor = TextSecondary,
                        uncheckedTrackColor = SlateBg,
                        uncheckedBorderColor = SlateBorder
                    )
                )
            }
            Text(
                text = "Solo responde WhatsApp con tu texto, nunca con texto de la IA",
                style = AppTypography.labelSmall,
                color = StatusWorking
            )
            Text("Responder después de", style = AppTypography.bodySmall, color = TextSecondary)
            MinutesChips(
                options = AUTO_REPLY_DELAY_OPTIONS,
                selected = settings.autoReplyDelayMinutes,
                onSelect = onDelaySelect
            )
            OutlinedTextField(
                value = templateDraft,
                onValueChange = { templateDraft = it },
                label = { Text("Tu mensaje", style = AppTypography.bodySmall) },
                minLines = 2,
                maxLines = 4,
                colors = inboxFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(
                    onClick = {
                        onTemplateSave(templateDraft)
                        Toast.makeText(context, "Plantilla guardada", Toast.LENGTH_SHORT).show()
                    },
                    enabled = templateDraft != settings.autoReplyTemplate
                ) {
                    Text(
                        text = "Guardar plantilla",
                        style = AppTypography.labelSmall,
                        color = PrimaryIndigo
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AgentConfigCard(
    config: InboxAgentConfigState,
    onAgentSelect: (String) -> Unit,
    onModelChange: (String) -> Unit,
    onEffortSelect: (String) -> Unit,
    onProactiveChange: (Boolean) -> Unit,
    onSave: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card
    ) {
        Column(
            modifier = Modifier
                .padding(AppSpacing.cardPadding)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
        ) {
            Text("Analista en la PC", style = AppTypography.bodyLarge, color = TextPrimary)
            Text(
                text = "El agente que clasifica, resume y sugiere la respuesta.",
                style = AppTypography.bodySmall,
                color = TextSecondary
            )

            if (config.isLoading) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = PrimaryIndigo
                    )
                    Text("Cargando configuración…", style = AppTypography.bodySmall, color = TextSecondary)
                }
            }

            InboxDropdown(
                label = "Agente",
                selectedLabel = agentLabel(config.agent),
                options = config.agents,
                optionLabel = { agentLabel(it) },
                onSelect = onAgentSelect
            )

            if (config.agent == InboxAgentConfigState.OPENCODE && config.models.isNotEmpty()) {
                InboxDropdown(
                    label = "Modelo",
                    selectedLabel = config.model,
                    options = config.models,
                    optionLabel = { it },
                    onSelect = onModelChange
                )
            } else {
                OutlinedTextField(
                    value = config.model,
                    onValueChange = onModelChange,
                    label = { Text("Modelo", style = AppTypography.bodySmall) },
                    singleLine = true,
                    placeholder = { Text("proveedor/modelo", color = TextSecondary) },
                    colors = inboxFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (config.agent == InboxAgentConfigState.OPENCODE && config.isLoadingModels) {
                Text("Cargando modelos…", style = AppTypography.bodySmall, color = TextSecondary)
            }

            InboxDropdown(
                label = "Esfuerzo",
                selectedLabel = effortLabel(config.effort),
                options = config.efforts,
                optionLabel = { effortLabel(it) },
                onSelect = onEffortSelect
            )

            // alerts-flow A4: lets the PC start the work by itself. Saved with
            // the same button because it changes what runs on the owner's PC.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Alertas proactivas",
                        style = AppTypography.bodyLarge,
                        color = TextPrimary
                    )
                    Text(
                        text = "Si llega algo importante, IDUPI deja lista la respuesta o la " +
                            "investigación del problema. Nunca envía nada por ti.",
                        style = AppTypography.bodySmall,
                        color = TextSecondary
                    )
                }
                Switch(
                    checked = config.proactive,
                    onCheckedChange = onProactiveChange,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = PrimaryIndigo,
                        uncheckedThumbColor = TextSecondary,
                        uncheckedTrackColor = SlateBg,
                        uncheckedBorderColor = SlateBorder
                    )
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
            ) {
                Button(
                    onClick = onSave,
                    enabled = !config.isSaving,
                    shape = AppShapes.button,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PrimaryIndigo,
                        contentColor = Color.White
                    )
                ) {
                    Text("Guardar", style = AppTypography.bodySmall, fontWeight = FontWeight.Bold)
                }
                if (config.isSaving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = PrimaryIndigo
                    )
                }
            }

            config.errorMessage?.let { message ->
                Text(message, style = AppTypography.bodySmall, color = StatusError)
            }
            config.successMessage?.let { message ->
                Text(message, style = AppTypography.bodySmall, color = StatusConnected)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MinutesChips(
    options: List<Int>,
    selected: Int,
    onSelect: (Int) -> Unit
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)
    ) {
        options.forEach { minutes ->
            InboxChoiceChip(
                label = "$minutes min",
                selected = minutes == selected,
                onClick = { onSelect(minutes) }
            )
        }
    }
}

@Composable
private fun InboxChoiceChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, style = AppTypography.labelSmall) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = PrimaryIndigo.copy(alpha = 0.15f),
            selectedLabelColor = PrimaryIndigo,
            labelColor = TextSecondary
        )
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> InboxDropdown(
    label: String,
    selectedLabel: String,
    options: List<T>,
    optionLabel: (T) -> String,
    onSelect: (T) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        modifier = Modifier.fillMaxWidth()
    ) {
        OutlinedTextField(
            value = selectedLabel,
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text(label, style = AppTypography.bodySmall) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            colors = inboxFieldColors(),
            modifier = Modifier
                .menuAnchor()
                .fillMaxWidth()
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.background(SlateCard)
        ) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(optionLabel(option), color = TextPrimary) },
                    onClick = {
                        onSelect(option)
                        expanded = false
                    }
                )
            }
        }
    }
}

@Composable
private fun inboxFieldColors(): TextFieldColors = OutlinedTextFieldDefaults.colors(
    focusedTextColor = TextPrimary,
    unfocusedTextColor = TextPrimary,
    focusedBorderColor = PrimaryIndigo,
    unfocusedBorderColor = SlateBorder,
    focusedLabelColor = PrimaryIndigo,
    unfocusedLabelColor = TextSecondary,
    focusedContainerColor = SlateBg,
    unfocusedContainerColor = SlateBg,
    cursorColor = PrimaryIndigo
)

private val REMINDER_INTERVAL_OPTIONS = listOf(5, 10, 15, 30, 60)
private val AUTO_REPLY_DELAY_OPTIONS = listOf(15, 30, 60, 120)
private val GROUP_DIGEST_INTERVAL_OPTIONS = listOf(15, 30, 60, 120)
