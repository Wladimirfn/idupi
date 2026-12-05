package com.idupi.app.ui.screens.vehicle

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.idupi.app.data.vehicle.IduCarBridgeRole
import com.idupi.app.data.vehicle.IduCarHomeStatus
import com.idupi.app.data.vehicle.IduCarLauncherManager
import com.idupi.app.data.vehicle.IduCarGlbProblem
import com.idupi.app.data.vehicle.IduCarModelImportResult
import com.idupi.app.data.vehicle.IduCarModelStore
import com.idupi.app.data.vehicle.IduCarWebAccountManager
import com.idupi.app.data.vehicle.nav.IduCarPlacesKeyStore
import com.idupi.app.data.vehicle.VehicleMaintenancePolicy
import com.idupi.app.data.vehicle.VehicleProfile
import com.idupi.app.data.vehicle.obd.ObdRepositoryProvider
import com.idupi.app.ui.iducar.IduCarActivity
import com.idupi.app.ui.iducar.IduCarWebAccountActivity
import com.idupi.app.ui.theme.AppShapes
import com.idupi.app.ui.theme.AppSpacing
import com.idupi.app.ui.theme.AppTypography
import com.idupi.app.ui.theme.PrimaryIndigo
import com.idupi.app.ui.theme.SlateBg
import com.idupi.app.ui.theme.SlateCard
import com.idupi.app.ui.theme.TextPrimary
import com.idupi.app.ui.theme.TextSecondary
import com.idupi.app.viewmodel.VehicleViewModel
import java.time.LocalDate
import kotlinx.coroutines.launch

/**
 * Thin coordinator for the "Vehículo" tab: wires [VehicleViewModel] state into
 * modular garage cards, maintenance timeline, IDUCar settings, and dialogs.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VehicleScreen(
    viewModel: VehicleViewModel,
    onMenuClick: () -> Unit,
) {
    val state by viewModel.state.collectAsState()
    val installedApps by viewModel.installedApps.collectAsState()
    val bondedBt by viewModel.bondedBluetoothNames.collectAsState()
    val obdBondedDevices by viewModel.obdBondedDevices.collectAsState()
    val launcherEnabled by viewModel.launcherEnabled.collectAsState()
    val bridgeServerStatus by viewModel.bridgeServerStatus.collectAsState()
    val discoveredHostIp by viewModel.discoveredHostIp.collectAsState()
    val bridgeFeedback by viewModel.bridgeFeedback.collectAsState()
    val bridgeBusy by viewModel.bridgeBusy.collectAsState()
    val context = LocalContext.current
    val obdRepository = remember(context) { ObdRepositoryProvider.get(context) }
    val obdState by obdRepository.state.collectAsState()
    val todayIso = remember { LocalDate.now().toString() }

    val coroutineScope = rememberCoroutineScope()
    val carModelFile = remember(context) { IduCarModelStore.file(context) }
    var carModelPresent by remember { mutableStateOf(carModelFile.isFile) }
    var carModelVersion by remember {
        mutableStateOf(if (carModelFile.isFile) carModelFile.lastModified() else 0L)
    }
    var carModelSize by remember { mutableStateOf(IduCarModelStore.sizeBytes(context)) }
    var carModelBusy by remember { mutableStateOf(false) }
    var carModelFeedback by remember { mutableStateOf<String?>(null) }
    var carModelAuthor by remember(state.iduCarConfig.carModelCreditAuthor) {
        mutableStateOf(state.iduCarConfig.carModelCreditAuthor)
    }
    var carModelLicense by remember(state.iduCarConfig.carModelCreditLicense) {
        mutableStateOf(state.iduCarConfig.carModelCreditLicense)
    }
    val carModelImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            coroutineScope.launch {
                carModelBusy = true
                val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    IduCarModelStore.import(context, uri)
                }
                carModelBusy = false
                when (result) {
                    is IduCarModelImportResult.Success -> {
                        carModelPresent = true
                        carModelVersion = carModelFile.lastModified()
                        carModelSize = carModelFile.length()
                        carModelFeedback =
                            "Modelo importado: ${result.triangles} triángulos."
                    }
                    is IduCarModelImportResult.Failure -> {
                        carModelFeedback = carModelProblemText(result.problem)
                    }
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        viewModel.loadDeviceCatalogs(context)
    }

    val activeVehicle = state.activeVehicle
    val activeRecords = remember(state.records, activeVehicle?.id) {
        activeVehicle?.let { state.recordsFor(it.id) }.orEmpty()
    }
    val reminders = remember(activeVehicle, activeRecords, todayIso) {
        activeVehicle?.let {
            VehicleMaintenancePolicy.computeReminders(it, activeRecords, todayIso)
        }.orEmpty()
    }
    val nextService = remember(activeVehicle, activeRecords, todayIso) {
        activeVehicle?.let {
            IduCarHomeStatus.nextServiceChip(it, activeRecords, todayIso)
        }
    }
    val lastTrip = state.lastTrip?.takeIf { it.vehicleId == activeVehicle?.id }

    var showVehicleDialog by remember { mutableStateOf(false) }
    var editingVehicle by remember { mutableStateOf<VehicleProfile?>(null) }
    var showOdometerDialog by remember { mutableStateOf(false) }
    var showMaintenanceDialog by remember { mutableStateOf(false) }
    var showQuickAppsDialog by remember { mutableStateOf(false) }

    val btConnectLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) viewModel.loadDeviceCatalogs(context)
    }

    val nearbyWifiLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { _ ->
        viewModel.refreshLocalIps()
    }

    // IDUCar GPS speed fallback / AUTO sunrise-sunset. Requested only here,
    // from the phone UI; the car screen never asks for location.
    var gpsSpeedPermissionGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    val gpsSpeedLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        gpsSpeedPermissionGranted =
            result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
    }
    var bluetoothConnectGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.BLUETOOTH_CONNECT,
                ) == PackageManager.PERMISSION_GRANTED,
        )
    }
    val bluetoothConnectLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        bluetoothConnectGranted = granted
        if (granted) viewModel.loadDeviceCatalogs(context)
    }

    var webAccountConnected by remember {
        mutableStateOf(IduCarWebAccountManager.isConnected())
    }
    val placesKeyStore = remember(context) { IduCarPlacesKeyStore(context) }
    var placesKeyConfigured by remember { mutableStateOf(false) }
    LaunchedEffect(placesKeyStore) {
        placesKeyConfigured = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            placesKeyStore.hasKey()
        }
    }
    val webAccountLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        webAccountConnected = IduCarWebAccountManager.isConnected()
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                gpsSpeedPermissionGranted =
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.ACCESS_FINE_LOCATION,
                    ) == PackageManager.PERMISSION_GRANTED
                webAccountConnected = IduCarWebAccountManager.isConnected()
                bluetoothConnectGranted =
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.BLUETOOTH_CONNECT,
                    ) == PackageManager.PERMISSION_GRANTED
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun requestNearbyWifiIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.NEARBY_WIFI_DEVICES) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            nearbyWifiLauncher.launch(Manifest.permission.NEARBY_WIFI_DEVICES)
        }
    }

    fun requestBluetoothConnectIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            btConnectLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
        }
    }

    fun launchIduCar(learnSteeringKey: Boolean = false) {
        val intent = Intent(context, IduCarActivity::class.java).apply {
            if (learnSteeringKey) {
                putExtra(IduCarActivity.EXTRA_LEARN_STEERING_KEY, true)
            }
        }
        context.startActivity(intent)
    }

    Scaffold(
        containerColor = SlateBg,
        topBar = {
            TopAppBar(
                title = {
                    Text("Vehículo", style = AppTypography.appBarTitle, color = TextPrimary)
                },
                navigationIcon = {
                    IconButton(onClick = onMenuClick) {
                        Icon(Icons.Default.Menu, contentDescription = "Menú", tint = TextPrimary)
                    }
                },
                actions = {
                    TextButton(onClick = { launchIduCar(learnSteeringKey = false) }) {
                        Icon(
                            Icons.Default.DirectionsCar,
                            contentDescription = null,
                            tint = PrimaryIndigo,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            "IDUCar",
                            style = AppTypography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                            color = PrimaryIndigo,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = SlateBg),
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(AppSpacing.md),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.md),
        ) {
            item(key = "car-summary") {
                CarSummaryCard(
                    vehicle = activeVehicle,
                    reminders = reminders,
                    nextService = nextService,
                    lastTrip = lastTrip,
                    onLaunch = { launchIduCar(learnSteeringKey = false) },
                )
            }

            item(key = "garage-section") {
                GarageSection(
                    vehicles = state.vehicles,
                    activeVehicle = activeVehicle,
                    onSelect = viewModel::selectVehicle,
                    onAdd = {
                        requestBluetoothConnectIfNeeded()
                        editingVehicle = null
                        showVehicleDialog = true
                    },
                    onEdit = { vehicle ->
                        requestBluetoothConnectIfNeeded()
                        editingVehicle = vehicle
                        showVehicleDialog = true
                    },
                    onUpdateOdometer = { showOdometerDialog = true },
                    onDelete = viewModel::deleteVehicle,
                )
            }

            if (activeVehicle != null) {
                item(key = "spec-sheet") {
                    VehicleSpecSheetCard(
                        vehicle = activeVehicle,
                        onSetSheet = { sheet -> viewModel.setSpecSheet(activeVehicle.id, sheet) },
                    )
                }
                item(key = "documents") {
                    VehicleDocumentsCard(
                        vehicle = activeVehicle,
                        onSetPermit = { permit -> viewModel.setPermit(activeVehicle.id, permit) },
                        onSetMarketValue = { value ->
                            viewModel.setMarketValue(activeVehicle.id, value)
                        },
                        onSetMaintenancePlan = { plan ->
                            viewModel.setMaintenancePlan(activeVehicle.id, plan)
                        },
                        onSetSheet = { sheet -> viewModel.setSpecSheet(activeVehicle.id, sheet) },
                        onUpdateOdometer = { km -> viewModel.updateOdometer(activeVehicle.id, km) },
                    )
                }
            }

            if (reminders.isNotEmpty()) {
                item(key = "maintenance-alerts") {
                    MaintenanceRemindersBanner(reminders = reminders)
                }
            }

            item(key = "maintenance-header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Historial y mantenciones",
                            style = AppTypography.titleMedium,
                            color = TextPrimary,
                        )
                        Text(
                            if (activeVehicle == null) {
                                "Añade un vehículo para llevar su bitácora."
                            } else {
                                "${activeRecords.size} registros guardados en tu teléfono"
                            },
                            style = AppTypography.bodySmall,
                            color = TextSecondary,
                        )
                    }
                    if (activeVehicle != null) {
                        Button(
                            onClick = { showMaintenanceDialog = true },
                            shape = AppShapes.button,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = PrimaryIndigo,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Registrar", style = AppTypography.bodySmall)
                        }
                    }
                }
            }

            if (activeVehicle != null && activeRecords.isEmpty()) {
                item(key = "maintenance-empty") {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = SlateCard),
                        shape = AppShapes.card,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(AppSpacing.md),
                            verticalArrangement = Arrangement.spacedBy(AppSpacing.xs),
                        ) {
                            Text(
                                "Sin mantenciones registradas todavía",
                                style = AppTypography.bodyLarge,
                                color = TextPrimary,
                            )
                            Text(
                                "Anota cambios de aceite, frenos, neumáticos o revisión técnica " +
                                    "con su próximo vencimiento y IDUCar te avisará por voz.",
                                style = AppTypography.bodySmall,
                                color = TextSecondary,
                            )
                        }
                    }
                }
            } else {
                items(activeRecords, key = { it.id }) { record ->
                    MaintenanceRecordCard(
                        record = record,
                        onDelete = { viewModel.deleteMaintenanceRecord(record.id) },
                    )
                }
            }

            item(key = "iducar-settings-header") {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)) {
                    Text(
                        "Ajustes de IDUCar",
                        style = AppTypography.titleMedium,
                        color = TextPrimary,
                    )
                    Text(
                        "Pantalla, voz, navegación, cuenta web y puente con el auto. " +
                            "Cada grupo se abre solo cuando lo necesitas.",
                        style = AppTypography.bodySmall,
                        color = TextSecondary,
                    )
                }
            }

            item(key = "iducar-config") {
                IduCarConfigCard(
                    config = state.iduCarConfig,
                    gpsSpeedPermissionGranted = gpsSpeedPermissionGranted,
                    onRequestGpsSpeedPermission = {
                        gpsSpeedLauncher.launch(
                            arrayOf(
                                Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION,
                            ),
                        )
                    },
                    onPickApps = { showQuickAppsDialog = true },
                    onLearnSteeringKey = { launchIduCar(learnSteeringKey = true) },
                    onClearSteeringKey = viewModel::clearSteeringKey,
                    onToggleAutoBluetooth = { enabled ->
                        if (enabled) requestBluetoothConnectIfNeeded()
                        viewModel.setAutoNotifyBluetooth(enabled)
                    },
                    onToggleSpeakHigh = viewModel::setSpeakHighAlerts,
                    onToggleDoubleTap = viewModel::setSteeringDoubleTap,
                    onToggleWaterDropSound = viewModel::setWaterDropSound,
                    webAccountConnected = webAccountConnected,
                    onConnectWebAccount = {
                        webAccountLauncher.launch(
                            Intent(context, IduCarWebAccountActivity::class.java),
                        )
                    },
                    onSignOutWebAccount = {
                        IduCarWebAccountManager.clearGoogleAndYouTubeCookies()
                        webAccountConnected = false
                    },
                    obdEnabled = state.iduCarConfig.obdEnabled,
                    obdDeviceAddress = state.iduCarConfig.obdDeviceAddress,
                    obdBondedDevices = obdBondedDevices,
                    obdBluetoothPermissionGranted = bluetoothConnectGranted,
                    obdState = obdState,
                    onToggleObd = viewModel::setObdEnabled,
                    onSelectObdDevice = viewModel::selectObdDevice,
                    onRequestBluetoothPermission = {
                        bluetoothConnectLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                    },
                    carModelPresent = carModelPresent,
                    carModelSizeBytes = carModelSize,
                    carModelVersion = carModelVersion,
                    carModelPath = if (carModelPresent) carModelFile.absolutePath else null,
                    carModelAuthor = carModelAuthor,
                    carModelLicense = carModelLicense,
                    carModelFeedback = carModelFeedback,
                    carModelBusy = carModelBusy,
                    onImportCarModel = {
                        carModelImportLauncher.launch(
                            arrayOf("model/gltf-binary", "application/octet-stream"),
                        )
                    },
                    onRemoveCarModel = {
                        coroutineScope.launch {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                IduCarModelStore.remove(context)
                            }
                            carModelPresent = false
                            carModelSize = 0
                            carModelVersion = 0
                            carModelFeedback = "Modelo quitado."
                        }
                    },
                    onCarModelCreditChange = { author, license ->
                        carModelAuthor = author
                        carModelLicense = license
                        viewModel.setCarModelCredits(author, license)
                    },
                    placesKeyConfigured = placesKeyConfigured,
                    onSavePlacesKey = { key ->
                        coroutineScope.launch {
                            val saved = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                placesKeyStore.save(key)
                            }
                            placesKeyConfigured = saved && placesKeyStore.hasKey()
                        }
                    },
                    onClearPlacesKey = {
                        coroutineScope.launch {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                placesKeyStore.clear()
                            }
                            placesKeyConfigured = false
                        }
                    },
                    carPaint = state.iduCarConfig.carPaint,
                    onCarPaintChange = viewModel::setCarPaint,
                    paletteChoice = state.iduCarConfig.paletteChoice,
                    onPaletteChoiceChange = viewModel::setPaletteChoice,
                )
            }

            item(key = "iducar-bridge-launcher") {
                VehicleBridgeCard(
                    config = state.iduCarConfig,
                    launcherEnabled = launcherEnabled,
                    serverStatus = bridgeServerStatus,
                    discoveredHostIp = discoveredHostIp,
                    bridgeFeedback = bridgeFeedback,
                    bridgeBusy = bridgeBusy,
                    onToggleLauncherMode = { enabled -> viewModel.setLauncherMode(context, enabled) },
                    onOpenHomeSettings = { IduCarLauncherManager.openHomeLauncherSettings(context) },
                    onSelectRole = { role ->
                        if (role != IduCarBridgeRole.STANDALONE) requestNearbyWifiIfNeeded()
                        viewModel.setBridgeRole(context, role)
                    },
                    onStartHostBridge = {
                        requestNearbyWifiIfNeeded()
                        viewModel.startHostBridge(context)
                    },
                    onStopHostBridge = { viewModel.stopHostBridge(context) },
                    onRotatePin = { viewModel.rotateBridgePin(context) },
                    onRefreshIps = viewModel::refreshLocalIps,
                    onDiscoverPhone = {
                        requestNearbyWifiIfNeeded()
                        viewModel.discoverPhoneHost(context)
                    },
                    onPairAndTestClient = viewModel::pairAndTestBridgeClient,
                    onTestPairedClient = viewModel::testPairedBridgeClient,
                )
            }

            item { Spacer(modifier = Modifier.height(24.dp)) }
        }
    }

    if (showVehicleDialog) {
        VehicleEditorDialog(
            initial = editingVehicle,
            bondedBluetoothNames = bondedBt,
            onDismiss = { showVehicleDialog = false },
            onSave = { name, brand, model, year, plate, km, headUnit, bt ->
                val existing = editingVehicle
                if (existing == null) {
                    viewModel.addVehicle(name, brand, model, year, plate, km, headUnit, bt)
                } else {
                    viewModel.updateVehicle(
                        existing.copy(
                            name = name,
                            brand = brand,
                            model = model,
                            year = year,
                            plate = plate.uppercase(),
                            odometerKm = km,
                            headUnitCode = headUnit,
                            bluetoothName = bt,
                        )
                    )
                }
                showVehicleDialog = false
            },
        )
    }

    if (showOdometerDialog && activeVehicle != null) {
        OdometerDialog(
            currentKm = activeVehicle.odometerKm,
            vehicleName = activeVehicle.displayTitle,
            onDismiss = { showOdometerDialog = false },
            onSave = { km ->
                viewModel.updateOdometer(activeVehicle.id, km)
                showOdometerDialog = false
            },
        )
    }

    if (showMaintenanceDialog && activeVehicle != null) {
        AddMaintenanceDialog(
            defaultOdometerKm = activeVehicle.odometerKm,
            todayIso = todayIso,
            onDismiss = { showMaintenanceDialog = false },
            onSave = { category, title, dateIso, km, cost, notes, nextKm, nextDate ->
                viewModel.addMaintenanceRecord(
                    vehicleId = activeVehicle.id,
                    category = category,
                    title = title,
                    dateIso = dateIso,
                    odometerKm = km,
                    costText = cost,
                    notes = notes,
                    nextDueKm = nextKm,
                    nextDueDateIso = nextDate,
                )
                showMaintenanceDialog = false
            },
        )
    }

    if (showQuickAppsDialog) {
        QuickAppsPickerDialog(
            installedApps = installedApps,
            selectedPackages = state.iduCarConfig.quickApps.map { it.packageName }.toSet(),
            onToggle = viewModel::toggleQuickApp,
            onDismiss = { showQuickAppsDialog = false },
        )
    }
}

private fun carModelProblemText(problem: IduCarGlbProblem): String = when (problem) {
    IduCarGlbProblem.NOT_GLB -> "El archivo no es un GLB válido."
    IduCarGlbProblem.UNSUPPORTED_VERSION -> "El GLB usa una versión no compatible."
    IduCarGlbProblem.TRUNCATED -> "El archivo está incompleto o dañado."
    IduCarGlbProblem.MALFORMED_JSON -> "El GLB no tiene datos válidos."
    IduCarGlbProblem.TOO_LARGE -> "El archivo supera los 15 MB."
    IduCarGlbProblem.TOO_MANY_TRIANGLES -> "El modelo tiene demasiados triángulos (máximo 150.000)."
}
