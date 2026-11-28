package com.idupi.app.ui.screens

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.idupi.app.data.lan.HomeDevice
import com.idupi.app.data.lan.HomeGroup
import com.idupi.app.data.lan.LanAction
import com.idupi.app.data.lan.LanDevice
import com.idupi.app.data.lan.LanKind
import com.idupi.app.data.lan.LanPermissions
import com.idupi.app.data.lan.canRepeat
import com.idupi.app.data.lan.wireName
import com.idupi.app.viewmodel.HomeRemoteState
import com.idupi.app.viewmodel.HomeSheetState
import com.idupi.app.viewmodel.HomeViewModel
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

/**
 * Hogar (home-control T2): every Wi-Fi device with its room, nickname and
 * status, and a device sheet with the redesigned remote.
 *
 * The list reads only [HomeViewModel.ui]; the sheet host reads its own state,
 * so a remote tap never recomposes the list and never resets the sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    onMenuClick: () -> Unit,
) {
    val ui by viewModel.ui.collectAsState()
    val context = LocalContext.current
    var nearbyGranted by remember { mutableStateOf(LanPermissions.hasNearby(context)) }
    val nearbyPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        nearbyGranted = granted
        viewModel.scan()
    }
    val scan = {
        if (LanPermissions.needsNearbyPermission() && !LanPermissions.hasNearby(context)) {
            nearbyPermission.launch(Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            viewModel.scan()
        }
    }
    LaunchedEffect(Unit) {
        nearbyGranted = LanPermissions.hasNearby(context)
        viewModel.refresh()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Hogar", style = AppTypography.appBarTitle, color = TextPrimary) },
                navigationIcon = {
                    IconButton(onClick = onMenuClick) {
                        Icon(Icons.Default.Menu, contentDescription = "Menú", tint = TextPrimary)
                    }
                },
                actions = {
                    TextButton(onClick = scan, enabled = !ui.scanning) {
                        if (ui.scanning) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                color = PrimaryIndigo,
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(
                                Icons.Default.Search,
                                contentDescription = null,
                                tint = PrimaryIndigo,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Spacer(modifier = Modifier.width(AppSpacing.xs))
                        Text("Buscar", style = AppTypography.bodySmall, color = PrimaryIndigo)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = SlateCard),
            )
        },
        containerColor = SlateBg,
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(horizontal = AppSpacing.screenPadding),
        ) {
            if (LanPermissions.needsNearbyPermission() && !nearbyGranted) {
                Text(
                    text = "Concede «Dispositivos cercanos» para encontrar también por mDNS.",
                    style = AppTypography.bodySmall,
                    color = TextSecondary,
                    modifier = Modifier.padding(vertical = AppSpacing.sm),
                )
            }
            ui.message?.let { message ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = AppSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = message,
                        style = AppTypography.bodySmall,
                        color = TextSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = viewModel::clearMessage) {
                        Text("Cerrar", style = AppTypography.bodySmall)
                    }
                }
            }
            if (ui.groups.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        Icons.Default.Home,
                        contentDescription = null,
                        tint = TextSecondary,
                        modifier = Modifier.size(48.dp),
                    )
                    Spacer(modifier = Modifier.height(AppSpacing.md))
                    Text(
                        "Todavía no hay equipos. Enciende la tele o el parlante y toca Buscar.",
                        style = AppTypography.bodySmall,
                        color = TextSecondary,
                    )
                }
            } else {
                HomeDeviceList(
                    groups = ui.groups,
                    onOpen = viewModel::open,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    HomeSheetHost(viewModel)
}

/** The list is its own composable so sheet state never recomposes it. */
@Composable
private fun HomeDeviceList(
    groups: List<HomeGroup>,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
        contentPadding = PaddingValues(bottom = AppSpacing.xl),
    ) {
        groups.forEach { group ->
            item(key = "room-${group.room}") {
                Text(
                    text = group.room,
                    style = AppTypography.titleSmall,
                    color = TextSecondary,
                    modifier = Modifier.padding(top = AppSpacing.md),
                )
            }
            items(group.devices, key = { it.device.id }) { home ->
                HomeDeviceRow(home, onOpen = { onOpen(home.device.id) })
            }
        }
    }
}

@Composable
private fun HomeDeviceRow(home: HomeDevice, onOpen: () -> Unit) {
    val status = homeStatus(home.device)
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AppSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                lanKindIcon(home.device.kind),
                contentDescription = null,
                tint = if (status == "vinculado") StatusConnected else TextSecondary,
                modifier = Modifier.size(28.dp),
            )
            Spacer(modifier = Modifier.width(AppSpacing.md))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = home.displayName,
                    style = AppTypography.bodyLarge,
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${home.room ?: "Sin habitación"} · ${home.device.ip}",
                    style = AppTypography.bodySmall,
                    color = TextSecondary,
                )
            }
            Text(
                text = status,
                style = AppTypography.bodySmall,
                color = when (status) {
                    "vinculado" -> StatusConnected
                    "sin control" -> TextSecondary
                    else -> StatusError
                },
            )
            Spacer(modifier = Modifier.width(AppSpacing.xs))
            Icon(
                Icons.Default.ChevronRight,
                contentDescription = "Abrir ${home.displayName}",
                tint = TextSecondary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

private fun homeStatus(device: LanDevice): String = when {
    device.driver == null -> "sin control"
    device.paired -> "vinculado"
    else -> "sin vincular"
}

/** The sheet is a sibling of the list; it collects only the per-device state. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeSheetHost(viewModel: HomeViewModel) {
    val sheet by viewModel.sheet.collectAsState()
    val current = sheet ?: return
    ModalBottomSheet(
        onDismissRequest = viewModel::close,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = SlateCard,
    ) {
        HomeDeviceSheet(
            sheet = current,
            onPair = viewModel::pair,
            onPinSubmit = viewModel::submitPin,
            onRun = viewModel::run,
            onSetRoom = viewModel::setRoom,
            onAddRoom = viewModel::addRoom,
            onSetNickname = viewModel::setNickname,
        )
    }
}

@Composable
private fun HomeDeviceSheet(
    sheet: HomeSheetState,
    onPair: () -> Unit,
    onPinSubmit: (String) -> Unit,
    onRun: (LanAction) -> Unit,
    onSetRoom: (String?) -> Unit,
    onAddRoom: (String) -> Unit,
    onSetNickname: (String) -> Unit,
) {
    var newRoomDialog by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = AppSpacing.lg)
            .padding(bottom = AppSpacing.xl),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.md),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                lanKindIcon(sheet.device.device.kind),
                contentDescription = null,
                tint = PrimaryIndigo,
                modifier = Modifier.size(32.dp),
            )
            Spacer(modifier = Modifier.width(AppSpacing.md))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    sheet.device.displayName,
                    style = AppTypography.bodyLarge,
                    color = TextPrimary,
                )
                Text(
                    "${sheet.device.device.ip} · ${driverLabel(sheet.driverId, sheet.driverUntested)}",
                    style = AppTypography.bodySmall,
                    color = TextSecondary,
                )
            }
        }

        HomeRemoteStatus(sheet)

        var nickname by remember(sheet.device.device.id, sheet.nickname) {
            mutableStateOf(sheet.nickname.orEmpty())
        }
        OutlinedTextField(
            value = nickname,
            onValueChange = { if (it.length <= 40) nickname = it },
            label = { Text("Apodo", style = AppTypography.bodySmall) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        TextButton(
            onClick = { onSetNickname(nickname) },
            enabled = nickname.isNotBlank() && nickname != sheet.nickname,
        ) {
            Text("Guardar apodo", style = AppTypography.bodySmall, color = PrimaryIndigo)
        }

        Text("Habitación", style = AppTypography.titleSmall, color = TextSecondary)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
            item {
                FilterChip(
                    selected = sheet.room == null,
                    onClick = { onSetRoom(null) },
                    label = { Text("Sin habitación", style = AppTypography.bodySmall) },
                )
            }
            items(sheet.rooms, key = { "room-$it" }) { room ->
                FilterChip(
                    selected = sheet.room == room,
                    onClick = { onSetRoom(room) },
                    label = { Text(room, style = AppTypography.bodySmall) },
                )
            }
            item {
                FilterChip(
                    selected = false,
                    onClick = { newRoomDialog = true },
                    label = { Text("Nueva habitación", style = AppTypography.bodySmall) },
                )
            }
        }

        when {
            sheet.driverId == null -> Text(
                "Este equipo está en tu Wi-Fi, pero IDUPI todavía no tiene control para él.",
                style = AppTypography.bodySmall,
                color = TextSecondary,
            )
            sheet.requiresPairing && !sheet.device.device.paired -> {
                Button(
                    onClick = onPair,
                    enabled = !sheet.pairing,
                    shape = AppShapes.button,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PrimaryIndigo,
                        contentColor = SlateBg,
                    ),
                ) {
                    Text(
                        if (sheet.pairing) "Vinculando…" else "Vincular",
                        style = AppTypography.bodySmall,
                    )
                }
                if (sheet.pinRequired) {
                    var pin by remember(sheet.device.device.id) { mutableStateOf("") }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
                    ) {
                        OutlinedTextField(
                            value = pin,
                            onValueChange = { raw ->
                                pin = raw.filter {
                                    it.isDigit() || it in 'a'..'f' || it in 'A'..'F'
                                }.uppercase().take(8)
                            },
                            label = { Text("PIN", style = AppTypography.bodySmall) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = { onPinSubmit(pin) },
                            enabled = pin.length in 4..8 && !sheet.pinSubmitting,
                        ) {
                            Text(
                                if (sheet.pinSubmitting) "Enviando…" else "Enviar PIN",
                                style = AppTypography.bodySmall,
                                color = PrimaryIndigo,
                            )
                        }
                    }
                }
            }
            else -> Text(
                "Vinculado",
                style = AppTypography.bodySmall,
                color = StatusConnected,
            )
        }

        if (sheet.driverId != null) {
            HomeRemote(
                sheet = sheet,
                enabled = sheet.device.device.paired || !sheet.requiresPairing,
                onRun = onRun,
            )
        }
    }

    if (newRoomDialog) {
        NewRoomDialog(
            onDismiss = { newRoomDialog = false },
            onCreate = { name ->
                newRoomDialog = false
                if (name.isNotBlank()) onAddRoom(name)
            },
        )
    }
}

/** Fixed-height status slot: a command never pushes the remote around. */
@Composable
private fun HomeRemoteStatus(sheet: HomeSheetState) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(24.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (sheet.remote.inFlight > 0) {
            CircularProgressIndicator(
                modifier = Modifier.size(14.dp),
                color = PrimaryIndigo,
                strokeWidth = 2.dp,
            )
        } else {
            Text(
                text = sheet.remote.status.ifBlank { " " },
                style = AppTypography.bodySmall,
                color = if (sheet.remote.failed) StatusError else TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun HomeRemote(
    sheet: HomeSheetState,
    enabled: Boolean,
    onRun: (LanAction) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val remote = sheet.remote
    fun supported(action: LanAction): Boolean = action.wireName() in sheet.supported
    fun press(action: LanAction) {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        onRun(action)
    }
    fun canPress(action: LanAction): Boolean =
        enabled && supported(action) && (remote.inFlight == 0 || action.canRepeat())

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.md),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            RemoteIcon(
                Icons.Default.Power,
                "Encender",
                enabled = canPress(LanAction.PowerOn),
            ) { press(LanAction.PowerOn) }
            RemoteIcon(
                Icons.Default.PowerSettingsNew,
                "Apagar",
                enabled = canPress(LanAction.PowerOff),
            ) { press(LanAction.PowerOff) }
            RemoteIcon(
                Icons.Default.Home,
                "Inicio",
                enabled = canPress(LanAction.Home),
            ) { press(LanAction.Home) }
            RemoteIcon(
                Icons.AutoMirrored.Filled.ArrowBack,
                "Atrás",
                enabled = canPress(LanAction.Back),
            ) { press(LanAction.Back) }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DirectionalPad(
                enabled = enabled,
                remote = remote,
                supported = { supported(it) },
                onPress = ::press,
            )
            VolumeRocker(
                enabled = enabled,
                remote = remote,
                supported = { supported(it) },
                onPress = ::press,
            )
        }

        if (sheet.supportsLaunch) {
            AppShortcuts(onRun = ::press, enabled = enabled && remote.inFlight == 0)
        }
    }
}

@Composable
private fun RemoteIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    FilledIconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(48.dp),
        shape = CircleShape,
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = SlateBorder.copy(alpha = 0.45f),
            contentColor = TextPrimary,
            disabledContainerColor = SlateBorder.copy(alpha = 0.2f),
            disabledContentColor = TextSecondary,
        ),
    ) {
        Icon(
            icon,
            contentDescription = description,
            tint = if (enabled) TextPrimary else TextSecondary,
        )
    }
}

@Composable
private fun DirectionalPad(
    enabled: Boolean,
    remote: HomeRemoteState,
    supported: (LanAction) -> Boolean,
    onPress: (LanAction) -> Unit,
) {
    fun can(action: LanAction): Boolean =
        enabled && supported(action) && (remote.inFlight == 0 || action.canRepeat())
    Box(
        modifier = Modifier
            .size(200.dp)
            .clip(CircleShape)
            .background(SlateBorder.copy(alpha = 0.35f)),
        contentAlignment = Alignment.Center,
    ) {
        IconButton(
            onClick = { onPress(LanAction.Up) },
            enabled = can(LanAction.Up),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 6.dp),
        ) {
            Icon(
                Icons.Default.KeyboardArrowUp,
                contentDescription = "Arriba",
                tint = if (can(LanAction.Up)) TextPrimary else TextSecondary,
            )
        }
        IconButton(
            onClick = { onPress(LanAction.Down) },
            enabled = can(LanAction.Down),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp),
        ) {
            Icon(
                Icons.Default.KeyboardArrowDown,
                contentDescription = "Abajo",
                tint = if (can(LanAction.Down)) TextPrimary else TextSecondary,
            )
        }
        IconButton(
            onClick = { onPress(LanAction.Left) },
            enabled = can(LanAction.Left),
            modifier = Modifier.align(Alignment.CenterStart).padding(start = 6.dp),
        ) {
            Icon(
                Icons.Default.KeyboardArrowLeft,
                contentDescription = "Izquierda",
                tint = if (can(LanAction.Left)) TextPrimary else TextSecondary,
            )
        }
        IconButton(
            onClick = { onPress(LanAction.Right) },
            enabled = can(LanAction.Right),
            modifier = Modifier.align(Alignment.CenterEnd).padding(end = 6.dp),
        ) {
            Icon(
                Icons.Default.KeyboardArrowRight,
                contentDescription = "Derecha",
                tint = if (can(LanAction.Right)) TextPrimary else TextSecondary,
            )
        }
        FilledIconButton(
            onClick = { onPress(LanAction.Ok) },
            enabled = can(LanAction.Ok),
            modifier = Modifier.size(64.dp),
            shape = CircleShape,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = PrimaryIndigo,
                contentColor = SlateBg,
                disabledContainerColor = SlateBorder,
                disabledContentColor = TextSecondary,
            ),
        ) {
            Icon(Icons.Default.Check, contentDescription = "OK")
        }
    }
}

@Composable
private fun VolumeRocker(
    enabled: Boolean,
    remote: HomeRemoteState,
    supported: (LanAction) -> Boolean,
    onPress: (LanAction) -> Unit,
) {
    fun can(action: LanAction): Boolean = enabled && supported(action)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
    ) {
        Column(
            modifier = Modifier
                .width(56.dp)
                .clip(CircleShape)
                .background(SlateBorder.copy(alpha = 0.45f))
                .padding(vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            IconButton(onClick = { onPress(LanAction.VolumeUp) }, enabled = can(LanAction.VolumeUp)) {
                Icon(
                    Icons.Default.VolumeUp,
                    contentDescription = "Subir volumen",
                    tint = if (can(LanAction.VolumeUp)) TextPrimary else TextSecondary,
                )
            }
            IconButton(
                onClick = { onPress(LanAction.VolumeDown) },
                enabled = can(LanAction.VolumeDown),
            ) {
                Icon(
                    Icons.Default.VolumeDown,
                    contentDescription = "Bajar volumen",
                    tint = if (can(LanAction.VolumeDown)) TextPrimary else TextSecondary,
                )
            }
        }
        IconButton(
            onClick = { onPress(LanAction.MuteOn) },
            enabled = enabled && supported(LanAction.MuteOn),
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(SlateBorder.copy(alpha = 0.45f)),
        ) {
            Icon(
                Icons.Default.VolumeOff,
                contentDescription = "Silenciar",
                tint = if (enabled && supported(LanAction.MuteOn)) TextPrimary else TextSecondary,
            )
        }
    }
}

@Composable
private fun AppShortcuts(enabled: Boolean, onRun: (LanAction) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
        items(listOf("YouTube", "Netflix", "Disney+", "Prime")) { name ->
            FilterChip(
                selected = false,
                onClick = { onRun(LanAction.Launch(name)) },
                enabled = enabled,
                label = { Text(name, style = AppTypography.bodySmall) },
            )
        }
    }
}

@Composable
private fun NewRoomDialog(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Nueva habitación", style = AppTypography.bodyLarge, color = TextPrimary) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { if (it.length <= 40) name = it },
                label = { Text("Nombre", style = AppTypography.bodySmall) },
                singleLine = true,
            )
        },
        confirmButton = {
            TextButton(onClick = { onCreate(name) }, enabled = name.isNotBlank()) {
                Text("Crear", style = AppTypography.bodySmall)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancelar", style = AppTypography.bodySmall)
            }
        },
    )
}

private fun driverLabel(driver: String?, untested: Boolean): String {
    val name = when (driver) {
        null -> "Sin control"
        "lg-webos" -> "LG webOS"
        "android-tv" -> "Android TV"
        "roku" -> "Roku"
        "samsung-tizen" -> "Samsung Tizen"
        else -> driver
    }
    return if (untested) "$name (sin probar)" else name
}

private fun lanKindIcon(kind: LanKind) = when (kind) {
    LanKind.TV -> Icons.Default.Tv
    LanKind.PLAYER -> Icons.Default.Cast
    LanKind.SPEAKER -> Icons.Default.Speaker
    LanKind.ROUTER -> Icons.Default.Router
    LanKind.COMPUTER -> Icons.Default.Computer
    LanKind.OTHER -> Icons.Default.DevicesOther
}
