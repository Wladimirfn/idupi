package com.idupi.app.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.idupi.app.IduPiApp
import com.idupi.app.data.lan.HomeDevice
import com.idupi.app.data.lan.HomeGroup
import com.idupi.app.data.lan.LanAction
import com.idupi.app.data.lan.LanDriverResult
import com.idupi.app.data.lan.LanHome
import com.idupi.app.data.lan.LanPending
import com.idupi.app.data.lan.LanRepository
import com.idupi.app.data.lan.LanKind
import com.idupi.app.data.lan.canRepeat
import com.idupi.app.data.lan.care.AdbTarget
import com.idupi.app.data.lan.care.CareOption
import com.idupi.app.data.lan.care.CareResult
import com.idupi.app.data.lan.wireName
import com.idupi.app.data.xiaomi.home.XiaomiHomeRepository
import com.idupi.app.data.xiaomi.home.XiaomiLanIds
import com.idupi.app.data.xiaomi.miio.MiotControl
import com.idupi.app.data.xiaomi.miio.MiotControlKind
import com.idupi.app.data.xiaomi.miio.MiotDevice
import com.idupi.app.data.xiaomi.miio.MiotValues
import com.idupi.app.data.xiaomi.miio.XiaomiDeviceController
import com.idupi.app.data.xiaomi.miio.XiaomiState
import com.idupi.app.data.xiaomi.store.XiaomiStoredDevice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/** One section of the Hogar list. */
data class HomeUiState(
    val groups: List<HomeGroup> = emptyList(),
    val rooms: List<String> = emptyList(),
    val scanning: Boolean = false,
    val message: String? = null,
    /** Xiaomi rows whose local hello failed; the row says "Solo por la nube". */
    val xiaomiCloudOnly: Set<String> = emptySet(),
    /** Found devices whose driver still needs the owner to tap Vincular (C1). */
    val pending: List<HomeDevice> = emptyList(),
)

/** One read value: what the UI shows and the raw JSON the device sent. */
data class XiaomiControlValue(val text: String, val raw: JsonElement?)

/**
 * Hogar's Xiaomi card (T2): the controls the spec produced, the sensor values
 * and one message slot. Nothing here is hardcoded per model.
 */
data class XiaomiSheetState(
    val did: String,
    val model: String,
    val modelName: String,
    val loading: Boolean = false,
    val local: Boolean = false,
    val cloudOnly: Boolean = false,
    val message: String = "",
    val failed: Boolean = false,
    val device: MiotDevice? = null,
    val values: Map<String, XiaomiControlValue> = emptyMap(),
    val busyKey: String? = null,
) {
    fun valueOf(control: MiotControl): XiaomiControlValue? = values[control.propertyKey]

    fun isOn(control: MiotControl): Boolean =
        (valueOf(control)?.raw as? JsonPrimitive)?.booleanOrNull == true

    fun number(control: MiotControl): Double? =
        (valueOf(control)?.raw as? JsonPrimitive)?.let { it.doubleOrNull }

    fun selectedOption(control: MiotControl): Long? =
        (valueOf(control)?.raw as? JsonPrimitive)?.let { raw ->
            control.options.firstOrNull { it.value.toDouble() == raw.doubleOrNull }?.value
        }
}

/** The remote pill (C4): whether the last command reached the TV. */
enum class RemoteLink(val label: String) {
    CONNECTED("Conectado"),
    RECONNECTING("Reconectando…"),
    OFFLINE("Sin conexión"),
}

/**
 * Per-device remote state (home-control T2). Kept in the ViewModel so a tap
 * never resets the sheet and the list does not recompose.
 *
 * One command in flight per device, except volume up/down which the owner may
 * repeat; [inFlight] counts outstanding commands so a repeat cannot unlock the
 * other buttons early.
 *
 * C4 adds [link]: the first successful command shows "Conectado"; a command in
 * flight over a live link shows "Reconectando…"; a failure shows "Sin conexión"
 * until the next command succeeds.
 */
data class HomeRemoteState(
    val inFlight: Int = 0,
    val status: String = "",
    val failed: Boolean = false,
    val link: RemoteLink = RemoteLink.OFFLINE,
) {
    /** Null means the tap is debounced; otherwise the state with one more in flight. */
    fun start(action: LanAction): HomeRemoteState? {
        if (inFlight > 0 && !action.canRepeat()) return null
        return copy(
            inFlight = inFlight + 1,
            link = if (link == RemoteLink.CONNECTED) RemoteLink.RECONNECTING else link,
        )
    }

    fun finish(ok: Boolean, text: String): HomeRemoteState = copy(
        inFlight = (inFlight - 1).coerceAtLeast(0),
        status = text,
        failed = !ok,
        link = if (ok) RemoteLink.CONNECTED else RemoteLink.OFFLINE,
    )
}

/** Everything the device sheet renders, hoisted per selected device. */
data class HomeSheetState(
    val device: HomeDevice,
    val room: String?,
    val nickname: String?,
    val driverId: String?,
    val driverUntested: Boolean,
    val requiresPairing: Boolean,
    val supported: Set<String>,
    val supportsLaunch: Boolean,
    val rooms: List<String> = emptyList(),
    val careOptions: List<CareOption> = emptyList(),
    val careApplied: Set<String> = emptySet(),
    val careBusyKey: String? = null,
    val adbTarget: AdbTarget? = null,
    val adbBusy: Boolean = false,
    val helpStatus: String = "",
    val helpFailed: Boolean = false,
    val volumeText: String = "",
    val remote: HomeRemoteState = HomeRemoteState(),
    val pairing: Boolean = false,
    val pinRequired: Boolean = false,
    val pinSubmitting: Boolean = false,
    /** Set when this row is an imported Xiaomi Wi-Fi device (T2). */
    val xiaomi: XiaomiSheetState? = null,
)

/**
 * Hogar (home-control T2): room/nickname editing, pairing, and the remote.
 * Commands run in [viewModelScope], so sheet recomposition never cancels them.
 */
class HomeViewModel(
    private val repository: () -> LanRepository = { LanRepository.get(IduPiApp.instance) },
    private val xiaomiHome: () -> XiaomiHomeRepository = {
        XiaomiHomeRepository.get(IduPiApp.instance)
    },
) : ViewModel() {

    private val _ui = MutableStateFlow(HomeUiState())
    val ui: StateFlow<HomeUiState> = _ui.asStateFlow()

    private val _sheet = MutableStateFlow<HomeSheetState?>(null)
    val sheet: StateFlow<HomeSheetState?> = _sheet.asStateFlow()

    fun refresh() {
        viewModelScope.launch { refreshNow() }
    }

    fun scan() {
        if (_ui.value.scanning) return
        _ui.update { it.copy(scanning = true, message = null) }
        viewModelScope.launch {
            try {
                val devices = repository().scan()
                refreshNow()
                _ui.update {
                    it.copy(
                        scanning = false,
                        message = if (devices.isEmpty()) {
                            "No encontré dispositivos. Revisa que estén en la misma Wi-Fi."
                        } else {
                            null
                        },
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "home scan failed: ${error.javaClass.simpleName}")
                _ui.update {
                    it.copy(scanning = false, message = "No pude buscar dispositivos.")
                }
            }
        }
    }

    fun open(deviceId: String) {
        viewModelScope.launch {
            val repository = repository()
            val device = withContext(Dispatchers.IO) {
                repository.homeDevices().firstOrNull { it.device.id == deviceId }
            } ?: return@launch
            if (device.device.kind == LanKind.XIAOMI) {
                openXiaomi(device)
                return@launch
            }
            val driver = repository.driverFor(device.device)
            val sheet = HomeSheetState(
                device = device,
                room = device.room,
                nickname = device.nickname,
                driverId = driver?.id,
                driverUntested = driver?.untestedLive == true,
                requiresPairing = driver?.requiresPairing ?: false,
                supported = driver?.actions?.map { it.wireName() }?.toSet().orEmpty(),
                supportsLaunch = driver?.supports(LanAction.Launch("")) == true,
                rooms = withContext(Dispatchers.IO) { repository.homeRooms() },
                careOptions = repository.care().options(device.device),
                careApplied = repository.care().appliedKeys(device.device),
                adbTarget = repository.care().adbTarget(device.device),
            )
            _sheet.value = sheet
            refreshVolume(sheet)
        }
    }

    fun close() {
        _sheet.value = null
    }

    fun pair() {
        val sheet = _sheet.value ?: return
        if (sheet.pairing) return
        _sheet.value = sheet.copy(pairing = true, remote = sheet.remote.copy(failed = false))
        viewModelScope.launch {
            val result = try {
                repository().pair(sheet.device.device)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "home pair failed: ${error.javaClass.simpleName}")
                LanDriverResult(false, "No pude vincular el dispositivo.")
            }
            val current = _sheet.value ?: return@launch
            _sheet.value = current.copy(
                pairing = false,
                pinRequired = result.needsPin,
                remote = current.remote.copy(status = result.text, failed = !result.ok),
            )
            if (result.ok) refreshNow()
        }
    }

    fun submitPin(pin: String) {
        val sheet = _sheet.value ?: return
        if (sheet.pinSubmitting || pin.length < 4) return
        _sheet.value = sheet.copy(pinSubmitting = true)
        viewModelScope.launch {
            val result = try {
                repository().pair(sheet.device.device, pin)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "home pin failed: ${error.javaClass.simpleName}")
                LanDriverResult(false, "No pude enviar el PIN.")
            }
            val current = _sheet.value ?: return@launch
            _sheet.value = current.copy(
                pinSubmitting = false,
                pinRequired = false,
                remote = current.remote.copy(status = result.text, failed = !result.ok),
            )
            if (result.ok) refreshNow()
        }
    }

    fun run(action: LanAction) {
        val sheet = _sheet.value ?: return
        if (action.wireName() !in sheet.supported) return
        val started = sheet.remote.start(action) ?: return
        _sheet.value = sheet.copy(remote = started)
        viewModelScope.launch {
            val result = try {
                repository().execute(sheet.device.device, action)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "home action failed: ${error.javaClass.simpleName}")
                LanDriverResult(false, "No pude controlar el dispositivo.")
            }
            val current = _sheet.value ?: return@launch
            if (current.device.device.id != sheet.device.device.id) return@launch
            val volume = if (result.ok) volumeLine(result.text) else null
            _sheet.value = current.copy(
                remote = current.remote.finish(result.ok, result.text),
                volumeText = volume ?: current.volumeText,
            )
        }
    }

    // --- Xiaomi (T2) --------------------------------------------------------

    private suspend fun openXiaomi(device: HomeDevice) {
        val stored = withContext(Dispatchers.IO) {
            xiaomiHome().storedFor(device.device.id)
        } ?: return
        val repository = repository()
        _sheet.value = HomeSheetState(
            device = device,
            room = device.room,
            nickname = device.nickname,
            driverId = device.device.driver,
            driverUntested = false,
            requiresPairing = false,
            supported = emptySet(),
            supportsLaunch = false,
            rooms = withContext(Dispatchers.IO) { repository.homeRooms() },
            xiaomi = XiaomiSheetState(
                did = stored.did,
                model = stored.model,
                modelName = xiaomiModelName(stored.model),
                loading = true,
            ),
        )
        loadXiaomi(stored)
    }

    /** Reads the spec, says hello and reads every readable property. */
    private suspend fun loadXiaomi(device: XiaomiStoredDevice) {
        val state = try {
            withContext(Dispatchers.IO) { xiaomiHome().controller.snapshot(device) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "xiaomi snapshot failed: ${error.javaClass.simpleName}")
            null
        }
        val current = _sheet.value ?: return
        val xiaomi = current.xiaomi ?: return
        if (xiaomi.did != device.did) return
        val model = state?.model
        val lanId = XiaomiLanIds.of(device.did)
        _ui.update { ui ->
            ui.copy(
                xiaomiCloudOnly = if (state?.cloudOnly == true) {
                    ui.xiaomiCloudOnly + lanId
                } else {
                    ui.xiaomiCloudOnly - lanId
                },
            )
        }
        _sheet.value = current.copy(
            xiaomi = xiaomi.copy(
                loading = false,
                local = state?.local == true,
                cloudOnly = state?.cloudOnly == true,
                device = model,
                values = if (model == null || state == null) {
                    emptyMap()
                } else {
                    uiValues(model, state.values)
                },
                message = state?.message.orEmpty(),
                failed = state?.message != null,
            ),
        )
    }

    /** The card's refresh button: read the device again. */
    fun refreshXiaomi() {
        val current = _sheet.value ?: return
        val xiaomi = current.xiaomi ?: return
        if (xiaomi.loading) return
        val device = xiaomiHome().storedFor(current.device.device.id) ?: return
        _sheet.value = current.copy(xiaomi = xiaomi.copy(loading = true, busyKey = null))
        viewModelScope.launch { loadXiaomi(device) }
    }

    fun toggleXiaomiPower(control: MiotControl, on: Boolean) {
        setXiaomi(control, JsonPrimitive(on))
    }

    /** Writes one control and shows what the device read back. */
    fun setXiaomi(control: MiotControl, value: JsonElement) {
        val current = _sheet.value ?: return
        val xiaomi = current.xiaomi ?: return
        val model = xiaomi.device ?: return
        if (xiaomi.busyKey != null || xiaomi.loading || xiaomi.cloudOnly) return
        val device = xiaomiHome().storedFor(current.device.device.id) ?: return
        _sheet.value = current.copy(
            xiaomi = xiaomi.copy(busyKey = control.key, failed = false, message = ""),
        )
        viewModelScope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    xiaomiHome().controller.write(device, model, control, value)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "xiaomi write failed: ${error.javaClass.simpleName}")
                null
            }
            finishXiaomi(
                device = device,
                ok = result?.ok == true,
                message = result?.text ?: NO_XIAOMI_RESPONSE,
                state = result?.state,
            )
        }
    }

    fun runXiaomiAction(control: MiotControl) {
        val current = _sheet.value ?: return
        val xiaomi = current.xiaomi ?: return
        if (xiaomi.busyKey != null || xiaomi.loading || xiaomi.cloudOnly) return
        val device = xiaomiHome().storedFor(current.device.device.id) ?: return
        _sheet.value = current.copy(
            xiaomi = xiaomi.copy(busyKey = control.key, failed = false, message = ""),
        )
        viewModelScope.launch {
            val result = try {
                withContext(Dispatchers.IO) { xiaomiHome().controller.run(device, control) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "xiaomi action failed: ${error.javaClass.simpleName}")
                null
            }
            finishXiaomi(
                device = device,
                ok = result?.ok == true,
                message = result?.text ?: NO_XIAOMI_RESPONSE,
                state = result?.state,
            )
        }
    }

    private fun finishXiaomi(
        device: XiaomiStoredDevice,
        ok: Boolean,
        message: String,
        state: XiaomiState?,
    ) {
        val current = _sheet.value ?: return
        val xiaomi = current.xiaomi ?: return
        if (xiaomi.did != device.did) return
        val model = state?.model ?: xiaomi.device
        _sheet.value = current.copy(
            xiaomi = xiaomi.copy(
                busyKey = null,
                failed = !ok,
                message = message,
                local = state?.local ?: xiaomi.local,
                cloudOnly = state?.cloudOnly ?: xiaomi.cloudOnly,
                device = model,
                values = if (model == null || state == null) {
                    xiaomi.values
                } else {
                    uiValues(model, state.values)
                },
            ),
        )
    }

    private fun uiValues(
        model: MiotDevice,
        values: Map<String, JsonElement>,
    ): Map<String, XiaomiControlValue> = model.controls
        .filter { it.piid != null }
        .mapNotNull { control ->
            val raw = values[control.propertyKey] ?: return@mapNotNull null
            control.propertyKey to XiaomiControlValue(
                text = MiotValues.display(control, raw) ?: "",
                raw = raw,
            )
        }
        .toMap()

    /** Human model name before the spec arrives; the card uses the class later. */
    private fun xiaomiModelName(model: String): String = when {
        model.startsWith("zhimi.airp") -> "Purificador Xiaomi"
        model.startsWith("zhimi.aircondition") -> "Aire acondicionado Xiaomi"
        model.startsWith("yeelink.light") -> "Luz Xiaomi"
        model.contains(".plug") -> "Enchufe Xiaomi"
        model.contains(".light") -> "Luz Xiaomi"
        else -> "Equipo Xiaomi"
    }

    fun applyCare(key: String) {
        val sheet = _sheet.value ?: return
        if (sheet.careBusyKey != null) return
        _sheet.value = sheet.copy(
            careBusyKey = key,
            remote = sheet.remote.copy(failed = false),
        )
        viewModelScope.launch {
            val result = try {
                repository().care().apply(sheet.device.device, key)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "care apply failed: ${error.javaClass.simpleName}")
                CareResult(false, "No pude aplicar esa opción.")
            }
            val current = _sheet.value ?: return@launch
            val care = repository().care()
            _sheet.value = current.copy(
                careBusyKey = null,
                careApplied = care.appliedKeys(sheet.device.device),
                helpStatus = result.text,
                helpFailed = !result.ok,
            )
        }
    }

    fun revertCare(key: String) {
        val sheet = _sheet.value ?: return
        if (sheet.careBusyKey != null) return
        _sheet.value = sheet.copy(
            careBusyKey = key,
            remote = sheet.remote.copy(failed = false),
        )
        viewModelScope.launch {
            val result = try {
                repository().care().revert(sheet.device.device, key)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "care revert failed: ${error.javaClass.simpleName}")
                CareResult(false, "No pude deshacer esa opción.")
            }
            val current = _sheet.value ?: return@launch
            val care = repository().care()
            _sheet.value = current.copy(
                careBusyKey = null,
                careApplied = care.appliedKeys(sheet.device.device),
                helpStatus = result.text,
                helpFailed = !result.ok,
            )
        }
    }

    fun pairAdb(port: Int, code: String, host: String? = null) {
        val sheet = _sheet.value ?: return
        if (sheet.adbBusy) return
        _sheet.value = sheet.copy(adbBusy = true, helpFailed = false)
        viewModelScope.launch {
            val result = try {
                repository().care().adbPair(
                    sheet.device.device,
                    host ?: sheet.device.device.ip,
                    port,
                    code,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "adb pair failed: ${error.javaClass.simpleName}")
                CareResult(false, "No pude vincular adb.")
            }
            val current = _sheet.value ?: return@launch
            _sheet.value = current.copy(
                adbBusy = false,
                adbTarget = repository().care().adbTarget(sheet.device.device),
                helpStatus = result.text,
                helpFailed = !result.ok,
            )
        }
    }

    fun connectAdb(port: Int? = null) {
        val sheet = _sheet.value ?: return
        if (sheet.adbBusy) return
        _sheet.value = sheet.copy(adbBusy = true, helpFailed = false)
        viewModelScope.launch {
            val result = try {
                repository().care().adbConnect(sheet.device.device, port)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "adb connect failed: ${error.javaClass.simpleName}")
                CareResult(false, "No pude conectar adb.")
            }
            val current = _sheet.value ?: return@launch
            _sheet.value = current.copy(
                adbBusy = false,
                adbTarget = repository().care().adbTarget(sheet.device.device),
                helpStatus = result.text,
                helpFailed = !result.ok,
            )
        }
    }

    fun setRoom(room: String?) {
        val sheet = _sheet.value ?: return
        val id = sheet.device.device.id
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                if (room.isNullOrBlank()) {
                    repository().clearHomeRoom(id)
                } else {
                    repository().setHomeLabel(id, room = room)
                }
            }
            if (ok) refreshNow() else noteSheet("No pude guardar la habitación.")
        }
    }

    fun setNickname(nickname: String) {
        val sheet = _sheet.value ?: return
        if (nickname.isBlank()) return
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                repository().setHomeLabel(sheet.device.device.id, nickname = nickname)
            }
            if (ok) refreshNow() else noteSheet("No pude guardar el apodo.")
        }
    }

    /** Adds the room and puts the open device in it. */
    fun addRoom(name: String) {
        val sheet = _sheet.value ?: return
        if (name.isBlank()) return
        viewModelScope.launch {
            val rooms = withContext(Dispatchers.IO) { repository().addHomeRoom(name) }
            val canonical = rooms.firstOrNull {
                LanHome.normalize(it) == LanHome.normalize(name)
            } ?: return@launch
            val ok = withContext(Dispatchers.IO) {
                repository().setHomeLabel(sheet.device.device.id, room = canonical)
            }
            if (ok) refreshNow() else noteSheet("No pude crear la habitación.")
        }
    }

    fun clearMessage() {
        _ui.update { it.copy(message = null) }
    }

    private fun noteSheet(text: String) {
        val current = _sheet.value ?: return
        _sheet.value = current.copy(remote = current.remote.copy(status = text, failed = true))
    }

    private suspend fun refreshNow() {
        val repository = repository()
        val devices = withContext(Dispatchers.IO) { repository.devices() }
        val state = withContext(Dispatchers.IO) { repository.homeState() }
        val home = devices.map { device ->
            val entry = state.devices[device.id]
            HomeDevice(device, entry?.room, entry?.nickname)
        }
        val homeById = home.associateBy { it.device.id }
        val pending = LanPending.awaiting(devices).mapNotNull { homeById[it.id] }
        _ui.update {
            it.copy(
                groups = LanHome.groupDevices(home, state),
                rooms = state.rooms,
                pending = pending,
            )
        }
        val current = _sheet.value ?: return
        val updated = home.firstOrNull { it.device.id == current.device.device.id }
        _sheet.value = if (updated == null) {
            null
        } else {
            val care = repository().care()
            current.copy(
                device = updated,
                room = updated.room,
                nickname = updated.nickname,
                rooms = state.rooms,
                careOptions = care.options(updated.device),
                careApplied = care.appliedKeys(updated.device),
                adbTarget = care.adbTarget(updated.device),
            )
        }
    }

    private fun refreshVolume(sheet: HomeSheetState) {
        if ("volume_get" !in sheet.supported) return
        viewModelScope.launch {
            val result = try {
                repository().execute(sheet.device.device, LanAction.VolumeGet)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "volume read failed: ${error.javaClass.simpleName}")
                null
            } ?: return@launch
            val line = if (result.ok) volumeLine(result.text) else null
            if (line == null) return@launch
            _sheet.update { current ->
                if (current?.device?.device?.id == sheet.device.device.id) {
                    // Reading the volume proves the TV is reachable (C4 pill).
                    current.copy(
                        volumeText = line,
                        remote = current.remote.copy(link = RemoteLink.CONNECTED),
                    )
                } else {
                    current
                }
            }
        }
    }

    private fun volumeLine(text: String): String? {
        val index = text.indexOf("Volumen:")
        return if (index >= 0) text.substring(index).trim() else null
    }

    private companion object {
        const val TAG = "IduPiHome"
        const val NO_XIAOMI_RESPONSE = "No pude leer la respuesta del equipo."
    }
}
