package com.idupi.app.ui.screens

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.idupi.app.data.edition.EditionFeatures
import com.idupi.app.data.notification.DeliveryNotifications
import com.idupi.app.data.notification.NotificationPermissionState
import com.idupi.app.data.notification.POST_NOTIFICATIONS_API
import com.idupi.app.data.notification.hasPostNotificationsPermission
import com.idupi.app.domain.model.DeliveryFileCategory
import com.idupi.app.domain.model.DeliveryFileTypes
import com.idupi.app.domain.model.DeliveryInfo
import com.idupi.app.domain.model.formatDeliverySize
import com.idupi.app.domain.model.relativeDeliveryTime
import com.idupi.app.ui.theme.*
import com.idupi.app.viewmodel.DeliveriesViewModel
import com.idupi.app.viewmodel.DeliveryFileState
import com.idupi.app.viewmodel.DeliveryInstallState

/**
 * Entregas: APKs pushed from the PC with `idupi-push <archivo.apk>`.
 *
 * The unknown-sources gate is re-checked on every resume, so coming back from
 * the system settings screen unlocks "Instalar" without reloading the list.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeliveriesScreen(
    viewModel: DeliveriesViewModel,
    onMenuClick: () -> Unit,
) {
    val deliveries by viewModel.deliveries.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val installStates by viewModel.installStates.collectAsState()
    val fileStates by viewModel.fileStates.collectAsState()
    val permissionGranted by viewModel.permissionGranted.collectAsState()
    val message by viewModel.message.collectAsState()

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(message) {
        val text = message ?: return@LaunchedEffect
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
        viewModel.clearMessage()
    }

    // The ping can be blocked by the API 33 runtime permission OR by a muted
    // channel; both leave deliveries listed here, so the banner explains why
    // no notification arrived.
    var notificationsBlocked by remember {
        mutableStateOf(!DeliveryNotifications(context).canPost())
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        notificationsBlocked = !DeliveryNotifications(context).canPost()
    }
    val requestNotifications: () -> Unit = {
        if (Build.VERSION.SDK_INT >= POST_NOTIFICATIONS_API &&
            !hasPostNotificationsPermission(context) &&
            !NotificationPermissionState.wasAsked(context)
        ) {
            NotificationPermissionState.markAsked(context)
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            // Already answered, or muted in settings: the system screen is the
            // only place that can flip it.
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            runCatching { context.startActivity(intent) }
        }
        Unit
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshPermission()
                viewModel.refresh()
                viewModel.onScreenResumed()
                notificationsBlocked = !DeliveryNotifications(context).canPost()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val openInstallSettings: () -> Unit = {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        )
        // A stripped ROM may not ship the screen; the gate text still explains
        // what to enable, so a failure here must not crash the app.
        runCatching { context.startActivity(intent) }
        Unit
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            "Entregas",
                            style = AppTypography.appBarTitle,
                            color = TextPrimary
                        )
                        Text(
                            when {
                                deliveries.isEmpty() -> "Archivos desde la PC"
                                deliveries.size == 1 -> "1 entrega desde la PC"
                                else -> "${deliveries.size} entregas desde la PC"
                            },
                            style = AppTypography.labelSmall,
                            color = TextSecondary
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onMenuClick) {
                        Icon(Icons.Default.Menu, contentDescription = "Menú", tint = TextPrimary)
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.refresh() }) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = "Refrescar",
                            tint = TextPrimary
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = SlateCard)
            )
        },
        containerColor = SlateBg
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(horizontal = AppSpacing.md, vertical = AppSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
        ) {
            if (EditionFeatures.apkInstall && !permissionGranted && deliveries.any { it.isApk }) {
                InstallPermissionCard(onOpenSettings = openInstallSettings)
            }

            if (notificationsBlocked) {
                NotificationPermissionCard(onEnable = requestNotifications)
            }

            when {
                isLoading && deliveries.isEmpty() -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = PrimaryIndigo)
                    }
                }

                deliveries.isEmpty() -> EmptyDeliveries()

                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
                    ) {
                        items(deliveries, key = { it.id }) { delivery ->
                            if (delivery.isApk) {
                                DeliveryRow(
                                    delivery = delivery,
                                    state = installStates[delivery.id]
                                        ?: DeliveryInstallState.Idle,
                                    fileState = fileStates[delivery.id]
                                        ?: DeliveryFileState.Idle,
                                    onInstall = { viewModel.install(delivery) },
                                    onSave = { viewModel.save(delivery) },
                                    onShare = { viewModel.share(delivery) },
                                    onDelete = { viewModel.delete(delivery) },
                                    canInstall = permissionGranted
                                )
                            } else {
                                FileDeliveryRow(
                                    delivery = delivery,
                                    state = fileStates[delivery.id]
                                        ?: DeliveryFileState.Idle,
                                    onSave = { viewModel.save(delivery) },
                                    onOpen = { viewModel.open(delivery) },
                                    onShare = { viewModel.share(delivery) },
                                    onDelete = { viewModel.delete(delivery) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Notification gate. Android 13+ needs `POST_NOTIFICATIONS` at runtime (asked
 * once from MainActivity); before that, or once answered, the system's app
 * notification settings is the only fix. Deliveries stay listed either way.
 */
@Composable
private fun NotificationPermissionCard(onEnable: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = AppShapes.card,
        color = SlateCard,
        border = BorderStroke(1.dp, StatusWorking.copy(alpha = 0.6f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AppSpacing.md),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
            ) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(StatusWorking.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.NotificationsOff,
                        contentDescription = null,
                        tint = StatusWorking,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Text(
                    text = "Las notificaciones están desactivadas",
                    style = AppTypography.bodySmall.copy(fontWeight = FontWeight.Bold, fontSize = 14.sp),
                    color = TextPrimary
                )
            }
            Text(
                text = "Las entregas que lleguen desde la PC no van a avisarte. " +
                    "Igual vas a verlas en esta pantalla.",
                style = AppTypography.labelSmall,
                color = TextSecondary
            )
            OutlinedButton(
                onClick = onEnable,
                shape = AppShapes.button,
                border = BorderStroke(1.dp, StatusWorking.copy(alpha = 0.6f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = StatusWorking)
            ) {
                Text(
                    "Activar notificaciones",
                    style = AppTypography.labelSmall.copy(fontWeight = FontWeight.Bold)
                )
            }
        }
    }
}

/**
 * Unknown-sources gate. Android asks once per app; until it is granted no
 * session can be committed, so this card sits above the list.
 */
@Composable
private fun InstallPermissionCard(onOpenSettings: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = AppShapes.card,
        color = SlateCard,
        border = BorderStroke(1.dp, StatusWorking.copy(alpha = 0.6f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AppSpacing.md),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
            ) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(StatusWorking.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.FileDownload,
                        contentDescription = null,
                        tint = StatusWorking,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Text(
                    text = "Permite instalar apps desde IDUPI",
                    style = AppTypography.bodySmall.copy(fontWeight = FontWeight.Bold, fontSize = 14.sp),
                    color = TextPrimary
                )
            }
            Text(
                text = "Android necesita este permiso para instalar las APKs que llegan desde la PC.",
                style = AppTypography.labelSmall,
                color = TextSecondary
            )
            OutlinedButton(
                onClick = onOpenSettings,
                shape = AppShapes.button,
                border = BorderStroke(1.dp, StatusWorking.copy(alpha = 0.6f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = StatusWorking)
            ) {
                Text(
                    "Abrir ajustes",
                    style = AppTypography.labelSmall.copy(fontWeight = FontWeight.Bold)
                )
            }
        }
    }
}

@Composable
private fun EmptyDeliveries() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
        ) {
            Icon(
                Icons.Default.FileDownload,
                contentDescription = null,
                tint = TextSecondary.copy(alpha = 0.4f),
                modifier = Modifier.size(40.dp)
            )
            Text(
                "No hay entregas. En la PC: idupi-push <archivo>",
                style = AppTypography.labelSmall,
                color = TextSecondary,
                modifier = Modifier.padding(horizontal = AppSpacing.lg)
            )
        }
    }
}

/**
 * One APK delivery: "Instalar" keeps the install flow untouched, and the row
 * also offers "Guardar"/"Compartir" (deliveries-everything T2 machinery) so
 * the owner can keep the APK in Downloads/IDUPI and publish it later. There is
 * no "Abrir" here: "Instalar" is the APK's open action.
 */
@Composable
private fun DeliveryRow(
    delivery: DeliveryInfo,
    state: DeliveryInstallState,
    fileState: DeliveryFileState,
    onInstall: () -> Unit,
    onSave: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    canInstall: Boolean,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = AppShapes.card,
        color = SlateCard,
        border = BorderStroke(1.dp, SlateBorder)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AppSpacing.md),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(PrimaryIndigo.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.FileDownload,
                        contentDescription = null,
                        tint = PrimaryIndigo,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = delivery.name,
                        style = AppTypography.bodySmall.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp
                        ),
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${formatDeliverySize(delivery.size)} · " +
                            relativeDeliveryTime(delivery.createdAt),
                        style = AppTypography.labelSmall,
                        color = TextSecondary
                    )
                    Text(
                        text = delivery.sourcePath,
                        style = AppTypography.labelSmall.copy(fontSize = 10.sp),
                        color = TextSecondary.copy(alpha = 0.7f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.size(32.dp),
                    enabled = state !is DeliveryInstallState.Downloading &&
                        state !is DeliveryInstallState.Installing &&
                        fileState !is DeliveryFileState.Saving
                ) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "Borrar",
                        tint = TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
            ) {
                Box(modifier = Modifier.weight(1f, fill = false)) {
                    when (state) {
                        DeliveryInstallState.Idle -> {
                            if (EditionFeatures.apkInstall) Button(
                                onClick = onInstall,
                                enabled = canInstall,
                                modifier = Modifier.heightIn(min = 40.dp),
                                shape = AppShapes.button,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = PrimaryIndigo,
                                    contentColor = Color.White
                                ),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    "Instalar",
                                    style = AppTypography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    maxLines = 1
                                )
                            }
                        }

                        is DeliveryInstallState.Downloading -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
                            ) {
                                Text(
                                    "Descargando…",
                                    style = AppTypography.labelSmall,
                                    color = PrimaryIndigo
                                )
                                val progress = state.progress
                                if (progress != null) {
                                    LinearProgressIndicator(
                                        progress = { progress },
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(4.dp),
                                        color = PrimaryIndigo,
                                        trackColor = SlateBorder
                                    )
                                } else {
                                    LinearProgressIndicator(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(4.dp),
                                        color = PrimaryIndigo,
                                        trackColor = SlateBorder
                                    )
                                }
                            }
                        }

                        DeliveryInstallState.Installing -> {
                            Text(
                                "Esperando confirmación del sistema…",
                                style = AppTypography.labelSmall,
                                color = StatusWorking
                            )
                        }

                        DeliveryInstallState.Installed -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(AppSpacing.xs)
                            ) {
                                Icon(
                                    Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = StatusConnected,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    "APK instalada",
                                    style = AppTypography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = StatusConnected
                                )
                            }
                        }

                        is DeliveryInstallState.Failed -> Unit
                    }
                }

                Box(modifier = Modifier.widthIn(max = 120.dp)) {
                    // Same save/share machinery file deliveries use; the install
                    // flow beside it is independent of it.
                    FileDeliveryActions(
                        state = fileState,
                        onSave = onSave,
                        onOpen = null,
                        onShare = onShare,
                        inline = true,
                        outlinedSave = true,
                    )
                }
            }

            if (state is DeliveryInstallState.Failed) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.xs)
                ) {
                    Icon(
                        Icons.Default.ErrorOutline,
                        contentDescription = null,
                        tint = StatusError,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        state.message,
                        style = AppTypography.labelSmall,
                        color = StatusError
                    )
                }
            }

            if (fileState is DeliveryFileState.Failed) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.xs)
                ) {
                    Icon(
                        Icons.Default.ErrorOutline,
                        contentDescription = null,
                        tint = StatusError,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        fileState.message,
                        style = AppTypography.labelSmall,
                        color = StatusError
                    )
                }
            }
        }
    }
}

/**
 * One non-APK delivery (deliveries-everything T2): type from the mime, size,
 * and Guardar -> Abrir/Compartir. "Abrir" only exists while the saved content
 * URI still resolves; the ViewModel re-checks it before the intent.
 */
@Composable
private fun FileDeliveryRow(
    delivery: DeliveryInfo,
    state: DeliveryFileState,
    onSave: () -> Unit,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    val category = DeliveryFileTypes.category(delivery.mimeType, delivery.name)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = AppShapes.card,
        color = SlateCard,
        border = BorderStroke(1.dp, SlateBorder)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AppSpacing.md),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(PrimaryIndigo.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = fileIcon(category),
                        contentDescription = null,
                        tint = PrimaryIndigo,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = delivery.name,
                        style = AppTypography.bodySmall.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp
                        ),
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${category.label} · ${formatDeliverySize(delivery.size)} · " +
                            relativeDeliveryTime(delivery.createdAt),
                        style = AppTypography.labelSmall,
                        color = TextSecondary
                    )
                    Text(
                        text = delivery.sourcePath,
                        style = AppTypography.labelSmall.copy(fontSize = 10.sp),
                        color = TextSecondary.copy(alpha = 0.7f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.size(32.dp),
                    enabled = state !is DeliveryFileState.Saving
                ) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "Borrar",
                        tint = TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            FileDeliveryActions(
                state = state,
                onSave = onSave,
                onOpen = onOpen,
                onShare = onShare,
            )
        }
    }
}

/**
 * "Guardar" -> progress -> "Abrir"/"Compartir" (deliveries-everything T2),
 * driven by [DeliveryFileState]. Shared by file rows and APK rows; APK rows
 * pass `onOpen = null` because "Instalar" is their open action.
 */
@Composable
private fun FileDeliveryActions(
    state: DeliveryFileState,
    onSave: () -> Unit,
    onOpen: (() -> Unit)?,
    onShare: () -> Unit,
    inline: Boolean = false,
    outlinedSave: Boolean = false,
) {
    when (state) {
        DeliveryFileState.Idle -> SaveFileButton(onSave, outlined = outlinedSave)

        is DeliveryFileState.Saving -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
            ) {
                Text(
                    "Guardando…",
                    style = AppTypography.labelSmall,
                    color = PrimaryIndigo
                )
                val progress = state.progress
                if (progress != null) {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .weight(1f)
                            .height(4.dp),
                        color = PrimaryIndigo,
                        trackColor = SlateBorder
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .weight(1f)
                            .height(4.dp),
                        color = PrimaryIndigo,
                        trackColor = SlateBorder
                    )
                }
            }
        }

        is DeliveryFileState.Saved -> {
            Row(
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (onOpen != null) {
                    Button(
                        onClick = onOpen,
                        shape = AppShapes.button,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PrimaryIndigo,
                            contentColor = Color.White
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Text(
                            "Abrir",
                            style = AppTypography.labelSmall.copy(
                                fontWeight = FontWeight.Bold
                            )
                        )
                    }
                }
                OutlinedButton(
                    onClick = onShare,
                    modifier = Modifier.heightIn(min = 40.dp),
                    shape = AppShapes.button,
                    border = BorderStroke(1.dp, SlateBorder),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = TextPrimary
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Text(
                        "Compartir",
                        style = AppTypography.labelSmall.copy(
                            fontWeight = FontWeight.Bold
                        ),
                        maxLines = 1
                    )
                }
            }
        }

        is DeliveryFileState.Failed -> {
            if (inline) {
                SaveFileButton(onSave, outlined = outlinedSave)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(AppSpacing.xs)
                    ) {
                        Icon(
                            Icons.Default.ErrorOutline,
                            contentDescription = null,
                            tint = StatusError,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            state.message,
                            style = AppTypography.labelSmall,
                            color = StatusError
                        )
                    }
                    SaveFileButton(onSave, outlined = outlinedSave)
                }
            }
        }
    }
}

@Composable
private fun SaveFileButton(onSave: () -> Unit, outlined: Boolean = false) {
    if (outlined) {
        OutlinedButton(
            onClick = onSave,
            modifier = Modifier.heightIn(min = 40.dp),
            shape = AppShapes.button,
            border = BorderStroke(1.dp, SlateBorder),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = TextPrimary),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
        ) {
            Text(
                "Guardar",
                style = AppTypography.labelSmall.copy(fontWeight = FontWeight.Bold),
                maxLines = 1
            )
        }
    } else {
        Button(
            onClick = onSave,
            modifier = Modifier.heightIn(min = 40.dp),
            shape = AppShapes.button,
            colors = ButtonDefaults.buttonColors(
                containerColor = PrimaryIndigo,
                contentColor = Color.White
            ),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
        ) {
            Text(
                "Guardar",
                style = AppTypography.labelSmall.copy(fontWeight = FontWeight.Bold),
                maxLines = 1
            )
        }
    }
}

private fun fileIcon(category: DeliveryFileCategory): ImageVector = when (category) {
    DeliveryFileCategory.DOCUMENT -> Icons.Default.Description
    DeliveryFileCategory.IMAGE -> Icons.Default.Image
    DeliveryFileCategory.VIDEO -> Icons.Default.VideoFile
    DeliveryFileCategory.AUDIO -> Icons.Default.Audiotrack
    DeliveryFileCategory.ARCHIVE -> Icons.Default.FolderZip
    DeliveryFileCategory.FILE -> Icons.Default.InsertDriveFile
}
