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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.idupi.app.data.lan.HomeDevice
import com.idupi.app.data.lan.HomeGroup
import com.idupi.app.data.lan.LanAction
import com.idupi.app.data.lan.LanDevice
import com.idupi.app.data.lan.LanKind
import com.idupi.app.data.lan.LanPending
import com.idupi.app.data.lan.LanPermissions
import com.idupi.app.data.lan.VendorLabel
import com.idupi.app.data.lan.canRepeat
import com.idupi.app.data.lan.care.CareCatalog
import com.idupi.app.data.lan.care.CareNeed
import com.idupi.app.data.lan.care.CareOption
import com.idupi.app.data.lan.care.CareRisk
import com.idupi.app.data.lan.homeassistant.HomeAssistantProtocol
import com.idupi.app.data.lan.shelly.ShellyProtocol
import com.idupi.app.data.lan.wled.WledProtocol
import com.idupi.app.data.lan.wireName
import com.idupi.app.data.xiaomi.miio.MiotControl
import com.idupi.app.data.xiaomi.miio.MiotControlKind
import com.idupi.app.data.xiaomi.miio.MiotOption
import com.idupi.app.data.xiaomi.miio.MiotRange
import com.idupi.app.data.xiaomi.miio.MiotValues
import com.idupi.app.data.xiaomi.miio.XiaomiDeviceController
import com.idupi.app.viewmodel.HomeRemoteState
import com.idupi.app.viewmodel.HomeSheetState
import com.idupi.app.viewmodel.HomeViewModel
import com.idupi.app.viewmodel.RemoteLink
import com.idupi.app.viewmodel.XiaomiControlValue
import com.idupi.app.viewmodel.XiaomiSheetState
import com.idupi.app.ui.theme.AppShapes
import com.idupi.app.ui.theme.AppSpacing
import com.idupi.app.ui.theme.AppTypography
import com.idupi.app.ui.theme.AccentSoft
import com.idupi.app.ui.theme.PrimaryIndigo
import com.idupi.app.ui.theme.SlateBg
import com.idupi.app.ui.theme.SlateBorder
import com.idupi.app.ui.theme.SlateCard
import com.idupi.app.ui.theme.StatusConnected
import com.idupi.app.ui.theme.StatusError
import com.idupi.app.ui.theme.StatusWorking
import com.idupi.app.ui.theme.TextPrimary
import com.idupi.app.ui.theme.TextSecondary
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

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
                if (ui.pending.isNotEmpty()) {
                    PendingPairingCard(
                        pending = ui.pending,
                        onOpen = viewModel::open,
                    )
                }
                HomeDeviceList(
                    groups = ui.groups,
                    cloudOnly = ui.xiaomiCloudOnly,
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
    cloudOnly: Set<String>,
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
                HomeDeviceRow(
                    home = home,
                    cloudOnly = home.device.id in cloudOnly,
                    onOpen = { onOpen(home.device.id) },
                )
            }
        }
    }
}

/**
 * The "N dispositivos para vincular" callout (C1): devices IDUPI already sees
 * on the Wi-Fi whose driver still needs the owner to tap Vincular. Before this
 * card they only appeared buried in the rooms list with a "sin vincular" tag.
 */
@Composable
private fun PendingPairingCard(pending: List<HomeDevice>, onOpen: (String) -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = AppSpacing.md),
        colors = CardDefaults.cardColors(containerColor = AccentSoft),
        shape = AppShapes.card,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AppSpacing.md),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.Link,
                    contentDescription = null,
                    tint = PrimaryIndigo,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(AppSpacing.sm))
                Text(
                    text = LanPending.label(pending.size),
                    style = AppTypography.titleSmall,
                    color = TextPrimary,
                    modifier = Modifier.weight(1f),
                )
            }
            pending.forEach { home ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AppShapes.button)
                        .clickable { onOpen(home.device.id) }
                        .padding(vertical = AppSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        lanKindIcon(home.device.kind),
                        contentDescription = null,
                        tint = TextSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(AppSpacing.sm))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = home.displayName,
                            style = AppTypography.bodySmall,
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = listOfNotNull(
                                home.device.ip,
                                home.device.vendor?.takeIf { it.isNotBlank() },
                            ).joinToString(" · "),
                            style = AppTypography.bodySmall,
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    TextButton(onClick = { onOpen(home.device.id) }) {
                        Text("Vincular", style = AppTypography.bodySmall, color = PrimaryIndigo)
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeDeviceRow(home: HomeDevice, cloudOnly: Boolean, onOpen: () -> Unit) {
    val status = homeStatus(home.device, cloudOnly)
    val isXiaomi = home.device.kind == LanKind.XIAOMI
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
                tint = when {
                    isXiaomi -> PrimaryIndigo
                    status == "vinculado" -> StatusConnected
                    else -> TextSecondary
                },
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
                    text = "${home.room ?: "Sin habitación"} · " +
                        if (isXiaomi) {
                            home.device.model ?: "Xiaomi"
                        } else {
                            home.device.ip
                        },
                    style = AppTypography.bodySmall,
                    color = TextSecondary,
                )
                // C3: a cryptic OEM name ("XP1GE") gets its brand from the OUI.
                VendorLabel.brandLine(home.device)?.let { brand ->
                    Text(
                        text = brand,
                        style = AppTypography.bodySmall,
                        color = TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(
                text = status,
                style = AppTypography.bodySmall,
                color = when (status) {
                    "vinculado", "Xiaomi" -> StatusConnected
                    "sin control", "solo nube" -> TextSecondary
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

private fun homeStatus(device: LanDevice, cloudOnly: Boolean): String = when {
    device.kind == LanKind.XIAOMI && (cloudOnly || !device.paired) -> "solo nube"
    device.kind == LanKind.XIAOMI -> "Xiaomi"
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
            onApplyCare = viewModel::applyCare,
            onRevertCare = viewModel::revertCare,
            onAdbPair = { port, code -> viewModel.pairAdb(port, code) },
            onAdbConnect = viewModel::connectAdb,
            onRefreshXiaomi = viewModel::refreshXiaomi,
            onToggleXiaomiPower = viewModel::toggleXiaomiPower,
            onSetXiaomi = viewModel::setXiaomi,
            onRunXiaomiAction = viewModel::runXiaomiAction,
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
    onApplyCare: (String) -> Unit,
    onRevertCare: (String) -> Unit,
    onAdbPair: (Int, String) -> Unit,
    onAdbConnect: (Int?) -> Unit,
    onRefreshXiaomi: () -> Unit,
    onToggleXiaomiPower: (MiotControl, Boolean) -> Unit,
    onSetXiaomi: (MiotControl, JsonElement) -> Unit,
    onRunXiaomiAction: (MiotControl) -> Unit,
) {
    var newRoomDialog by remember { mutableStateOf(false) }
    var explainKey by remember(sheet.device.device.id) { mutableStateOf<String?>(null) }
    val explainOption = sheet.careOptions.firstOrNull { it.key == explainKey }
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
                    if (sheet.xiaomi != null) {
                        "Xiaomi · ${sheet.xiaomi.model}"
                    } else {
                            "${sheet.device.device.ip} · " +
                                driverLabel(sheet.driverId, sheet.driverUntested)
                        },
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

            if (sheet.xiaomi != null) {
                XiaomiCard(
                    state = sheet.xiaomi,
                    onRefresh = onRefreshXiaomi,
                    onTogglePower = onToggleXiaomiPower,
                    onSet = onSetXiaomi,
                    onAction = onRunXiaomiAction,
                )
            } else {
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
                        val isTokenDriver = sheet.driverId == HomeAssistantProtocol.DRIVER_ID
                        var pin by remember(sheet.device.device.id) { mutableStateOf("") }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
                        ) {
                            OutlinedTextField(
                                value = pin,
                                onValueChange = { raw ->
                                    pin = if (isTokenDriver) {
                                        raw.filter { it != '\n' && it != '\r' }
                                            .take(HomeAssistantProtocol.MAX_TOKEN_LENGTH)
                                    } else {
                                        raw.filter {
                                            it.isDigit() || it in 'a'..'f' || it in 'A'..'F'
                                        }.uppercase().take(8)
                                    }
                                },
                                label = {
                                    Text(
                                        if (isTokenDriver) "Token de acceso" else "PIN",
                                        style = AppTypography.bodySmall,
                                    )
                                },
                                visualTransformation = if (isTokenDriver) {
                                    PasswordVisualTransformation()
                                } else {
                                    androidx.compose.ui.text.input.VisualTransformation.None
                                },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = { onPinSubmit(pin.trim()) },
                                enabled = if (isTokenDriver) {
                                    pin.trim().length >= HomeAssistantProtocol.MIN_TOKEN_LENGTH &&
                                        !sheet.pinSubmitting
                                } else {
                                    pin.length in 4..8 && !sheet.pinSubmitting
                                },
                            ) {
                                Text(
                                    when {
                                        sheet.pinSubmitting -> "Enviando…"
                                        isTokenDriver -> "Guardar token"
                                        else -> "Enviar PIN"
                                    },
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

            if (sheet.careOptions.isNotEmpty()) {
                Divider(color = SlateBorder)
                CareSection(
                    options = sheet.careOptions,
                    onOpen = { option -> explainKey = option.key },
                )
            }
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

    if (explainOption != null) {
        CareExplanationDialog(
            sheet = sheet,
            option = explainOption,
            onApply = onApplyCare,
            onRevert = onRevertCare,
            onAdbPair = onAdbPair,
            onAdbConnect = onAdbConnect,
            onDismiss = { explainKey = null },
        )
    }
}

/**
 * The auto-built Xiaomi card (T2): switch, value-list chips, range sliders,
 * sensor rows and spec actions. Everything comes from the MiOT spec; no model
 * is hardcoded here.
 */
@Composable
private fun XiaomiCard(
    state: XiaomiSheetState,
    onRefresh: () -> Unit,
    onTogglePower: (MiotControl, Boolean) -> Unit,
    onSet: (MiotControl, JsonElement) -> Unit,
    onAction: (MiotControl) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.md)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(modifier = Modifier.weight(1f)) {
                if (state.loading) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            color = PrimaryIndigo,
                            strokeWidth = 2.dp,
                        )
                        Spacer(modifier = Modifier.width(AppSpacing.sm))
                        Text(
                            "Leyendo el equipo…",
                            style = AppTypography.bodySmall,
                            color = TextSecondary,
                        )
                    }
                } else {
                    Text(
                        state.message.takeIf { !state.cloudOnly }.orEmpty()
                            .ifBlank { if (state.local) "En tu Wi-Fi" else " " },
                        style = AppTypography.bodySmall,
                        color = if (state.failed) StatusError else TextSecondary,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            TextButton(
                onClick = onRefresh,
                enabled = !state.loading && state.busyKey == null,
            ) {
                Text("Actualizar", style = AppTypography.bodySmall, color = PrimaryIndigo)
            }
        }

        if (state.cloudOnly) {
            Text(
                XiaomiDeviceController.CLOUD_ONLY,
                style = AppTypography.bodyLarge,
                color = TextPrimary,
            )
            Text(
                "Este equipo no respondió en tu Wi-Fi. El control por la nube llega más " +
                    "adelante; mientras tanto puedes seguir usándolo desde la app de Xiaomi.",
                style = AppTypography.bodySmall,
                color = TextSecondary,
            )
            return@Column
        }

        val device = state.device ?: return@Column
        val enabled = !state.loading && state.busyKey == null

        device.control(MiotControlKind.POWER)?.let { control ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(control.label, style = AppTypography.bodySmall, color = TextPrimary)
                    Text(
                        state.valueOf(control)?.text ?: "-",
                        style = AppTypography.bodySmall,
                        color = TextSecondary,
                    )
                }
                Switch(
                    checked = state.isOn(control),
                    onCheckedChange = { onTogglePower(control, it) },
                    enabled = enabled && control.writable,
                )
            }
        }

        device.control(MiotControlKind.MODE)?.let { control ->
            XiaomiControl(control, state, enabled, onSet)
        }
        device.control(MiotControlKind.FAN_LEVEL)?.let { control ->
            XiaomiControl(control, state, enabled, onSet)
        }
        device.control(MiotControlKind.BRIGHTNESS)?.let { control ->
            XiaomiControl(control, state, enabled, onSet)
        }
        device.control(MiotControlKind.TARGET_TEMPERATURE)?.let { control ->
            XiaomiControl(control, state, enabled, onSet)
        }
        device.control(MiotControlKind.COLOR_TEMPERATURE)?.let { control ->
            XiaomiControl(control, state, enabled, onSet)
        }

        val sensors = device.sensors.filter { state.values.containsKey(it.propertyKey) }
        if (sensors.isNotEmpty()) {
            Divider(color = SlateBorder)
            Text("Sensores", style = AppTypography.titleSmall, color = TextSecondary)
            sensors.forEach { control ->
                Row(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        control.label,
                        style = AppTypography.bodySmall,
                        color = TextPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        state.valueOf(control)?.text ?: "-",
                        style = AppTypography.bodySmall,
                        color = TextSecondary,
                    )
                }
            }
        }

        if (device.actions.isNotEmpty()) {
            Divider(color = SlateBorder)
            Text("Órdenes", style = AppTypography.titleSmall, color = TextSecondary)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
                items(device.actions, key = { "xiaomi-action-${it.slug}" }) { control ->
                    OutlinedButton(onClick = { onAction(control) }, enabled = enabled) {
                        Text(control.label, style = AppTypography.bodySmall)
                    }
                }
            }
        }

        if (device.extras.isNotEmpty()) {
            Text(
                "Extras del fabricante: " + device.extras.joinToString(", ") { it.slug },
                style = AppTypography.bodySmall,
                color = TextSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Chips for a value-list control, or a slider when the spec declares a range. */
@Composable
private fun XiaomiControl(
    control: MiotControl,
    state: XiaomiSheetState,
    enabled: Boolean,
    onSet: (MiotControl, JsonElement) -> Unit,
) {
    Text(control.label, style = AppTypography.titleSmall, color = TextSecondary)
    if (control.options.isNotEmpty()) {
        XiaomiOptions(control, state.selectedOption(control), enabled) { option ->
            onSet(control, JsonPrimitive(option.value))
        }
    } else if (control.range != null) {
        XiaomiRange(control, state.number(control), enabled) { value ->
            MiotValues.forRange(control, value)?.let { onSet(control, it) }
        }
    } else {
        Text(
            state.valueOf(control)?.text ?: "-",
            style = AppTypography.bodySmall,
            color = TextSecondary,
        )
    }
}

@Composable
private fun XiaomiOptions(
    control: MiotControl,
    selected: Long?,
    enabled: Boolean,
    onSelect: (MiotOption) -> Unit,
) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
        items(control.options, key = { "${control.key}-${it.value}" }) { option ->
            FilterChip(
                selected = selected == option.value,
                onClick = { onSelect(option) },
                enabled = enabled,
                label = { Text(option.label, style = AppTypography.bodySmall) },
            )
        }
    }
}

@Composable
private fun XiaomiRange(
    control: MiotControl,
    value: Double?,
    enabled: Boolean,
    onSet: (Double) -> Unit,
) {
    val range = control.range ?: return
    var pending by remember(control.propertyKey, value) {
        mutableFloatStateOf((value ?: range.min).toFloat())
    }
    val unit = MiotValues.unitValue(control)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            MiotValues.formatNumber(pending.toDouble()) + (unit?.let { " $it" } ?: ""),
            style = AppTypography.bodySmall,
            color = TextSecondary,
            modifier = Modifier.width(76.dp),
        )
        Slider(
            value = pending,
            onValueChange = { pending = it },
            valueRange = range.min.toFloat()..range.max.toFloat(),
            steps = range.sliderSteps(),
            enabled = enabled && control.writable,
            onValueChangeFinished = { onSet(pending.toDouble()) },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun CareSection(options: List<CareOption>, onOpen: (CareOption) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
        Text("Cuidar", style = AppTypography.titleSmall, color = TextSecondary)
        Text(
            "Opciones para esta TV; tú eliges. Cada una dice el riesgo y cómo deshacerla.",
            style = AppTypography.bodySmall,
            color = TextSecondary,
        )
        options.forEach { option ->
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpen(option) },
                shape = AppShapes.card,
                color = SlateBg,
            ) {
                Row(
                    modifier = Modifier.padding(AppSpacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(AppSpacing.xs),
                    ) {
                        Text(option.title, style = AppTypography.bodySmall, color = TextPrimary)
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(AppSpacing.xs),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RiskChip(option.risk)
                            ReversibleIcon(option.reversible)
                            NeedChip(option.need)
                        }
                    }
                    Icon(
                        Icons.Default.ChevronRight,
                        contentDescription = "Ver ${option.title}",
                        tint = TextSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun RiskChip(risk: CareRisk) {
    val color = when (risk) {
        CareRisk.LOW -> StatusConnected
        CareRisk.MEDIUM -> Color(0xFFD9A441)
        CareRisk.HIGH -> StatusError
    }
    Text(
        text = risk.label,
        style = AppTypography.bodySmall,
        color = color,
        modifier = Modifier
            .clip(AppShapes.button)
            .background(color.copy(alpha = 0.15f))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

@Composable
private fun ReversibleIcon(reversible: Boolean) {
    Icon(
        imageVector = if (reversible) Icons.Default.Undo else Icons.Default.Block,
        contentDescription = if (reversible) "Reversible" else "No reversible",
        tint = TextSecondary,
        modifier = Modifier.size(16.dp),
    )
}

@Composable
private fun NeedChip(need: CareNeed) {
    if (need == CareNeed.NONE) return
    Text(
        text = need.label,
        style = AppTypography.bodySmall,
        color = TextSecondary,
        modifier = Modifier
            .clip(AppShapes.button)
            .background(SlateBorder.copy(alpha = 0.5f))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

@Composable
private fun CareExplanationDialog(
    sheet: HomeSheetState,
    option: CareOption,
    onApply: (String) -> Unit,
    onRevert: (String) -> Unit,
    onAdbPair: (Int, String) -> Unit,
    onAdbConnect: (Int?) -> Unit,
    onDismiss: () -> Unit,
) {
    val applied = option.key in sheet.careApplied
    val busy = sheet.careBusyKey == option.key
    var pairingPort by remember(option.key) { mutableStateOf("") }
    var pairingCode by remember(option.key) { mutableStateOf("") }
    var connectPort by remember(option.key) { mutableStateOf("") }
    val validPairing = pairingPort.toIntOrNull()?.let { it in 1..65535 } == true &&
        pairingCode.length == 6
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(option.title, style = AppTypography.bodyLarge, color = TextPrimary) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RiskChip(option.risk)
                    ReversibleIcon(option.reversible)
                    NeedChip(option.need)
                }
                Text(
                    CareCatalog.explain(option),
                    style = AppTypography.bodySmall,
                    color = TextPrimary,
                )
                if (option.need == CareNeed.ADB_PAIRING) {
                    Divider(color = SlateBorder)
                    Text("Activar adb", style = AppTypography.titleSmall, color = TextSecondary)
                    Text(
                        "En la TV: Ajustes > Sistema > Acerca de > Compilación (7 toques) > " +
                            "Opciones de desarrollador > Depuración inalámbrica > Vincular " +
                            "con código. Copia el puerto y el código.",
                        style = AppTypography.bodySmall,
                        color = TextSecondary,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
                        OutlinedTextField(
                            value = pairingPort,
                            onValueChange = { pairingPort = it.filter(Char::isDigit).take(5) },
                            label = { Text("Puerto", style = AppTypography.bodySmall) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = pairingCode,
                            onValueChange = { pairingCode = it.filter(Char::isDigit).take(6) },
                            label = { Text("Código", style = AppTypography.bodySmall) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Button(
                        onClick = { onAdbPair(pairingPort.toIntOrNull() ?: 0, pairingCode) },
                        enabled = validPairing && !sheet.adbBusy,
                        shape = AppShapes.button,
                    ) {
                        Text(
                            if (sheet.adbBusy) "Vinculando…" else "Vincular adb",
                            style = AppTypography.bodySmall,
                        )
                    }
                    sheet.adbTarget?.let { target ->
                        Text(
                            "adb guardado en ${target.host}:${target.port}",
                            style = AppTypography.bodySmall,
                            color = TextSecondary,
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = connectPort,
                            onValueChange = { connectPort = it.filter(Char::isDigit).take(5) },
                            label = {
                                Text("Conexión (opcional)", style = AppTypography.bodySmall)
                            },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = { onAdbConnect(connectPort.toIntOrNull()) },
                            enabled = !sheet.adbBusy,
                        ) {
                            Text("Conectar", style = AppTypography.bodySmall, color = PrimaryIndigo)
                        }
                    }
                }
                if (sheet.helpStatus.isNotBlank()) {
                    Text(
                        sheet.helpStatus,
                        style = AppTypography.bodySmall,
                        color = if (sheet.helpFailed) StatusError else TextSecondary,
                    )
                }
            }
        },
        confirmButton = {
            if (applied) {
                TextButton(
                    onClick = { onRevert(option.key) },
                    enabled = !busy && sheet.careBusyKey == null,
                ) {
                    Text(if (busy) "Deshaciendo…" else "Deshacer", style = AppTypography.bodySmall)
                }
            } else {
                TextButton(
                    onClick = { onApply(option.key) },
                    enabled = !busy && sheet.careBusyKey == null,
                ) {
                    Text(if (busy) "Aplicando…" else "Aplicar", style = AppTypography.bodySmall)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cerrar", style = AppTypography.bodySmall)
            }
        },
    )
}

/** Fixed-height status slot: the connection pill plus the last command's text. */
@Composable
private fun HomeRemoteStatus(sheet: HomeSheetState) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
    ) {
        if (sheet.remote.inFlight > 0) {
            CircularProgressIndicator(
                modifier = Modifier.size(14.dp),
                color = PrimaryIndigo,
                strokeWidth = 2.dp,
            )
        }
        // C4: the owner always sees whether the remote is reaching the TV.
        LinkPill(sheet.remote.link)
        Text(
            text = sheet.remote.status.ifBlank { " " },
            style = AppTypography.bodySmall,
            color = if (sheet.remote.failed) StatusError else TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

/** "Conectado" / "Reconectando…" / "Sin conexión" with its status colour. */
@Composable
private fun LinkPill(link: RemoteLink) {
    val color = when (link) {
        RemoteLink.CONNECTED -> StatusConnected
        RemoteLink.RECONNECTING -> StatusWorking
        RemoteLink.OFFLINE -> TextSecondary
    }
    Row(
        modifier = Modifier
            .clip(AppShapes.button)
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = AppSpacing.sm, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.xs),
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(color),
        )
        Text(
            text = link.label,
            style = AppTypography.bodySmall,
            color = color,
            maxLines = 1,
        )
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
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(20.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (sheet.volumeText.isNotBlank()) {
                Text(
                    text = sheet.volumeText,
                    style = AppTypography.bodySmall,
                    color = TextSecondary,
                )
            }
        }
        val hasDirectionalPad = supported(LanAction.Up) || supported(LanAction.Down) ||
            supported(LanAction.Left) || supported(LanAction.Right) || supported(LanAction.Ok)
        val isSmartHomeDriver = sheet.driverId in setOf(
            ShellyProtocol.DRIVER_ID,
            WledProtocol.DRIVER_ID,
            HomeAssistantProtocol.DRIVER_ID,
        )

        if (!hasDirectionalPad && isSmartHomeDriver) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                if (supported(LanAction.PowerOn)) {
                    RemoteIcon(
                        Icons.Default.Power,
                        "Encender",
                        enabled = canPress(LanAction.PowerOn),
                    ) { press(LanAction.PowerOn) }
                }
                if (supported(LanAction.PowerOff)) {
                    RemoteIcon(
                        Icons.Default.PowerSettingsNew,
                        "Apagar",
                        enabled = canPress(LanAction.PowerOff),
                    ) { press(LanAction.PowerOff) }
                }
                if (supported(LanAction.VolumeDown())) {
                    RemoteIcon(
                        Icons.Default.BrightnessLow,
                        "Bajar brillo",
                        enabled = canPress(LanAction.VolumeDown()),
                    ) { press(LanAction.VolumeDown()) }
                }
                if (supported(LanAction.VolumeUp())) {
                    RemoteIcon(
                        Icons.Default.BrightnessHigh,
                        "Subir brillo",
                        enabled = canPress(LanAction.VolumeUp()),
                    ) { press(LanAction.VolumeUp()) }
                }
                if (supported(LanAction.Info)) {
                    RemoteIcon(
                        Icons.Default.Info,
                        "Estado",
                        enabled = canPress(LanAction.Info),
                    ) { press(LanAction.Info) }
                }
            }
            if (sheet.supportsLaunch) {
                var query by remember(sheet.device.device.id) { mutableStateOf("") }
                val label = if (sheet.driverId == HomeAssistantProtocol.DRIVER_ID) {
                    "Escena o entidad (ej: luz living)"
                } else {
                    "Preset WLED (1-250)"
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it.take(80) },
                        label = { Text(label, style = AppTypography.bodySmall) },
                        singleLine = true,
                        enabled = enabled && remote.inFlight == 0,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = {
                            val trimmed = query.trim()
                            if (trimmed.isNotEmpty()) press(LanAction.Launch(trimmed))
                        },
                        enabled = enabled && remote.inFlight == 0 && query.isNotBlank(),
                    ) {
                        Text(
                            "Ejecutar",
                            style = AppTypography.bodySmall,
                            color = PrimaryIndigo,
                        )
                    }
                }
            }
        } else {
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

            // C4: Search opens the TV's own search screen.
            if (supported(LanAction.TvSearch)) {
                BuildTvKeyRow(
                    enabled = canPress(LanAction.TvSearch),
                    onSearch = { press(LanAction.TvSearch) },
                )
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

            // C4: phone keyboard for the TV's text fields.
            if (supported(LanAction.SendText(""))) {
                PhoneKeyboard(
                    enabled = enabled && remote.inFlight == 0,
                    onSend = { text -> press(LanAction.SendText(text)) },
                )
            }

            if (sheet.supportsLaunch) {
                AppShortcuts(onRun = ::press, enabled = enabled && remote.inFlight == 0)
            }
        }
    }
}

/** The Search key row (C4), centred under the transport controls. */
@Composable
private fun BuildTvKeyRow(enabled: Boolean, onSearch: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
    ) {
        AssistChip(
            onClick = onSearch,
            enabled = enabled,
            label = { Text("Buscar", style = AppTypography.bodySmall) },
            leadingIcon = {
                Icon(
                    Icons.Default.Search,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            },
        )
    }
}

/**
 * The phone keyboard bridge (C4). Text typed here goes straight to the TV's
 * focused field; webOS needs the TV keyboard open, Android TV does not.
 */
@Composable
private fun PhoneKeyboard(enabled: Boolean, onSend: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    fun submit() {
        val trimmed = text.trim()
        if (trimmed.isNotEmpty()) {
            onSend(trimmed)
            text = ""
        }
    }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it.take(200) },
        enabled = enabled,
        label = { Text("Escribe en la TV", style = AppTypography.bodySmall) },
        placeholder = { Text("Texto para el campo de la TV", style = AppTypography.bodySmall) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { submit() }),
        trailingIcon = {
            IconButton(onClick = ::submit, enabled = enabled && text.isNotBlank()) {
                Icon(
                    Icons.AutoMirrored.Filled.Send,
                    contentDescription = "Enviar texto a la TV",
                    tint = if (enabled && text.isNotBlank()) PrimaryIndigo else TextSecondary,
                )
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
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
            IconButton(onClick = { onPress(LanAction.VolumeUp()) }, enabled = can(LanAction.VolumeUp())) {
                Icon(
                    Icons.Default.VolumeUp,
                    contentDescription = "Subir volumen",
                    tint = if (can(LanAction.VolumeUp())) TextPrimary else TextSecondary,
                )
            }
            IconButton(
                onClick = { onPress(LanAction.VolumeDown()) },
                enabled = can(LanAction.VolumeDown()),
            ) {
                Icon(
                    Icons.Default.VolumeDown,
                    contentDescription = "Bajar volumen",
                    tint = if (can(LanAction.VolumeDown())) TextPrimary else TextSecondary,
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
        ShellyProtocol.DRIVER_ID -> "Shelly Local"
        WledProtocol.DRIVER_ID -> "WLED Local"
        HomeAssistantProtocol.DRIVER_ID -> "Home Assistant"
        else -> driver
    }
    return if (untested) "$name (sin probar)" else name
}

private fun lanKindIcon(kind: LanKind) = when (kind) {
    LanKind.TV -> Icons.Default.Tv
    LanKind.PLAYER -> Icons.Default.Cast
    LanKind.SPEAKER -> Icons.Default.Speaker
    LanKind.LIGHT -> Icons.Default.Lightbulb
    LanKind.SWITCH -> Icons.Default.Power
    LanKind.HUB -> Icons.Default.Hub
    LanKind.ROUTER -> Icons.Default.Router
    LanKind.COMPUTER -> Icons.Default.Computer
    LanKind.XIAOMI -> Icons.Default.DevicesOther
    LanKind.OTHER -> Icons.Default.DevicesOther
}
