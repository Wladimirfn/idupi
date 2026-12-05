package com.idupi.app.data.lan

import android.content.Context
import com.idupi.app.data.lan.androidtv.AndroidTvRemoteDriver
import com.idupi.app.data.lan.care.LanCareService
import com.idupi.app.data.lan.homeassistant.HomeAssistantDriver
import com.idupi.app.data.lan.lg.LgWebOsDriver
import com.idupi.app.data.lan.roku.RokuEcpDriver
import com.idupi.app.data.lan.samsung.SamsungTizenDriver
import com.idupi.app.data.lan.shelly.ShellyLocalDriver
import com.idupi.app.data.lan.wled.WledLocalDriver
import com.idupi.app.data.xiaomi.home.XiaomiHomeCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * One entry point for the LAN feature (lan-devices T1): discovery, the
 * last-known registry, driver matching and the pairing/action calls the command
 * executor and Ajustes share.
 *
 * Drivers are registered here. Android TV Remote v2 (T2) plugs into
 * [LanDriverRegistry] without touching the command or the UI.
 */
class LanRepository private constructor(
    context: Context,
    /**
     * Home devices that live outside LAN discovery: imported Xiaomi Wi-Fi
     * appliances (T2). They share the registry, the room/nickname labels and
     * the `devices` matcher, so Hogar has one list.
     */
    private val extraDevices: () -> List<LanDevice> = {
        XiaomiHomeCatalog(context).lanDevices()
    },
) {

    private val appContext = context.applicationContext
    private val store = LanDeviceStore(appContext)
    private val homeStore = LanHomeStore(appContext)
    private val discovery = LanDiscovery(appContext)
    private val ouis = OuiVendor.fromAsset(appContext)
    private val careService = LanCareService(appContext, driverFor = { device -> drivers.driverFor(device) })
    private val drivers = LanDriverRegistry(
        listOf(
            LgWebOsDriver(appContext),
            AndroidTvRemoteDriver(appContext),
            RokuEcpDriver(),
            SamsungTizenDriver(appContext),
            ShellyLocalDriver(),
            WledLocalDriver(),
            HomeAssistantDriver(appContext),
        )
    )

    fun devices(): List<LanDevice> {
        val stored = store.load()
        val refreshed = stored.map { device ->
            val driver = drivers.driverFor(device)
            device.copy(
                driver = drivers.idFor(device),
                driverUntested = driver?.untestedLive == true,
                capabilities = drivers.capabilitiesFor(device),
                paired = device.paired || (driver != null && !driver.requiresPairing),
            )
        }
        if (refreshed != stored) store.save(refreshed)
        val extras = extraDevices().filter { extra -> refreshed.none { it.id == extra.id } }
        return sorted(refreshed + extras)
    }

    /**
     * Scans the Wi-Fi, merges into the last-known list and returns it. Brands
     * come from the MAC OUI (C3); when discovery has no MAC for a device the
     * neighbour table supplies one, which also feeds Wake-on-LAN.
     */
    suspend fun scan(): List<LanDevice> = withContext(Dispatchers.IO) {
        val arp = LanNeighbours.read()
        val found = ouis.enrich(discovery.discover(), arp).map { device ->
            val driver = drivers.driverFor(device)
            device.copy(
                driver = drivers.idFor(device),
                driverUntested = driver?.untestedLive == true,
                capabilities = drivers.capabilitiesFor(device),
                paired = device.paired || (driver != null && !driver.requiresPairing),
            )
        }
        val merged = LanRegistry.merge(store.load(), found, System.currentTimeMillis())
        store.save(merged)
        sorted(merged)
    }

    fun care(): LanCareService = careService

    fun homeState(): LanHomeState = homeStore.load()

    fun homeDevices(): List<HomeDevice> {
        val state = homeStore.load()
        return devices().map { device ->
            val entry = state.devices[device.id]
            HomeDevice(device, entry?.room, entry?.nickname)
        }
    }

    fun homeGroups(): List<HomeGroup> = LanHome.groupDevices(homeDevices(), homeStore.load())

    fun homeRooms(): List<String> = homeStore.load().rooms

    fun resolve(query: String): LanDeviceMatch {
        val state = homeStore.load()
        val devices = homeDevices()
        return LanDeviceMatcher.resolve(query, devices) { kind, room ->
            LanHome.defaultFor(state, kind, room)
        }
    }

    /** Saves the room and/or nickname; null leaves that field untouched. */
    fun setHomeLabel(deviceId: String, room: String? = null, nickname: String? = null): Boolean {
        if (room == null && nickname == null) return false
        val device = devices().firstOrNull { it.id == deviceId } ?: return false
        val state = homeStore.load()
        homeStore.save(LanHome.update(state, device.id, device.kind, room, nickname))
        return true
    }

    fun clearHomeRoom(deviceId: String): Boolean {
        val device = devices().firstOrNull { it.id == deviceId } ?: return false
        val state = homeStore.load()
        homeStore.save(LanHome.clearRoom(state, device.id, device.kind))
        return true
    }

    fun addHomeRoom(name: String): List<String> {
        val state = homeStore.load()
        homeStore.save(LanHome.addRoom(state, name))
        return homeStore.load().rooms
    }

    fun driverFor(device: LanDevice): LanDriver? = drivers.driverFor(device)

    suspend fun pair(device: LanDevice, pin: String? = null): LanDriverResult {
        val driver = drivers.driverFor(device)
            ?: return LanDriverResult(false, "No tengo control para «${device.name}».")
        val result = driver.pair(device, pin)
        if (result.ok) {
            store.markPaired(device.id, paired = true, mac = result.mac)
        }
        return result
    }

    suspend fun execute(device: LanDevice, action: LanAction): LanDriverResult {
        val driver = drivers.driverFor(device)
            ?: return LanDriverResult(false, "No tengo control para «${device.name}».")
        if (!driver.supports(action)) {
            return LanDriverResult(
                false,
                "«${device.name}» no soporta esa acción.",
            )
        }
        return driver.execute(device, action)
    }

    /**
     * The list the `devices` command prints, one row per line:
     * `id, name, kind, ip, driver, paired, room, nickname, model, controls`.
     * `-` means empty. [controlsById] adds the Xiaomi control vocabulary the
     * agent may send; LAN rows fall back to the driver capabilities.
     */
    fun wireLines(
        devices: List<LanDevice>,
        controlsById: Map<String, String> = emptyMap(),
    ): String {
        val state = homeStore.load()
        return devices.joinToString("\n") { device ->
            val entry = state.devices[device.id]
            listOf(
                device.id,
                device.name,
                device.kind.wire,
                device.ip,
                device.driver ?: "-",
                if (device.paired) "1" else "0",
                entry?.room ?: "-",
                entry?.nickname ?: "-",
                device.model ?: "-",
                controlsById[device.id]
                    ?: device.capabilities.joinToString(",").ifEmpty { "-" },
            ).joinToString("\t")
        }
    }

    companion object {
        @Volatile
        private var instance: LanRepository? = null

        fun get(context: Context): LanRepository {
            instance?.let { return it }
            synchronized(LOCK) {
                instance?.let { return it }
                return LanRepository(context).also { instance = it }
            }
        }

        private val LOCK = Any()
    }
}

/** TVs first, then the rest, each group by name. */
internal fun sorted(devices: List<LanDevice>): List<LanDevice> = devices.sortedWith(
    compareBy<LanDevice> { kindOrder(it.kind) }.thenBy { it.name.lowercase() }
)

private fun kindOrder(kind: LanKind): Int = when (kind) {
    LanKind.TV -> 0
    LanKind.PLAYER -> 1
    LanKind.SPEAKER -> 2
    LanKind.LIGHT -> 3
    LanKind.SWITCH -> 4
    LanKind.HUB -> 5
    LanKind.XIAOMI -> 6
    LanKind.ROUTER -> 7
    LanKind.COMPUTER -> 8
    LanKind.OTHER -> 9
}
