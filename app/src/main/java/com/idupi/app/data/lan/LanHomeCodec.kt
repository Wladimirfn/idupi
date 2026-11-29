package com.idupi.app.data.lan

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * JSON codec for the home model (home-control T2). Decoding is tolerant: it
 * restores the default rooms, drops blank labels and never lets a hand-edited
 * value hide every room.
 */
object LanHomeCodec {

    private val json = Json { ignoreUnknownKeys = true }

    fun encode(state: LanHomeState): String = json.encodeToString(state)

    fun decode(raw: String?): LanHomeState {
        if (raw.isNullOrBlank()) return LanHomeState()
        val decoded = runCatching { json.decodeFromString<LanHomeState>(raw) }
            .getOrDefault(LanHomeState())
        val rooms = (LanHome.DEFAULT_ROOMS + decoded.rooms)
            .mapNotNull { LanHome.cleanLabel(it) }
            .distinctBy { LanHome.normalize(it) }
            .take(LanHome.MAX_ROOMS)
        val devices = decoded.devices.mapNotNull { (id, entry) ->
            if (id.isBlank()) return@mapNotNull null
            val room = entry.room?.let { LanHome.cleanLabel(it) }
            val nickname = entry.nickname?.let { LanHome.cleanLabel(it) }
            if (room == null && nickname == null) null else id to HomeEntry(room, nickname)
        }.toMap()
        return decoded.copy(devices = devices, rooms = rooms)
    }
}

/**
 * One `devices list` row (home-control T2):
 * `id<TAB>name<TAB>kind<TAB>ip<TAB>driver<TAB>paired<TAB>room<TAB>nickname`,
 * with empty fields as `-`.
 */
object LanWire {

    fun line(device: LanDevice, room: String?, nickname: String?): String = listOf(
        device.id,
        device.name,
        device.kind.wire,
        device.ip,
        device.driver ?: "-",
        if (device.paired) "1" else "0",
        room ?: "-",
        nickname ?: "-",
    ).joinToString("\t")

    fun lines(devices: List<LanDevice>, state: LanHomeState): String =
        devices.joinToString("\n") { device ->
            val entry = state.devices[device.id]
            line(device, entry?.room, entry?.nickname)
        }
}
