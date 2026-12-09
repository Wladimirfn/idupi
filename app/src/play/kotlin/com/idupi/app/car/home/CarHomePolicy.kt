package com.idupi.app.car.home

import com.idupi.app.data.lan.HomeDevice
import com.idupi.app.data.lan.LanAction
import com.idupi.app.data.lan.LanKind
import com.idupi.app.data.lan.wireName

/** One home device the car screen may show. */
data class CarHomeTile(
    val id: String,
    val title: String,
    val room: String?,
    val kind: LanKind,
    val canTurnOn: Boolean,
    val canTurnOff: Boolean,
)

/**
 * What the Android Auto home app may show and do (car quality rule IT-1):
 * read a state and switch a device on or off. Setup, pairing, reordering and
 * fine control (volume, brightness, temperature) stay on the phone, so this
 * type has no way to express them.
 */
object CarHomePolicy {

    /** Grid size every host accepts; newer hosts report their own limit. */
    const val DEFAULT_TILE_LIMIT = 6
    const val MAX_STATE_CHARS = 120

    private val ON = LanAction.PowerOn.wireName()
    private val OFF = LanAction.PowerOff.wireName()

    /**
     * Ready-to-use devices only, the ones the owner labelled first. A device
     * that still needs pairing is left out because pairing is setup.
     */
    fun tiles(devices: List<HomeDevice>, limit: Int = DEFAULT_TILE_LIMIT): List<CarHomeTile> =
        devices
            .filter { it.device.paired }
            .mapNotNull(::tileOf)
            .sortedWith(
                compareBy<CarHomeTile> { if (it.room == null) 1 else 0 }
                    .thenBy { kindOrder(it.kind) }
                    .thenBy { it.title.lowercase() },
            )
            .take(limit.coerceAtLeast(0))

    private fun tileOf(home: HomeDevice): CarHomeTile? {
        val device = home.device
        // Xiaomi devices expose power through their own spec, not through the
        // LAN driver capability list.
        val xiaomi = device.kind == LanKind.XIAOMI
        val canTurnOn = xiaomi || ON in device.capabilities
        val canTurnOff = xiaomi || OFF in device.capabilities
        if (!canTurnOn && !canTurnOff) return null
        return CarHomeTile(
            id = device.id,
            title = home.displayName,
            room = home.room?.takeIf { it.isNotBlank() },
            kind = device.kind,
            canTurnOn = canTurnOn,
            canTurnOff = canTurnOff,
        )
    }

    private fun kindOrder(kind: LanKind): Int = when (kind) {
        LanKind.LIGHT -> 0
        LanKind.SWITCH -> 1
        LanKind.XIAOMI -> 2
        LanKind.TV -> 3
        else -> 4
    }

    /** One glanceable line: drivers may answer with several. */
    fun stateLine(raw: String?): String? {
        val line = raw?.lineSequence()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.joinToString(" · ")
            ?.takeIf { it.isNotEmpty() }
            ?: return null
        return if (line.length <= MAX_STATE_CHARS) {
            line
        } else {
            line.take(MAX_STATE_CHARS - 1).trimEnd() + "…"
        }
    }
}
