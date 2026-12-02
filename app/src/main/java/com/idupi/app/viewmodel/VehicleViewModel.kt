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
import com.idupi.app.data.vehicle.MaintenanceCategory
import com.idupi.app.data.vehicle.VehicleGarageProvider
import com.idupi.app.data.vehicle.VehicleGarageRepository
import com.idupi.app.data.vehicle.VehicleGarageState
import com.idupi.app.data.vehicle.VehicleProfile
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

    fun loadDeviceCatalogs(context: Context = IduPiApp.instance) {
        viewModelScope.launch(Dispatchers.IO) {
            _installedApps.value = repository.loadInstalledLaunchableApps()
            _bondedBluetoothNames.value = readBondedBluetoothNames(context.applicationContext)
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
