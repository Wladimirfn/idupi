package com.idupi.app.data.vehicle

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.util.AtomicFile
import android.util.Log
import com.idupi.app.IduPiApp
import com.idupi.app.data.vehicle.bridge.IduCarBridgeProtocol
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Local-first persistence for the owner's garage, maintenance history, and
 * IDUCar cockpit configuration. Stored atomically in app-private storage with
 * zero cloud relay; all disk and PackageManager work runs off the main thread.
 */
class VehicleGarageRepository(context: Context) {

    private val appContext = context.applicationContext
    private val file = AtomicFile(File(appContext.noBackupFilesDir, FILE_NAME))
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val _state = MutableStateFlow(VehicleGarageState())
    val state: StateFlow<VehicleGarageState> = _state.asStateFlow()

    @Volatile
    private var loaded = false

    init {
        ioScope.launch { ensureLoaded() }
    }

    /** Loads persisted state and default quick apps once on [Dispatchers.IO]. */
    suspend fun ensureLoaded(): VehicleGarageState = mutex.withLock {
        if (loaded) return@withLock _state.value
        withContext(Dispatchers.IO) {
            var current = readSync()
            if (current.iduCarConfig.quickApps.isEmpty()) {
                val installed = loadInstalledLaunchableApps().associateBy { it.packageName }
                val defaults = VehicleMaintenancePolicy.PREFERRED_QUICK_APP_PACKAGES
                    .mapNotNull { installed[it] }
                    .take(4)
                if (defaults.isNotEmpty()) {
                    current = current.copy(
                        iduCarConfig = current.iduCarConfig.copy(quickApps = defaults)
                    )
                    writeSync(current)
                }
            }
            _state.value = current
            loaded = true
            current
        }
    }

    suspend fun addVehicle(
        name: String,
        brand: String,
        model: String,
        year: Int?,
        plate: String,
        odometerKm: Int,
        headUnitCode: String,
        bluetoothName: String,
    ): VehicleProfile = mutate { current ->
        val created = VehicleProfile(
            id = "veh-" + UUID.randomUUID().toString().take(8),
            name = name.trim(),
            brand = brand.trim(),
            model = model.trim(),
            year = year,
            plate = plate.trim().uppercase(),
            odometerKm = odometerKm.coerceAtLeast(0),
            headUnitCode = headUnitCode.trim(),
            bluetoothName = bluetoothName.trim(),
            createdAtMillis = System.currentTimeMillis(),
        )
        val next = current.copy(
            vehicles = current.vehicles + created,
            activeVehicleId = created.id,
        )
        next to created
    }

    suspend fun updateVehicle(updated: VehicleProfile) = mutate { current ->
        val list = current.vehicles.map { if (it.id == updated.id) updated else it }
        current.copy(vehicles = list) to Unit
    }

    suspend fun updateOdometer(vehicleId: String, newOdometerKm: Int) = mutate { current ->
        val safeKm = newOdometerKm.coerceAtLeast(0)
        val list = current.vehicles.map {
            if (it.id == vehicleId) it.copy(odometerKm = safeKm) else it
        }
        current.copy(vehicles = list) to Unit
    }

    /**
     * R10e: replaces the vehicle's technical spec sheet. Values are trimmed,
     * blank rows are dropped, and a null or empty sheet clears it so the card
     * returns to its empty state.
     */
    suspend fun setSpecSheet(vehicleId: String, sheet: VehicleSpecSheet?) = mutate { current ->
        val clean = sheet?.normalized()?.takeUnless { it.isEmpty }
        val list = current.vehicles.map {
            if (it.id == vehicleId) it.copy(specs = clean) else it
        }
        current.copy(vehicles = list) to Unit
    }

    /**
     * R10f: replaces the vehicle's permiso de circulación. A null permit
     * clears the block so the card returns to its empty state.
     */
    suspend fun setPermit(vehicleId: String, permit: VehiclePermitInfo?) = mutate { current ->
        val list = current.vehicles.map {
            if (it.id == vehicleId) {
                it.copy(documents = it.documents.copy(permit = permit))
            } else {
                it
            }
        }
        current.copy(vehicles = list) to Unit
    }

    /** R10f: replaces or clears the referential used-market value. */
    suspend fun setMarketValue(vehicleId: String, value: VehicleMarketValue?) = mutate { current ->
        val list = current.vehicles.map {
            if (it.id == vehicleId) {
                it.copy(documents = it.documents.copy(marketValue = value))
            } else {
                it
            }
        }
        current.copy(vehicles = list) to Unit
    }

    /** R10f: replaces or clears the manufacturer maintenance schedule. */
    suspend fun setMaintenancePlan(vehicleId: String, plan: VehicleMaintenancePlan?) =
        mutate { current ->
            val list = current.vehicles.map {
                if (it.id == vehicleId) {
                    it.copy(documents = it.documents.copy(maintenancePlan = plan))
                } else {
                    it
                }
            }
            current.copy(vehicles = list) to Unit
        }

    /**
     * R10b: credits whole kilometres of the running drive to the active
     * vehicle. Called from GPS fixes; it writes only when a kilometre is
     * crossed, and a repeated call for the same distance adds nothing.
     */
    suspend fun checkpointDriveTrip(
        vehicleId: String,
        sessionId: String,
        cumulativeKm: Double,
    ) = mutate { current ->
        IduCarOdometerPolicy.checkpoint(current, vehicleId, sessionId, cumulativeKm) to Unit
    }

    /**
     * R10b: ends the drive session and records its summary. The projection
     * lifecycle calls this from `onDestroy`, where the host scope is already
     * going away, so the write runs on this repository's own IO scope.
     */
    fun settleDriveTripInBackground(
        vehicleId: String,
        sessionId: String,
        cumulativeKm: Double,
        durationMillis: Long,
    ) {
        ioScope.launch {
            mutate { current ->
                IduCarOdometerPolicy.settle(
                    state = current,
                    vehicleId = vehicleId,
                    sessionId = sessionId,
                    cumulativeKm = cumulativeKm,
                    durationMillis = durationMillis,
                    endedAtMillis = System.currentTimeMillis(),
                ) to Unit
            }
        }
    }

    suspend fun selectActiveVehicle(vehicleId: String) = mutate { current ->
        if (current.vehicles.none { it.id == vehicleId }) return@mutate current to Unit
        current.copy(activeVehicleId = vehicleId) to Unit
    }

    suspend fun deleteVehicle(vehicleId: String) = mutate { current ->
        val remaining = current.vehicles.filterNot { it.id == vehicleId }
        val remainingRecords = current.records.filterNot { it.vehicleId == vehicleId }
        val nextActive = when {
            current.activeVehicleId != vehicleId -> current.activeVehicleId
            else -> remaining.firstOrNull()?.id
        }
        current.copy(
            vehicles = remaining,
            activeVehicleId = nextActive,
            records = remainingRecords,
        ) to Unit
    }

    suspend fun addMaintenanceRecord(
        vehicleId: String,
        category: MaintenanceCategory,
        title: String,
        dateIso: String,
        odometerKm: Int?,
        costText: String,
        notes: String,
        nextDueKm: Int?,
        nextDueDateIso: String,
    ): MaintenanceRecord = mutate { current ->
        val record = MaintenanceRecord(
            id = "mnt-" + UUID.randomUUID().toString().take(8),
            vehicleId = vehicleId,
            category = category,
            title = title.trim().ifBlank { category.label },
            dateIso = dateIso.trim(),
            odometerKm = odometerKm?.takeIf { it > 0 },
            costText = costText.trim(),
            notes = notes.trim(),
            nextDueKm = nextDueKm?.takeIf { it > 0 },
            nextDueDateIso = nextDueDateIso.trim(),
            createdAtMillis = System.currentTimeMillis(),
        )
        // Automatically advance vehicle odometer if the logged service has a higher reading.
        val updatedVehicles = if (record.odometerKm != null) {
            current.vehicles.map { vehicle ->
                if (vehicle.id == vehicleId && record.odometerKm > vehicle.odometerKm) {
                    vehicle.copy(odometerKm = record.odometerKm)
                } else {
                    vehicle
                }
            }
        } else {
            current.vehicles
        }
        val next = current.copy(
            vehicles = updatedVehicles,
            records = current.records + record,
        )
        next to record
    }

    suspend fun deleteMaintenanceRecord(recordId: String) = mutate { current ->
        current.copy(records = current.records.filterNot { it.id == recordId }) to Unit
    }

    suspend fun updateIduCarConfig(transform: (IduCarConfig) -> IduCarConfig) = mutate { current ->
        current.copy(iduCarConfig = transform(current.iduCarConfig)) to Unit
    }

    suspend fun toggleQuickApp(app: CarQuickApp) = updateIduCarConfig { config ->
        val exists = config.quickApps.any { it.packageName == app.packageName }
        val next = if (exists) {
            config.quickApps.filterNot { it.packageName == app.packageName }
        } else {
            (config.quickApps + app).take(VehicleMaintenancePolicy.MAX_QUICK_APPS)
        }
        config.copy(quickApps = next)
    }

    suspend fun setSteeringKey(keyCode: Int, label: String) = updateIduCarConfig { config ->
        config.copy(
            steeringVoiceKeyCode = keyCode,
            steeringVoiceKeyLabel = label,
        )
    }

    suspend fun clearSteeringKey() = updateIduCarConfig { config ->
        config.copy(
            steeringVoiceKeyCode = null,
            steeringVoiceKeyLabel = null,
        )
    }

    /** Persists the AUTO/DAY/NIGHT cockpit preference for both phone and car. */
    suspend fun setThemeMode(mode: IduCarThemeMode) = updateIduCarConfig { config ->
        config.copy(themeMode = mode)
    }

    /** A3: persists which palette paints the cockpit; default follows IDUPI. */
    suspend fun setPaletteChoice(choice: IduCarPaletteChoice) = updateIduCarConfig { config ->
        config.copy(paletteChoice = choice)
    }

    /** Persists the owner's last Web surface choice (immersive or cockpit chrome). */
    suspend fun setImmersiveWeb(enabled: Boolean) = updateIduCarConfig { config ->
        config.copy(immersiveWeb = enabled)
    }

    /** Persisted once per drag end; the fraction is clamped to 0..1. */
    suspend fun setImmersiveBubblePosition(edge: IduCarBubbleEdge, yFraction: Float) =
        updateIduCarConfig { config ->
            config.copy(
                immersiveBubbleEdge = edge,
                immersiveBubbleYFraction = yFraction.coerceIn(0f, 1f),
            )
        }

    suspend fun setObdEnabled(enabled: Boolean) = updateIduCarConfig { config ->
        config.copy(obdEnabled = enabled)
    }

    /** R10d: the IDUCar water-drop sound switch; default ON. */
    suspend fun setWaterDropSoundEnabled(enabled: Boolean) = updateIduCarConfig { config ->
        config.copy(waterDropSoundEnabled = enabled)
    }

    /** Normalizes the MAC casing; blank clears the selection. */
    suspend fun setObdDeviceAddress(address: String?) = updateIduCarConfig { config ->
        config.copy(
            obdDeviceAddress = address
                ?.trim()
                ?.uppercase()
                ?.takeIf { it.isNotEmpty() },
        )
    }

    suspend fun setCarModelCredits(author: String, license: String) =
        updateIduCarConfig { config ->
            config.copy(
                carModelCreditAuthor = author.take(80),
                carModelCreditLicense = license.take(80),
            )
        }

    suspend fun setCarPaint(paint: IduCarPaint) =
        updateIduCarConfig { config -> config.copy(carPaint = paint) }

    /** Adds an owner site to the projected Apps hub, deduplicated by URL. */
    suspend fun addCustomWebApp(app: CarWebApp) = updateIduCarConfig { config ->
        val exists = config.customWebApps.any { it.url.equals(app.url, ignoreCase = true) }
        if (exists) {
            config
        } else {
            config.copy(
                customWebApps = (config.customWebApps + app)
                    .take(IduCarWebApps.MAX_CUSTOM_WEB_APPS),
            )
        }
    }

    suspend fun removeCustomWebApp(id: String) = updateIduCarConfig { config ->
        config.copy(customWebApps = config.customWebApps.filterNot { it.id == id })
    }

    suspend fun setLauncherModeEnabled(enabled: Boolean) = updateIduCarConfig { config ->
        config.copy(launcherModeEnabled = enabled)
    }

    suspend fun setBridgeRole(role: IduCarBridgeRole) = updateIduCarConfig { config ->
        if (role == config.bridgeRole) return@updateIduCarConfig config
        when (role) {
            IduCarBridgeRole.PHONE_HOST -> config.copy(
                bridgeRole = role,
                bridgePin = IduCarBridgeProtocol.generatePin(),
                bridgeToken = "",
            )
            IduCarBridgeRole.CAR_CLIENT -> config.copy(
                bridgeRole = role,
                bridgePin = "",
            )
            IduCarBridgeRole.STANDALONE -> config.copy(
                bridgeRole = role,
                bridgePin = "",
            )
        }
    }

    suspend fun rotateBridgePin(): String = mutate { current ->
        val freshPin = IduCarBridgeProtocol.generatePin()
        val next = current.copy(
            iduCarConfig = current.iduCarConfig.copy(
                bridgePin = freshPin,
                bridgeToken = "",
            )
        )
        next to freshPin
    }

    suspend fun saveHostPairedToken(token: String) = updateIduCarConfig { config ->
        // Pairing PIN is single-use: clear it once a 256-bit session token is issued.
        config.copy(bridgeToken = token, bridgePin = "")
    }

    suspend fun lockHostPairingPin() = updateIduCarConfig { config ->
        config.copy(bridgePin = "")
    }

    suspend fun setBridgeClientPaired(
        hostIp: String,
        token: String,
        port: Int = IduCarBridgeProtocol.DEFAULT_PORT,
    ) = updateIduCarConfig { config ->
        val safePort = port.takeIf { IduCarBridgeProtocol.isValidPort(it) }
            ?: IduCarBridgeProtocol.DEFAULT_PORT
        config.copy(
            bridgeHostIp = hostIp.trim(),
            bridgeToken = token.trim(),
            bridgePin = "",
            bridgePort = safePort,
        )
    }

    suspend fun clearBridgeClientToken() = updateIduCarConfig { config ->
        config.copy(bridgeToken = "")
    }

    /** Enumerates launchable apps on the device for the IDUCar quick-access picker & drawer. */
    fun loadInstalledLaunchableApps(): List<CarQuickApp> {
        val pm = appContext.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = runCatching {
            pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        }.getOrDefault(emptyList())
        return resolved
            .mapNotNull { info ->
                val activityInfo = info.activityInfo ?: return@mapNotNull null
                val pkg = activityInfo.packageName?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                if (pkg == appContext.packageName) return@mapNotNull null
                val label = runCatching { info.loadLabel(pm).toString().trim() }
                    .getOrNull()
                    ?.takeIf { it.isNotEmpty() }
                    ?: pkg
                val flags = activityInfo.applicationInfo?.flags ?: 0
                val isSystem = (flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
                CarQuickApp(packageName = pkg, label = label, isSystemApp = isSystem)
            }
            .distinctBy { it.packageName }
            .sortedWith(
                compareBy<CarQuickApp> { app ->
                    val idx = VehicleMaintenancePolicy.PREFERRED_QUICK_APP_PACKAGES.indexOf(app.packageName)
                    if (idx >= 0) idx else Int.MAX_VALUE
                }.thenBy { it.label.lowercase() }
            )
    }

    private suspend fun <T> mutate(block: (VehicleGarageState) -> Pair<VehicleGarageState, T>): T =
        mutex.withLock {
            withContext(Dispatchers.IO) {
                if (!loaded) {
                    _state.value = readSync()
                    loaded = true
                }
                val (next, result) = block(_state.value)
                if (next != _state.value) {
                    writeSync(next)
                    _state.value = next
                }
                result
            }
        }

    private fun readSync(): VehicleGarageState = try {
        val text = file.readFully().decodeToString()
        val decoded = json.decodeFromString(VehicleGarageState.serializer(), text)
        migrateThemeMode(decoded, text)
    } catch (_: FileNotFoundException) {
        VehicleGarageState()
    } catch (error: Exception) {
        Log.w(TAG, "failed to read vehicle garage: ${error.javaClass.simpleName}")
        VehicleGarageState()
    }

    /**
     * Pre-theme files stored only `iduCarConfig.nightMode`. The legacy flag is
     * read from the raw JSON so a missing field means AUTO instead of the
     * decoded default; new files carry `themeMode` and win.
     */
    private fun migrateThemeMode(state: VehicleGarageState, raw: String): VehicleGarageState {
        val configJson = runCatching {
            json.parseToJsonElement(raw).jsonObject["iduCarConfig"]?.jsonObject
        }.getOrNull() ?: return state
        val stored = if (configJson.containsKey("themeMode")) state.iduCarConfig.themeMode else null
        val legacyNightMode = runCatching {
            configJson["nightMode"]?.jsonPrimitive?.booleanOrNull
        }.getOrNull()
        return state.copy(
            iduCarConfig = state.iduCarConfig.copy(
                themeMode = migratedThemeMode(stored, legacyNightMode),
            ),
        )
    }

    private fun writeSync(value: VehicleGarageState) {
        val bytes = json.encodeToString(VehicleGarageState.serializer(), value).encodeToByteArray()
        val output = file.startWrite()
        try {
            output.write(bytes)
            output.fd.sync()
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            Log.w(TAG, "failed to save vehicle garage: ${error.javaClass.simpleName}")
        }
    }

    companion object {
        private const val TAG = "IdupiVehicle"
        private const val FILE_NAME = "vehicle-garage.json"
    }
}

object VehicleGarageProvider {
    @Volatile
    private var instance: VehicleGarageRepository? = null

    fun get(context: Context = IduPiApp.instance): VehicleGarageRepository {
        instance?.let { return it }
        synchronized(this) {
            instance?.let { return it }
            return VehicleGarageRepository(context).also { instance = it }
        }
    }

    fun getOrNull(): VehicleGarageRepository? = try {
        get(IduPiApp.instance)
    } catch (_: Throwable) {
        null
    }
}
