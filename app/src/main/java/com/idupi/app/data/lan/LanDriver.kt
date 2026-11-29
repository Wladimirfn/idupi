package com.idupi.app.data.lan

/** One driver for a LAN protocol (lan-devices Design). */
interface LanDriver {
    val id: String

    /** Actions this driver implements, used for the capability list and UI. */
    val actions: List<LanAction>

    /** True for a driver written to the public protocol but not proven on a real unit. */
    val untestedLive: Boolean get() = false

    /** False for protocols that need no link step (Roku ECP). */
    val requiresPairing: Boolean get() = true

    fun matches(device: LanDevice): Boolean

    fun supports(action: LanAction): Boolean =
        actions.any { it.wireName() == action.wireName() }

    /**
     * Links the device. [pin] is the code the TV shows (Android TV T2); drivers
     * that only prompt on the TV ignore it and fail if one was supplied.
     */
    suspend fun pair(device: LanDevice, pin: String? = null): LanDriverResult

    suspend fun execute(device: LanDevice, action: LanAction): LanDriverResult
}

/**
 * Driver outcome in Spanish. [needsPin] tells the command that pairing is
 * waiting for a code; [mac] lets the registry keep Wake-on-LAN data the TV
 * revealed while pairing.
 */
data class LanDriverResult(
    val ok: Boolean,
    val text: String,
    val needsPin: Boolean = false,
    val mac: String? = null,
)

/** Driver lookup by protocol evidence, not by name. */
class LanDriverRegistry(private val drivers: List<LanDriver>) {

    fun driverFor(device: LanDevice): LanDriver? {
        val id = device.driver
        if (id != null) {
            drivers.firstOrNull { it.id == id }?.let { return it }
        }
        return drivers.firstOrNull { it.matches(device) }
    }

    fun idFor(device: LanDevice): String? = driverFor(device)?.id

    fun capabilitiesFor(device: LanDevice): List<String> =
        driverFor(device)?.actions?.map { it.wireName() } ?: emptyList()
}
