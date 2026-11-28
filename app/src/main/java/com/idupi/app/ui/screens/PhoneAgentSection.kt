package com.idupi.app.ui.screens

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.DevicesOther
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Divider
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.idupi.app.data.phone.PhoneStatusReporting
import com.idupi.app.data.phone.approval.AppLabels
import com.idupi.app.data.phone.approval.ApprovalNotificationText
import com.idupi.app.data.phone.bubble.MicPermission
import com.idupi.app.data.phone.control.PhoneCommandLogEntry
import com.idupi.app.data.phone.control.PhoneCommandLogFormat
import com.idupi.app.data.phone.control.accessibilitySettingsIntent
import com.idupi.app.data.phone.control.isAccessibilityControlEnabled
import com.idupi.app.data.lan.LanDevice
import com.idupi.app.data.lan.LanKind
import com.idupi.app.data.lan.LanPermissions
import com.idupi.app.data.phone.guardian.GuardianEntry
import com.idupi.app.data.phone.guardian.GuardianLevel
import com.idupi.app.data.phone.guardian.lineText
import com.idupi.app.data.phone.guardian.GuardianSuggestion
import com.idupi.app.data.phone.isUsageAccessGranted
import com.idupi.app.data.phone.usageAccessSettingsIntent
import com.idupi.app.domain.model.PhoneApproval
import com.idupi.app.ui.screens.settings.assistantRoleSummary
import com.idupi.app.ui.theme.AppShapes
import com.idupi.app.ui.theme.AppSpacing
import com.idupi.app.ui.theme.AppTypography
import com.idupi.app.ui.theme.PrimaryIndigo
import com.idupi.app.ui.theme.SlateBg
import com.idupi.app.ui.theme.SlateBorder
import com.idupi.app.ui.theme.SlateCard
import com.idupi.app.ui.theme.StatusConnected
import com.idupi.app.ui.theme.StatusError
import com.idupi.app.ui.theme.TextPrimary
import com.idupi.app.ui.theme.TextSecondary
import com.idupi.app.viewmodel.PhoneAgentReportState
import com.idupi.app.viewmodel.PhoneAgentSettingsViewModel
import com.idupi.app.viewmodel.PhoneApprovalsState
import com.idupi.app.viewmodel.PhoneGuardianState
import com.idupi.app.viewmodel.PhoneLanState

/**
 * Ajustes > ASISTENTE DEL TELÉFONO (phone-agent T2/T3): status reporting, the
 * "Control desde la PC" master switch, the accessibility and READ_PHONE_STATE
 * grants, and the recent command log.
 *
 * Accessibility, usage access and the runtime phone-state permission are
 * platform state, so they are re-read on every resume instead of surviving in
 * the ViewModel. The section stays in this file next to its cards because it is
 * the single place that knows how the phone-side permissions are granted.
 */
@Composable
fun PhoneAgentSection(viewModel: PhoneAgentSettingsViewModel) {
    val statusEnabled by viewModel.phoneStatusEnabled.collectAsState()
    val controlEnabled by viewModel.phoneControlEnabled.collectAsState()
    val bubbleEnabled by viewModel.phoneBubbleEnabled.collectAsState()
    val report by viewModel.reportState.collectAsState()
    val recentCommands by viewModel.recentCommands.collectAsState()
    val approvals by viewModel.approvals.collectAsState()
    val guardianState by viewModel.guardian.collectAsState()
    val lanState by viewModel.lan.collectAsState()

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var usageAccess by remember { mutableStateOf(isUsageAccessGranted(context)) }
    var accessibilityEnabled by remember { mutableStateOf(isAccessibilityControlEnabled(context)) }
    var phoneStateGranted by remember { mutableStateOf(hasReadPhoneState(context)) }
    var microphoneGranted by remember { mutableStateOf(MicPermission.isGranted(context)) }
    var contactsGranted by remember { mutableStateOf(hasReadContacts(context)) }
    var assistantRoleHeld by remember { mutableStateOf(isAssistantRoleHeld(context)) }
    var nearbyWifiGranted by remember { mutableStateOf(LanPermissions.hasNearby(context)) }

    // Every grant below happens in the system settings or a system dialog:
    // re-check them all when the owner comes back instead of trusting the
    // value from the first render.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                usageAccess = isUsageAccessGranted(context)
                accessibilityEnabled = isAccessibilityControlEnabled(context)
                phoneStateGranted = hasReadPhoneState(context)
                microphoneGranted = MicPermission.isGranted(context)
                contactsGranted = hasReadContacts(context)
                assistantRoleHeld = isAssistantRoleHeld(context)
                nearbyWifiGranted = LanPermissions.hasNearby(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Idempotent process-wide start: it makes "Enviar ahora" work even when no
    // service is connected in this process yet. The listener owns the lifecycle.
    LaunchedEffect(Unit) { PhoneStatusReporting.start(context) }

    // One immediate pending refresh while the section is visible. The 10 s poll
    // lives in PhoneApprovals and feeds the same store Alertas reads.
    LaunchedEffect(Unit) { viewModel.startApprovalPolling() }

    // phone-guardian T2: the card reads the persisted watch list and the OEM
    // suggestions for this phone each time the section appears.
    LaunchedEffect(Unit) { viewModel.refreshGuardian() }

    // lan-devices T1: load the last-known list; a scan asks for the Android 13+
    // nearby-Wi-Fi permission first, then runs whether it was granted or not.
    LaunchedEffect(Unit) { viewModel.refreshLanDevices() }

    val phoneStatePermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> phoneStateGranted = granted }

    // T11: in-bubble dictation records the microphone itself, so the switch
    // asks for RECORD_AUDIO here instead of surprising the owner mid-dictation.
    val microphonePermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> microphoneGranted = granted }

    // agent direct actions T3: optional contact source for `contacts`/`message`.
    val contactsPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> contactsGranted = granted }

    val nearbyWifiPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        nearbyWifiGranted = granted
        viewModel.scanLanDevices()
    }

    val openAccessibilitySettings = {
        runCatching {
            context.startActivity(
                accessibilitySettingsIntent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        Unit
    }

    SettingsSection {
        StatusReportingCard(
            enabled = statusEnabled,
            usageAccessGranted = usageAccess,
            report = report,
            onEnabledChange = viewModel::setPhoneStatusEnabled,
            onOpenUsageAccess = {
                val intent = usageAccessSettingsIntent()
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(intent) }
            },
            onSendNow = viewModel::sendNow
        )

        PhoneControlCard(
            enabled = controlEnabled,
            accessibilityEnabled = accessibilityEnabled,
            phoneStateGranted = phoneStateGranted,
            recentCommands = recentCommands,
            onEnabledChange = { enabled ->
                viewModel.setPhoneControlEnabled(enabled)
                // The switch alone executes nothing: without the system grant
                // the service is never bound. Guide the owner there right away.
                if (enabled && !accessibilityEnabled) openAccessibilitySettings()
            },
            onOpenAccessibility = openAccessibilitySettings,
            onRequestPhoneState = {
                phoneStatePermission.launch(Manifest.permission.READ_PHONE_STATE)
            }
        )

        PhoneBubbleCard(
            enabled = bubbleEnabled,
            controlEnabled = controlEnabled,
            accessibilityEnabled = accessibilityEnabled,
            onEnabledChange = { enabled ->
                viewModel.setPhoneBubbleEnabled(enabled)
                if (enabled && !microphoneGranted) {
                    microphonePermission.launch(MicPermission.PERMISSION)
                }
                // The bubble is drawn by the accessibility service; without the
                // grant nothing can appear, so guide the owner there right away.
                if (enabled && !accessibilityEnabled) openAccessibilitySettings()
            },
            onOpenAccessibility = openAccessibilitySettings,
        )

        ContactsSourceCard(
            granted = contactsGranted,
            onRequest = { contactsPermission.launch(Manifest.permission.READ_CONTACTS) },
        )

        DigitalAssistantCard(
            roleHeld = assistantRoleHeld,
            onChooseAssistant = { openAssistantSettings(context) },
        )

        GuardianCard(
            state = guardianState,
            onEnabledChange = viewModel::setGuardianEnabled,
            onLevelChange = viewModel::setGuardianLevel,
            onRemove = viewModel::removeGuardianEntry,
            onAddSuggestion = viewModel::addGuardianSuggestion,
            onRunNow = viewModel::runGuardianNow,
            onDismissMessage = viewModel::clearGuardianMessage,
        )

        LanDevicesCard(
            state = lanState,
            nearbyGranted = nearbyWifiGranted,
            onScan = {
                if (LanPermissions.needsNearbyPermission() && !LanPermissions.hasNearby(context)) {
                    nearbyWifiPermission.launch(LanPermissions.NEARBY_WIFI_DEVICES)
                } else {
                    viewModel.scanLanDevices()
                }
            },
            onPair = viewModel::pairLanDevice,
            onSelect = viewModel::selectLanDevice,
            onAction = viewModel::runLanAction,
            onDismissMessage = viewModel::clearLanMessage,
        )

        if (lanState.pinDeviceId != null) {
            LanPinDialog(
                deviceName = lanState.devices
                    .firstOrNull { it.id == lanState.pinDeviceId }?.name
                    .orEmpty(),
                submitting = lanState.pinSubmitting,
                onCancel = viewModel::cancelLanPin,
                onSubmit = viewModel::submitLanPin,
            )
        }

        // Empty state stays hidden: the card only exists when something needs
        // the owner (or a decision just left a message).
        if (approvals.pending.isNotEmpty() || approvals.message != null) {
            PendingApprovalsCard(
                state = approvals,
                onApprove = viewModel::approveApproval,
                onReject = viewModel::rejectApproval,
            )
        }
    }
}

@Composable
private fun PendingApprovalsCard(
    state: PhoneApprovalsState,
    onApprove: (PhoneApproval) -> Unit,
    onReject: (PhoneApproval) -> Unit,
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
            Text(
                text = "Aprobaciones pendientes",
                style = AppTypography.bodyLarge,
                color = TextPrimary
            )
            Text(
                text = "La PC espera tu confirmación antes de hacer algo que no se puede deshacer.",
                style = AppTypography.bodySmall,
                color = TextSecondary
            )

            if (state.pending.isEmpty()) {
                Text(
                    text = "No hay aprobaciones pendientes.",
                    style = AppTypography.bodySmall,
                    color = TextSecondary
                )
            } else {
                state.pending.forEach { approval ->
                    PendingApprovalRow(
                        approval = approval,
                        isDeciding = approval.id in state.decidingIds,
                        onApprove = { onApprove(approval) },
                        onReject = { onReject(approval) },
                    )
                }
            }

            state.message?.let { message ->
                Text(
                    text = message,
                    style = AppTypography.bodySmall,
                    color = TextSecondary
                )
            }
        }
    }
}

@Composable
private fun PendingApprovalRow(
    approval: PhoneApproval,
    isDeciding: Boolean,
    onApprove: () -> Unit,
    onReject: () -> Unit,
) {
    val context = LocalContext.current
    val appLabels = remember(context) { AppLabels.resolver(context) }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)
    ) {
        Text(
            text = ApprovalNotificationText.describe(approval, appLabels),
            style = AppTypography.bodyLarge,
            color = TextPrimary
        )
        ApprovalNotificationText.remainingLabel(
            approval.expiresAt,
            System.currentTimeMillis(),
        )?.let { label ->
            Text(
                text = label,
                style = AppTypography.bodySmall,
                color = TextSecondary
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
            Button(
                onClick = onApprove,
                enabled = !isDeciding,
                shape = AppShapes.button,
                colors = ButtonDefaults.buttonColors(
                    containerColor = PrimaryIndigo,
                    contentColor = Color.White
                )
            ) {
                Text("Aprobar", style = AppTypography.bodySmall)
            }
            Button(
                onClick = onReject,
                enabled = !isDeciding,
                shape = AppShapes.button,
                colors = ButtonDefaults.buttonColors(
                    containerColor = SlateBg,
                    contentColor = TextPrimary
                )
            ) {
                Text("Rechazar", style = AppTypography.bodySmall)
            }
        }
    }
}

private fun hasReadPhoneState(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) ==
        PackageManager.PERMISSION_GRANTED

/** agent direct actions T3: optional Android Contacts source for sending. */
private fun hasReadContacts(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) ==
        PackageManager.PERMISSION_GRANTED

/**
 * agent direct actions T3: contact access is optional. Chat titles captured
 * from notifications work without it; the WhatsApp phone link and the Android
 * Contacts rows of `contacts` need it.
 */
@Composable
private fun ContactsSourceCard(granted: Boolean, onRequest: () -> Unit) {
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
            Text("Contactos para enviar", style = AppTypography.bodyLarge, color = TextPrimary)
            Text(
                text = "IDUPI busca el nombre que dictas en tus contactos para enviar el mensaje " +
                    "sin abrir el chat a mano. Es opcional.",
                style = AppTypography.bodySmall,
                color = TextSecondary
            )
            if (granted) {
                Text(
                    text = "Acceso concedido",
                    style = AppTypography.bodySmall,
                    color = StatusConnected
                )
            } else {
                Button(
                    onClick = onRequest,
                    shape = AppShapes.button,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PrimaryIndigo,
                        contentColor = Color.White
                    )
                ) {
                    Text("Permitir acceso a contactos", style = AppTypography.bodySmall)
                }
            }
        }
    }
}

/**
 * assistant-key T2: true when IDUPI holds the system's assistant role. The role
 * is platform state granted in the system settings, so it is re-read on every
 * resume like the other grants in this section. A device without RoleManager
 * answers false instead of crashing.
 */
private fun isAssistantRoleHeld(context: Context): Boolean = try {
    val roles = context.getSystemService(Context.ROLE_SERVICE) as? RoleManager
    roles?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
} catch (error: Exception) {
    false
}

/**
 * Opens the system screen where the owner picks the digital assistant
 * (assistant-key T2). The voice-input screen is the closest one on most phones;
 * the default-apps screen and plain settings are the fallbacks, each attempted
 * with try-catch because OEMs ship different settings layouts.
 */
private fun openAssistantSettings(context: Context) {
    val candidates = listOf(
        Intent(Settings.ACTION_VOICE_INPUT_SETTINGS),
        Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
        Intent(Settings.ACTION_SETTINGS),
    ).map { it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
    for (intent in candidates) {
        if (runCatching { context.startActivity(intent) }.isSuccess) return
    }
}

@Composable
private fun StatusReportingCard(
    enabled: Boolean,
    usageAccessGranted: Boolean,
    report: PhoneAgentReportState,
    onEnabledChange: (Boolean) -> Unit,
    onOpenUsageAccess: () -> Unit,
    onSendNow: () -> Unit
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
                        Icons.Default.PhoneAndroid,
                        contentDescription = null,
                        tint = if (enabled) StatusConnected else TextSecondary
                    )
                }
                Spacer(modifier = Modifier.width(AppSpacing.lg))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Enviar estado del teléfono a la PC",
                        style = AppTypography.bodyLarge,
                        color = TextPrimary
                    )
                    Text(
                        text = "Batería, señal, red, memoria, almacenamiento y uso de hoy.",
                        style = AppTypography.bodySmall,
                        color = TextSecondary
                    )
                }
                Switch(
                    checked = enabled,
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

            Divider(color = SlateBorder)

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Acceso a datos de uso",
                        style = AppTypography.bodyLarge,
                        color = TextPrimary
                    )
                    Text(
                        text = if (usageAccessGranted) "Activado" else "Desactivado",
                        style = AppTypography.bodySmall,
                        color = if (usageAccessGranted) StatusConnected else StatusError
                    )
                }
            }
            if (!usageAccessGranted) {
                Text(
                    text = "Necesario para el tiempo por app y la app en primer plano.",
                    style = AppTypography.bodySmall,
                    color = TextSecondary
                )
                Button(
                    onClick = onOpenUsageAccess,
                    modifier = Modifier.fillMaxWidth(),
                    shape = AppShapes.button,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PrimaryIndigo,
                        contentColor = Color.White
                    )
                ) {
                    Text("Dar acceso a datos de uso", style = AppTypography.bodySmall)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
            ) {
                Button(
                    onClick = onSendNow,
                    enabled = !report.isSending,
                    shape = AppShapes.button,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PrimaryIndigo,
                        contentColor = Color.White
                    )
                ) {
                    Text("Enviar ahora", style = AppTypography.bodySmall)
                }
                if (report.isSending) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = PrimaryIndigo
                    )
                }
            }

            report.message?.let { message ->
                Text(
                    text = message,
                    style = AppTypography.bodySmall,
                    color = if (report.success == true) StatusConnected else StatusError
                )
            }
        }
    }
}

@Composable
private fun PhoneControlCard(
    enabled: Boolean,
    accessibilityEnabled: Boolean,
    phoneStateGranted: Boolean,
    recentCommands: List<PhoneCommandLogEntry>,
    onEnabledChange: (Boolean) -> Unit,
    onOpenAccessibility: () -> Unit,
    onRequestPhoneState: () -> Unit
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
                        Icons.Default.PhoneAndroid,
                        contentDescription = null,
                        tint = if (enabled && accessibilityEnabled) StatusConnected else TextSecondary
                    )
                }
                Spacer(modifier = Modifier.width(AppSpacing.lg))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Control desde la PC",
                        style = AppTypography.bodyLarge,
                        color = TextPrimary
                    )
                    Text(
                        text = "Leer la pantalla, tocar, escribir, desplazar y abrir apps.",
                        style = AppTypography.bodySmall,
                        color = TextSecondary
                    )
                }
                Switch(
                    checked = enabled,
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

            Divider(color = SlateBorder)

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Accesibilidad",
                        style = AppTypography.bodyLarge,
                        color = TextPrimary
                    )
                    Text(
                        text = if (accessibilityEnabled) "Activado" else "Desactivado",
                        style = AppTypography.bodySmall,
                        color = if (accessibilityEnabled) StatusConnected else StatusError
                    )
                }
                if (!accessibilityEnabled) {
                    Button(
                        onClick = onOpenAccessibility,
                        shape = AppShapes.button,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PrimaryIndigo,
                            contentColor = Color.White
                        )
                    ) {
                        Text("Activar", style = AppTypography.bodySmall)
                    }
                }
            }
            if (!accessibilityEnabled) {
                Text(
                    text = "Habilita IDUPI en Accesibilidad para que la PC pueda controlar el teléfono.",
                    style = AppTypography.bodySmall,
                    color = TextSecondary
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    Text(
                        text = "Si aparece bloqueado: Ajustes del teléfono > Apps > IDUPI > ⋮ > Permitir ajustes restringidos",
                        style = AppTypography.bodySmall,
                        color = TextSecondary
                    )
                }
            }

            Divider(color = SlateBorder)

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Tipo de red (4G/5G)",
                        style = AppTypography.bodyLarge,
                        color = TextPrimary
                    )
                    Text(
                        text = if (phoneStateGranted) "Activado" else "Desactivado",
                        style = AppTypography.bodySmall,
                        color = if (phoneStateGranted) StatusConnected else StatusError
                    )
                }
                if (!phoneStateGranted) {
                    Button(
                        onClick = onRequestPhoneState,
                        shape = AppShapes.button,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PrimaryIndigo,
                            contentColor = Color.White
                        )
                    ) {
                        Text("Permitir", style = AppTypography.bodySmall)
                    }
                }
            }
            if (!phoneStateGranted) {
                Text(
                    text = "Permite que el estado informe si estás en 4G o 5G.",
                    style = AppTypography.bodySmall,
                    color = TextSecondary
                )
            }

            Divider(color = SlateBorder)

            Text(
                text = "Actividad reciente",
                style = AppTypography.bodyLarge,
                color = TextPrimary
            )
            if (recentCommands.isEmpty()) {
                Text(
                    text = "Sin comandos todavía.",
                    style = AppTypography.bodySmall,
                    color = TextSecondary
                )
            } else {
                recentCommands.take(RECENT_COMMANDS_IN_UI).forEach { entry ->
                    RecentCommandRow(entry)
                }
            }
        }
    }
}

@Composable
private fun PhoneBubbleCard(
    enabled: Boolean,
    controlEnabled: Boolean,
    accessibilityEnabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    onOpenAccessibility: () -> Unit,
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
                        Icons.Default.ChatBubbleOutline,
                        contentDescription = null,
                        tint = if (enabled && controlEnabled && accessibilityEnabled) {
                            StatusConnected
                        } else {
                            TextSecondary
                        }
                    )
                }
                Spacer(modifier = Modifier.width(AppSpacing.lg))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Burbuja de IDUPI",
                        style = AppTypography.bodyLarge,
                        color = TextPrimary
                    )
                    Text(
                        text = "Pide cosas al agente desde una burbuja sobre otras apps.",
                        style = AppTypography.bodySmall,
                        color = TextSecondary
                    )
                }
                Switch(
                    checked = enabled,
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

            Divider(color = SlateBorder)

            when {
                !accessibilityEnabled -> {
                    Text(
                        text = "Necesita Accesibilidad activa para dibujarse sobre otras apps.",
                        style = AppTypography.bodySmall,
                        color = StatusError
                    )
                    Button(
                        onClick = onOpenAccessibility,
                        shape = AppShapes.button,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PrimaryIndigo,
                            contentColor = Color.White
                        )
                    ) {
                        Text("Activar Accesibilidad", style = AppTypography.bodySmall)
                    }
                }
                !controlEnabled -> Text(
                    text = "Necesita «Control desde la PC» encendido. Actívalo arriba para que la burbuja aparezca.",
                    style = AppTypography.bodySmall,
                    color = StatusError
                )
                else -> Text(
                    text = "La burbuja aparece sobre las demás apps: escribe o dicta tu pedido y el agente responde ahí.",
                    style = AppTypography.bodySmall,
                    color = TextSecondary
                )
            }
        }
    }
}

/**
 * assistant-key T2: "Asistente digital" states whether IDUPI holds the system
 * assistant role and opens the screen where the owner changes it. The role is
 * what makes a side-key long press start `AssistEntryActivity` already in
 * dictation.
 */
@Composable
private fun DigitalAssistantCard(
    roleHeld: Boolean,
    onChooseAssistant: () -> Unit,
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
                        Icons.Default.Mic,
                        contentDescription = null,
                        tint = if (roleHeld) StatusConnected else TextSecondary
                    )
                }
                Spacer(modifier = Modifier.width(AppSpacing.lg))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Asistente digital",
                        style = AppTypography.bodyLarge,
                        color = TextPrimary
                    )
                    Text(
                        text = assistantRoleSummary(roleHeld),
                        style = AppTypography.bodySmall,
                        color = if (roleHeld) StatusConnected else TextSecondary
                    )
                }
            }

            Divider(color = SlateBorder)

            Button(
                onClick = onChooseAssistant,
                modifier = Modifier.fillMaxWidth(),
                shape = AppShapes.button,
                colors = ButtonDefaults.buttonColors(
                    containerColor = PrimaryIndigo,
                    contentColor = Color.White
                )
            ) {
                Text("Elegir asistente", style = AppTypography.bodySmall)
            }
        }
    }
}

/**
 * phone-guardian T2: "Guardián del teléfono". Off by default; when on, the
 * watch list is applied by the 6 h pass and at screen off, and the owner can
 * add OEM suggestions with one tap. Levels cycle with the chip; removing a row
 * restores that app (background allow + standby active).
 */
@Composable
private fun GuardianCard(
    state: PhoneGuardianState,
    onEnabledChange: (Boolean) -> Unit,
    onLevelChange: (String, GuardianLevel) -> Unit,
    onRemove: (String) -> Unit,
    onAddSuggestion: (GuardianSuggestion) -> Unit,
    onRunNow: () -> Unit,
    onDismissMessage: () -> Unit,
) {
    val context = LocalContext.current
    val labelFor = remember(context) { AppLabels.resolver(context) }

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
                        Icons.Default.PhoneAndroid,
                        contentDescription = null,
                        tint = if (state.enabled) StatusConnected else TextSecondary
                    )
                }
                Spacer(modifier = Modifier.width(AppSpacing.lg))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Guardián del teléfono",
                        style = AppTypography.bodyLarge,
                        color = TextPrimary
                    )
                    Text(
                        text = "Mantiene a raya las apps que gastan batería o datos, " +
                            "con un pase cada 6 horas y al apagar la pantalla.",
                        style = AppTypography.bodySmall,
                        color = TextSecondary
                    )
                }
                Switch(
                    checked = state.enabled,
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

            state.message?.let { message ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = message,
                        style = AppTypography.bodySmall,
                        color = StatusError,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onDismissMessage) {
                        Text("Cerrar", style = AppTypography.bodySmall)
                    }
                }
            }

            if (!state.enabled) {
                Text(
                    text = "Apagado: ninguna app se limita y no corre ningún pase.",
                    style = AppTypography.bodySmall,
                    color = TextSecondary
                )
            } else {
                Divider(color = SlateBorder)

                if (state.entries.isEmpty()) {
                    Text(
                        text = "La lista está vacía. Añade una app desde «Sugeridas» o pide " +
                            "al agente «vigila <app>».",
                        style = AppTypography.bodySmall,
                        color = TextSecondary
                    )
                } else {
                    state.entries.forEach { entry ->
                        GuardianEntryRow(
                            entry = entry,
                            label = labelFor(entry.packageName) ?: entry.packageName,
                            onLevelChange = { level -> onLevelChange(entry.packageName, level) },
                            onRemove = { onRemove(entry.packageName) },
                        )
                    }
                }

                if (state.suggestions.isNotEmpty()) {
                    Divider(color = SlateBorder)
                    Text(
                        text = "Sugeridas para este teléfono",
                        style = AppTypography.bodySmall,
                        color = TextPrimary
                    )
                    state.suggestions.forEach { suggestion ->
                        GuardianSuggestionRow(
                            suggestion = suggestion,
                            label = labelFor(suggestion.packageName) ?: suggestion.label,
                            onAdd = { onAddSuggestion(suggestion) },
                        )
                    }
                }

                Divider(color = SlateBorder)

                Button(
                    onClick = onRunNow,
                    enabled = !state.busy,
                    modifier = Modifier.fillMaxWidth(),
                    shape = AppShapes.button,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PrimaryIndigo,
                        contentColor = Color.White
                    )
                ) {
                    Text(
                        if (state.busy) "Pasando…" else "Pasar ahora",
                        style = AppTypography.bodySmall
                    )
                }

                state.report?.let { report ->
                    Text(
                        text = report.lineText(),
                        style = AppTypography.bodySmall,
                        color = TextSecondary
                    )
                }
            }
        }
    }
}

@Composable
private fun GuardianEntryRow(
    entry: GuardianEntry,
    label: String,
    onLevelChange: (GuardianLevel) -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, style = AppTypography.bodySmall, color = TextPrimary)
            Text(
                text = entry.packageName,
                style = AppTypography.bodySmall,
                color = TextSecondary
            )
        }
        FilterChip(
            selected = false,
            onClick = { onLevelChange(nextGuardianLevel(entry.level)) },
            label = {
                Text(entry.level.label, style = AppTypography.bodySmall)
            }
        )
        Spacer(modifier = Modifier.width(AppSpacing.sm))
        TextButton(onClick = onRemove) {
            Text("Quitar", style = AppTypography.bodySmall, color = StatusError)
        }
    }
}

@Composable
private fun GuardianSuggestionRow(
    suggestion: GuardianSuggestion,
    label: String,
    onAdd: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, style = AppTypography.bodySmall, color = TextPrimary)
            if (suggestion.reason.isNotBlank()) {
                Text(
                    text = suggestion.reason,
                    style = AppTypography.bodySmall,
                    color = TextSecondary
                )
            }
        }
        Spacer(modifier = Modifier.width(AppSpacing.sm))
        TextButton(onClick = onAdd) {
            Text("Añadir", style = AppTypography.bodySmall, color = PrimaryIndigo)
        }
    }
}

/** None -> background -> strict -> stop -> none; the chip is the level picker. */
internal fun nextGuardianLevel(level: GuardianLevel): GuardianLevel = when (level) {
    GuardianLevel.NONE -> GuardianLevel.BACKGROUND
    GuardianLevel.BACKGROUND -> GuardianLevel.STRICT
    GuardianLevel.STRICT -> GuardianLevel.STOP
    GuardianLevel.STOP -> GuardianLevel.NONE
}


/**
 * lan-devices T1: "Dispositivos de tu Wi-Fi". Buscar scans mDNS + SSDP, each
 * row says what the device is and whether IDUPI can control it, and a paired
 * device opens a compact remote. Every action goes through the same driver
 * registry the `devices` command uses.
 */
@Composable
private fun LanDevicesCard(
    state: PhoneLanState,
    nearbyGranted: Boolean,
    onScan: () -> Unit,
    onPair: (String) -> Unit,
    onSelect: (String) -> Unit,
    onAction: (String, String, String?) -> Unit,
    onDismissMessage: () -> Unit,
) {
    val selected = state.devices.firstOrNull { it.id == state.selectedId }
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
                        Icons.Default.Wifi,
                        contentDescription = null,
                        tint = if (state.devices.any { it.paired }) StatusConnected else TextSecondary
                    )
                }
                Spacer(modifier = Modifier.width(AppSpacing.lg))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Dispositivos de tu Wi-Fi",
                        style = AppTypography.bodyLarge,
                        color = TextPrimary
                    )
                    Text(
                        text = "Encuentra la tele, el altavoz o el reproductor y contrólalo " +
                            "desde acá.",
                        style = AppTypography.bodySmall,
                        color = TextSecondary
                    )
                }
                if (state.scanning) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = PrimaryIndigo,
                        strokeWidth = 2.dp
                    )
                } else {
                    TextButton(onClick = onScan) {
                        Text("Buscar", style = AppTypography.bodySmall, color = PrimaryIndigo)
                    }
                }
            }

            state.message?.let { message ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = message,
                        style = AppTypography.bodySmall,
                        color = TextSecondary,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onDismissMessage) {
                        Text("Cerrar", style = AppTypography.bodySmall)
                    }
                }
            }

            if (LanPermissions.needsNearbyPermission() && !nearbyGranted) {
                Text(
                    text = "Sin «Dispositivos cercanos» solo se buscan equipos UPnP. " +
                        "Concede el permiso cuando lo pida Buscar.",
                    style = AppTypography.bodySmall,
                    color = TextSecondary
                )
            }

            Divider(color = SlateBorder)

            if (state.devices.isEmpty()) {
                Text(
                    text = "Todavía no hay dispositivos. Toca Buscar con la tele encendida " +
                        "y en la misma Wi-Fi.",
                    style = AppTypography.bodySmall,
                    color = TextSecondary
                )
            } else {
                state.devices.forEach { device ->
                    LanDeviceRow(
                        device = device,
                        busy = state.busyId == device.id,
                        selected = state.selectedId == device.id,
                        onPair = { onPair(device.id) },
                        onSelect = { onSelect(device.id) },
                    )
                }
            }

            if (selected != null) {
                Divider(color = SlateBorder)
                Text(
                    text = "Control de «${selected.name}»",
                    style = AppTypography.bodySmall,
                    color = TextPrimary
                )
                LanRemote(
                    enabled = state.busyId == null,
                    onAction = { action, value -> onAction(selected.id, action, value) },
                )
                TextButton(onClick = { onSelect(selected.id) }) {
                    Text("Cerrar control", style = AppTypography.bodySmall, color = TextSecondary)
                }
            }
        }
    }
}

/** PIN entry for an Android TV / Google TV that shows a 6-hex code. */
@Composable
private fun LanPinDialog(
    deviceName: String,
    submitting: Boolean,
    onCancel: () -> Unit,
    onSubmit: (String) -> Unit,
) {
    var pin by remember(deviceName) { mutableStateOf("") }
    fun valid(value: String): Boolean = value.length in 4..8 && value.all {
        it.isDigit() || it in 'a'..'f' || it in 'A'..'F'
    }
    AlertDialog(
        onDismissRequest = onCancel,
        title = {
            Text(
                if (deviceName.isBlank()) "PIN de la TV" else "PIN de «$deviceName»",
                style = AppTypography.bodyLarge,
                color = TextPrimary
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
                Text(
                    "Escribe el PIN que muestra la TV. Son 6 dígitos hexadecimales.",
                    style = AppTypography.bodySmall,
                    color = TextSecondary
                )
                OutlinedTextField(
                    value = pin,
                    onValueChange = { raw ->
                        pin = raw.filter {
                            it.isDigit() || it in 'a'..'f' || it in 'A'..'F'
                        }.uppercase().take(8)
                    },
                    singleLine = true,
                    label = { Text("PIN", style = AppTypography.bodySmall) },
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSubmit(pin) },
                enabled = valid(pin) && !submitting
            ) {
                Text(if (submitting) "Enviando…" else "Enviar", style = AppTypography.bodySmall)
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text("Cancelar", style = AppTypography.bodySmall)
            }
        },
    )
}

@Composable
private fun LanDeviceRow(
    device: LanDevice,
    busy: Boolean,
    selected: Boolean,
    onPair: () -> Unit,
    onSelect: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            lanKindIcon(device.kind),
            contentDescription = null,
            tint = if (device.paired) StatusConnected else TextSecondary,
            modifier = Modifier.size(24.dp)
        )
        Spacer(modifier = Modifier.width(AppSpacing.sm))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = device.name, style = AppTypography.bodySmall, color = TextPrimary)
            Text(
                text = "${device.ip} · ${lanDriverLabel(device)}",
                style = AppTypography.bodySmall,
                color = TextSecondary
            )
        }
        when {
            busy -> CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                color = PrimaryIndigo,
                strokeWidth = 2.dp
            )
            device.driver != null && !device.paired -> TextButton(onClick = onPair) {
                Text("Vincular", style = AppTypography.bodySmall, color = PrimaryIndigo)
            }
            device.paired -> TextButton(onClick = onSelect) {
                Text(
                    if (selected) "Cerrar" else "Control",
                    style = AppTypography.bodySmall,
                    color = PrimaryIndigo
                )
            }
        }
    }
}

@Composable
private fun LanRemote(
    enabled: Boolean,
    onAction: (String, String?) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
        ) {
            RemoteKey("Encender", Modifier.weight(1f), enabled) { onAction("power_on", null) }
            RemoteKey("Apagar", Modifier.weight(1f), enabled) { onAction("power_off", null) }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
        ) {
            RemoteKey("Vol −", Modifier.weight(1f), enabled) { onAction("volume_down", null) }
            RemoteKey("Silenciar", Modifier.weight(1f), enabled) { onAction("mute_on", null) }
            RemoteKey("Vol +", Modifier.weight(1f), enabled) { onAction("volume_up", null) }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
        ) {
            RemoteKey("Sonido", Modifier.weight(1f), enabled) { onAction("mute_off", null) }
            RemoteKey("Inicio", Modifier.weight(1f), enabled) { onAction("home", null) }
            RemoteKey("Atrás", Modifier.weight(1f), enabled) { onAction("back", null) }
        }
        RemoteKey("Arriba", Modifier.width(120.dp), enabled) { onAction("up", null) }
        Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
            RemoteKey("Izquierda", Modifier.width(120.dp), enabled) { onAction("left", null) }
            RemoteKey("OK", Modifier.width(120.dp), enabled) { onAction("ok", null) }
            RemoteKey("Derecha", Modifier.width(120.dp), enabled) { onAction("right", null) }
        }
        RemoteKey("Abajo", Modifier.width(120.dp), enabled) { onAction("down", null) }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
        ) {
            RemoteKey("YouTube", Modifier.weight(1f), enabled) { onAction("launch", "youtube") }
            RemoteKey("Netflix", Modifier.weight(1f), enabled) { onAction("launch", "netflix") }
        }
    }
}

@Composable
private fun RemoteKey(
    label: String,
    modifier: Modifier,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = AppShapes.button,
    ) {
        Text(
            text = label,
            style = AppTypography.bodySmall,
            color = if (enabled) TextPrimary else TextSecondary
        )
    }
}

private fun lanKindIcon(kind: LanKind) = when (kind) {
    LanKind.TV -> Icons.Default.Tv
    LanKind.PLAYER -> Icons.Default.Cast
    LanKind.SPEAKER -> Icons.Default.Speaker
    LanKind.ROUTER -> Icons.Default.Router
    LanKind.COMPUTER -> Icons.Default.Computer
    LanKind.OTHER -> Icons.Default.DevicesOther
}

private fun lanDriverLabel(device: LanDevice): String {
    val name = when (device.driver) {
        null -> "Sin control"
        "lg-webos" -> "LG webOS"
        "android-tv" -> "Android TV"
        "roku" -> "Roku"
        "samsung-tizen" -> "Samsung Tizen"
        else -> device.driver
    }
    return if (device.driverUntested) "$name (sin probar)" else name
}

@Composable
private fun RecentCommandRow(entry: PhoneCommandLogEntry) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "${PhoneCommandLogFormat.clock(entry.atMillis)} · ${entry.type} · ${entry.target}",
                style = AppTypography.bodySmall,
                color = TextPrimary
            )
            entry.error?.let { error ->
                Text(
                    text = error,
                    style = AppTypography.bodySmall,
                    color = StatusError
                )
            }
        }
        Text(
            text = if (entry.ok) "OK" else "Error",
            style = AppTypography.bodySmall,
            color = if (entry.ok) StatusConnected else StatusError
        )
    }
}

/** The recent-activity card stays scannable; the full log keeps 30 entries. */
private const val RECENT_COMMANDS_IN_UI = 8
