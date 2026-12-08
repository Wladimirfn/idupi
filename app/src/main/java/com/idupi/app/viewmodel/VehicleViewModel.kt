package com.idupi.app.viewmodel

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.idupi.app.IduPiApp
import com.idupi.app.data.vehicle.CarQuickApp
import com.idupi.app.data.vehicle.IduCarBridgeRole
import com.idupi.app.data.vehicle.IduCarLauncherManager
import com.idupi.app.data.vehicle.IduCarPaint
import com.idupi.app.data.vehicle.IduCarPaletteChoice
import com.idupi.app.data.vehicle.MaintenanceCategory
import com.idupi.app.data.vehicle.VehicleGarageProvider
import com.idupi.app.data.vehicle.VehicleGarageRepository
import com.idupi.app.data.vehicle.VehicleGarageState
import com.idupi.app.data.vehicle.VehicleMaintenancePlan
import com.idupi.app.data.vehicle.VehicleMarketValue
import com.idupi.app.data.vehicle.VehiclePermitInfo
import com.idupi.app.data.vehicle.VehicleProfile
import com.idupi.app.data.vehicle.VehicleSpecSheet
import com.idupi.app.data.vehicle.bridge.BridgeCallResult
import com.idupi.app.data.vehicle.obd.ObdBondedDevice
import com.idupi.app.data.vehicle.bridge.IduCarBridgeClient
import com.idupi.app.data.vehicle.bridge.IduCarBridgeProtocol
import com.idupi.app.data.vehicle.bridge.IduCarBridgeServer
import com.idupi.app.data.vehicle.bridge.IduCarBridgeServerStatus
import com.idupi.app.data.vehicle.bridge.IduCarBridgeService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * ViewModel for the "Vehículo" tab: manages the multi-vehicle garage,
 * maintenance history, installed quick-launch apps, and IDUCar preferences.
 */
class VehicleViewModel(
    private val repository: VehicleGarageRepository = VehicleGarageProvider.get(),
) : ViewModel() {

    val state: StateFlow<VehicleGarageState> = repository.state

    private val _installedApps = MutableStateFlow<List<CarQuickApp>>(emptyList())
    val installedApps: StateFlow<List<CarQuickApp>> = _installedApps.asStateFlow()

    private val _bondedBluetoothNames = MutableStateFlow<List<String>>(emptyList())
    val bondedBluetoothNames: StateFlow<List<String>> = _bondedBluetoothNames.asStateFlow()

    private val _obdBondedDevices = MutableStateFlow<List<ObdBondedDevice>>(emptyList())
    val obdBondedDevices: StateFlow<List<ObdBondedDevice>> = _obdBondedDevices.asStateFlow()

    private val _launcherEnabled = MutableStateFlow(false)
    val launcherEnabled: StateFlow<Boolean> = _launcherEnabled.asStateFlow()

    val bridgeServerStatus: StateFlow<IduCarBridgeServerStatus> = IduCarBridgeServer.status

    private val _bridgeFeedback = MutableStateFlow<String?>(null)
    val bridgeFeedback: StateFlow<String?> = _bridgeFeedback.asStateFlow()

    private val _bridgeBusy = MutableStateFlow(false)
    val bridgeBusy: StateFlow<Boolean> = _bridgeBusy.asStateFlow()

    /** Candidate IPv4 discovered via mDNS awaiting explicit owner confirmation before pairing. */
    private val _discoveredHostIp = MutableStateFlow<String?>(null)
    val discoveredHostIp: StateFlow<String?> = _discoveredHostIp.asStateFlow()

    fun loadDeviceCatalogs(context: Context = IduPiApp.instance) {
        viewModelScope.launch(Dispatchers.IO) {
            val appCtx = context.applicationContext
            _installedApps.value = repository.loadInstalledLaunchableApps()
            _bondedBluetoothNames.value = readBondedBluetoothNames(appCtx)
            _obdBondedDevices.value = readBondedObdDevices(appCtx)
            _launcherEnabled.value = IduCarLauncherManager.isLauncherEnabled(appCtx)
            IduCarBridgeServer.refreshLocalIps()
        }
    }

    fun addVehicle(
        name: String,
        brand: String,
        model: String,
        year: Int?,
        plate: String,
        odometerKm: Int,
        headUnitCode: String,
        bluetoothName: String,
    ) {
        viewModelScope.launch {
            repository.addVehicle(
                name = name,
                brand = brand,
                model = model,
                year = year,
                plate = plate,
                odometerKm = odometerKm,
                headUnitCode = headUnitCode,
                bluetoothName = bluetoothName,
            )
        }
    }

    fun updateVehicle(vehicle: VehicleProfile) {
        viewModelScope.launch { repository.updateVehicle(vehicle) }
    }

    fun updateOdometer(vehicleId: String, newKm: Int) {
        viewModelScope.launch { repository.updateOdometer(vehicleId, newKm) }
    }

    /** R10e: stores or clears the active vehicle's technical spec sheet. */
    fun setSpecSheet(vehicleId: String, sheet: VehicleSpecSheet?) {
        viewModelScope.launch { repository.setSpecSheet(vehicleId, sheet) }
    }

    /** R10f: stores or clears the permiso de circulación block. */
    fun setPermit(vehicleId: String, permit: VehiclePermitInfo?) {
        viewModelScope.launch { repository.setPermit(vehicleId, permit) }
    }

    /** R10f: stores or clears the referential used-market value. */
    fun setMarketValue(vehicleId: String, value: VehicleMarketValue?) {
        viewModelScope.launch { repository.setMarketValue(vehicleId, value) }
    }

    /** R10f: stores or clears the manufacturer maintenance schedule. */
    fun setMaintenancePlan(vehicleId: String, plan: VehicleMaintenancePlan?) {
        viewModelScope.launch { repository.setMaintenancePlan(vehicleId, plan) }
    }

    fun selectVehicle(vehicleId: String) {
        viewModelScope.launch { repository.selectActiveVehicle(vehicleId) }
    }

    fun deleteVehicle(vehicleId: String) {
        viewModelScope.launch { repository.deleteVehicle(vehicleId) }
    }

    fun addMaintenanceRecord(
        vehicleId: String,
        category: MaintenanceCategory,
        title: String,
        dateIso: String,
        odometerKm: Int?,
        costText: String,
        notes: String,
        nextDueKm: Int?,
        nextDueDateIso: String,
    ) {
        viewModelScope.launch {
            repository.addMaintenanceRecord(
                vehicleId = vehicleId,
                category = category,
                title = title,
                dateIso = dateIso,
                odometerKm = odometerKm,
                costText = costText,
                notes = notes,
                nextDueKm = nextDueKm,
                nextDueDateIso = nextDueDateIso,
            )
        }
    }

    fun deleteMaintenanceRecord(recordId: String) {
        viewModelScope.launch { repository.deleteMaintenanceRecord(recordId) }
    }

    fun toggleQuickApp(app: CarQuickApp) {
        viewModelScope.launch { repository.toggleQuickApp(app) }
    }

    fun clearSteeringKey() {
        viewModelScope.launch { repository.clearSteeringKey() }
    }

    fun setAutoNotifyBluetooth(enabled: Boolean) {
        viewModelScope.launch {
            repository.updateIduCarConfig { it.copy(autoNotifyOnCarBluetooth = enabled) }
        }
    }

    fun setSpeakHighAlerts(enabled: Boolean) {
        viewModelScope.launch {
            repository.updateIduCarConfig { it.copy(speakHighAlertsAutomatically = enabled) }
        }
    }

    fun setSteeringDoubleTap(enabled: Boolean) {
        viewModelScope.launch {
            repository.updateIduCarConfig { it.copy(enableSteeringDoubleTap = enabled) }
        }
    }

    /** R10d: the IDUCar alert chime switch. */
    fun setWaterDropSound(enabled: Boolean) {
        viewModelScope.launch { repository.setWaterDropSoundEnabled(enabled) }
    }

    fun setObdEnabled(enabled: Boolean) {
        viewModelScope.launch { repository.setObdEnabled(enabled) }
    }

    fun selectObdDevice(address: String) {
        viewModelScope.launch { repository.setObdDeviceAddress(address) }
    }

    fun setCarModelCredits(author: String, license: String) {
        viewModelScope.launch { repository.setCarModelCredits(author, license) }
    }

    fun setCarPaint(paint: IduCarPaint) {
        viewModelScope.launch { repository.setCarPaint(paint) }
    }

    /** A3: which palette paints the IDUCar cockpit (IDUPI's or a preset). */
    fun setPaletteChoice(choice: IduCarPaletteChoice) {
        viewModelScope.launch { repository.setPaletteChoice(choice) }
    }

    fun setLauncherMode(context: Context, enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val appCtx = context.applicationContext
            val ok = IduCarLauncherManager.setLauncherEnabled(appCtx, enabled)
            val actual = IduCarLauncherManager.isLauncherEnabled(appCtx)
            _launcherEnabled.value = actual
            if (ok) repository.setLauncherModeEnabled(actual)
        }
    }

    fun setBridgeRole(context: Context, role: IduCarBridgeRole) {
        viewModelScope.launch(Dispatchers.IO) {
            if (role != IduCarBridgeRole.PHONE_HOST) {
                IduCarBridgeService.stop(context.applicationContext)
            }
            repository.setBridgeRole(role)
            _discoveredHostIp.value = null
            _bridgeFeedback.value = null
        }
    }

    fun startHostBridge(context: Context) {
        viewModelScope.launch(Dispatchers.IO) {
            val cfg = repository.ensureLoaded().iduCarConfig
            if (cfg.bridgeRole != IduCarBridgeRole.PHONE_HOST) return@launch
            if (!IduCarBridgeProtocol.isValidPinFormat(cfg.bridgePin) &&
                !IduCarBridgeProtocol.isValidSessionToken(cfg.bridgeToken)
            ) {
                repository.rotateBridgePin()
            }
            IduCarBridgeService.start(context.applicationContext)
        }
    }

    fun stopHostBridge(context: Context) {
        IduCarBridgeService.stop(context.applicationContext)
    }

    fun rotateBridgePin(context: Context) {
        viewModelScope.launch(Dispatchers.IO) {
            val freshPin = repository.rotateBridgePin()
            IduCarBridgeServer.updateCredentials(pin = freshPin, token = "")
            if (IduCarBridgeServer.status.value.running) {
                IduCarBridgeService.start(context.applicationContext)
            }
        }
    }

    fun refreshLocalIps() {
        viewModelScope.launch(Dispatchers.IO) {
            IduCarBridgeServer.refreshLocalIps()
        }
    }

    /** M3: discovers a candidate local phone via mDNS without auto-saving or sending credentials. */
    fun discoverPhoneHost(context: Context) {
        if (_bridgeBusy.value) return
        viewModelScope.launch(Dispatchers.IO) {
            _bridgeBusy.value = true
            _bridgeFeedback.value = "Buscando teléfono en red local…"
            try {
                val found = IduCarBridgeClient.discoverPhoneHost(context.applicationContext)
                if (found != null) {
                    _discoveredHostIp.value = found.hostIp
                    _bridgeFeedback.value = "Detectado ${found.hostIp}:${found.port}. Verifica que sea tu teléfono, ingresa el PIN y pulsa Emparejar."
                } else {
                    _bridgeFeedback.value = "No se encontró el teléfono por mDNS. Ingresa la IP manual del Hotspot/Wi-Fi."
                }
            } finally {
                _bridgeBusy.value = false
            }
        }
    }

    /** Executes one-time challenge-response HMAC pairing and stores the resulting 256-bit token. */
    fun pairAndTestBridgeClient(hostIp: String, pin: String) {
        if (_bridgeBusy.value) return
        viewModelScope.launch(Dispatchers.IO) {
            _bridgeBusy.value = true
            try {
                val port = repository.state.value.iduCarConfig.bridgePort
                    .takeIf { IduCarBridgeProtocol.isValidPort(it) }
                    ?: IduCarBridgeProtocol.DEFAULT_PORT
                when (val res = IduCarBridgeClient.pair(hostIp, port, pin)) {
                    is BridgeCallResult.Ok -> {
                        val paired = res.data
                        if (IduCarBridgeProtocol.isValidSessionToken(paired.token)) {
                            repository.setBridgeClientPaired(hostIp, paired.token, port)
                            _discoveredHostIp.value = null
                            _bridgeFeedback.value = "Conectado y emparejado con ${paired.deviceName} · v${paired.appVersion}"
                        } else {
                            _bridgeFeedback.value = "No se pudo derivar el token seguro de sesión."
                        }
                    }
                    is BridgeCallResult.Error -> {
                        _bridgeFeedback.value = res.message
                    }
                }
            } finally {
                _bridgeBusy.value = false
            }
        }
    }

    fun testPairedBridgeClient() {
        if (_bridgeBusy.value) return
        viewModelScope.launch(Dispatchers.IO) {
            _bridgeBusy.value = true
            try {
                val cfg = repository.state.value.iduCarConfig
                val port = cfg.bridgePort.takeIf { IduCarBridgeProtocol.isValidPort(it) }
                    ?: IduCarBridgeProtocol.DEFAULT_PORT
                when (val res = IduCarBridgeClient.ping(cfg.bridgeHostIp, port, cfg.bridgeToken)) {
                    is BridgeCallResult.Ok -> {
                        val ping = res.data
                        _bridgeFeedback.value = "Conectado a ${ping.deviceName} · v${ping.appVersion} · ${ping.openAlertsCount} alertas"
                    }
                    is BridgeCallResult.Error -> {
                        _bridgeFeedback.value = res.message
                    }
                }
            } finally {
                _bridgeBusy.value = false
            }
        }
    }

    private fun readBondedObdDevices(context: Context): List<ObdBondedDevice> {
        val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) return emptyList()
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            ?: return emptyList()
        return runCatching {
            manager.adapter?.bondedDevices
                ?.map { device ->
                    ObdBondedDevice(
                        name = device.name?.trim().takeUnless { it.isNullOrEmpty() }
                            ?: device.address,
                        address = device.address,
                    )
                }
                ?.sortedBy { it.name.lowercase() }
                .orEmpty()
        }.getOrDefault(emptyList())
    }

    private fun readBondedBluetoothNames(context: Context): List<String> {
        val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) return emptyList()
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            ?: return emptyList()
        return runCatching {
            manager.adapter?.bondedDevices
                ?.mapNotNull { it.name?.trim()?.takeIf { n -> n.isNotEmpty() } }
                ?.distinct()
                ?.sorted()
                .orEmpty()
        }.getOrDefault(emptyList())
    }
}
