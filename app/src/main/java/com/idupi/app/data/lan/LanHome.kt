package com.idupi.app.data.lan

import java.text.Normalizer
import java.util.Locale
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Optional label the owner gave one device. */
@Serializable
data class HomeEntry(
    val room: String? = null,
    val nickname: String? = null,
)

/**
 * Persisted home model (home-control T2): labels per device, the owner's room
 * list and the default device per kind per room.
 */
@Serializable
data class LanHomeState(
    val devices: Map<String, HomeEntry> = emptyMap(),
    val rooms: List<String> = LanHome.DEFAULT_ROOMS,
    /** Key `kind|room-lowercase` -> device id. */
    val defaults: Map<String, String> = emptyMap(),
)

/** One device with the labels the owner gave it. */
data class HomeDevice(
    val device: LanDevice,
    val room: String? = null,
    val nickname: String? = null,
) {
    val displayName: String
        get() = nickname?.takeIf { it.isNotBlank() } ?: device.name

    fun withRoom(room: String?): HomeDevice = copy(room = room)

    fun withNickname(nickname: String?): HomeDevice = copy(nickname = nickname)
}

/** One room section in Hogar; [LanHome.NO_ROOM] is always last. */
data class HomeGroup(val room: String, val devices: List<HomeDevice>)

/**
 * Pure room/nickname rules (home-control T2): canonical names, the default
 * device per kind per room, and the section order the Hogar screen renders.
 */
object LanHome {

    val DEFAULT_ROOMS: List<String> = listOf(
        "Living",
        "Comedor",
        "Cocina",
        "Dormitorio",
        "Cuarto",
        "Oficina",
        "Baño",
        "Terraza",
    )

    const val NO_ROOM = "Sin habitación"
    const val MAX_LABEL_CHARS = 40
    const val MAX_ROOMS = 30

    fun cleanLabel(raw: String?): String? {
        val value = raw?.trim()?.replace(WHITESPACE, " ")?.takeIf { it.isNotEmpty() }
            ?: return null
        if (value.length > MAX_LABEL_CHARS) return null
        if (value.any { it.isISOControl() }) return null
        return value
    }

    /** Existing spelling for a case/accent-insensitive match, else the clean name. */
    fun canonicalRoom(raw: String, rooms: List<String>): String? {
        val clean = cleanLabel(raw) ?: return null
        val normalized = normalize(clean)
        return rooms.firstOrNull { normalize(it) == normalized } ?: clean
    }

    /**
     * Applies a room and/or nickname. `null` means "leave that field alone";
     * [clearRoom] handles "Sin habitación" explicitly.
     */
    fun update(
        state: LanHomeState,
        deviceId: String,
        kind: LanKind,
        room: String? = null,
        nickname: String? = null,
    ): LanHomeState {
        if (deviceId.isBlank()) return state
        val current = state.devices[deviceId] ?: HomeEntry()
        var rooms = state.rooms
        var defaults = state.defaults
        var nextRoom = current.room

        if (room != null) {
            val canonical = canonicalRoom(room, rooms) ?: return state
            if (canonical !in rooms && rooms.size < MAX_ROOMS) {
                rooms = rooms + canonical
            } else if (canonical !in rooms) {
                return state
            }
            val oldKey = current.room?.let { defaultKey(kind, it) }
            if (oldKey != null && defaults[oldKey] == deviceId &&
                !canonical.equals(current.room, ignoreCase = true)
            ) {
                defaults = defaults - oldKey
            }
            nextRoom = canonical
            val key = defaultKey(kind, canonical)
            if (defaults[key] == null) defaults = defaults + (key to deviceId)
        }

        val nextNickname = if (nickname != null) cleanLabel(nickname) else current.nickname
        val entry = HomeEntry(room = nextRoom, nickname = nextNickname)
        val devices = if (entry.room == null && entry.nickname == null) {
            state.devices - deviceId
        } else {
            state.devices + (deviceId to entry)
        }
        return state.copy(devices = devices, rooms = rooms, defaults = defaults)
    }

    /** "Sin habitación": drops the room and the default this device owned. */
    fun clearRoom(state: LanHomeState, deviceId: String, kind: LanKind): LanHomeState {
        val current = state.devices[deviceId] ?: return state
        val oldKey = current.room?.let { defaultKey(kind, it) }
        val defaults = if (oldKey != null && state.defaults[oldKey] == deviceId) {
            state.defaults - oldKey
        } else {
            state.defaults
        }
        val entry = current.copy(room = null)
        val devices = if (entry.room == null && entry.nickname == null) {
            state.devices - deviceId
        } else {
            state.devices + (deviceId to entry)
        }
        return state.copy(devices = devices, defaults = defaults)
    }

    /** Adds an owner-made room; a duplicate (case/accent ignored) returns the same state. */
    fun addRoom(state: LanHomeState, raw: String): LanHomeState {
        val clean = cleanLabel(raw) ?: return state
        if (state.rooms.any { normalize(it) == normalize(clean) }) return state
        if (state.rooms.size >= MAX_ROOMS) return state
        return state.copy(rooms = state.rooms + clean)
    }

    fun defaultFor(state: LanHomeState, kind: LanKind, room: String): String? =
        state.defaults[defaultKey(kind, room)]

    fun defaultKey(kind: LanKind, room: String): String =
        "${kind.wire}|${normalize(room)}"

    fun group(devices: List<LanDevice>, state: LanHomeState): List<HomeGroup> {
        val home = devices.map { device ->
            val entry = state.devices[device.id]
            HomeDevice(device, entry?.room, entry?.nickname)
        }
        return groupDevices(home, state)
    }

    fun groupDevices(home: List<HomeDevice>, state: LanHomeState): List<HomeGroup> {
        val byRoom = home.filter { !it.room.isNullOrBlank() }
            .groupBy { normalize(it.room.orEmpty()) }
        val groups = mutableListOf<HomeGroup>()
        val seen = mutableSetOf<String>()
        for (room in state.rooms) {
            val key = normalize(room)
            val members = byRoom[key] ?: continue
            groups += HomeGroup(room, members.sortedBy { it.displayName.lowercase(Locale.ROOT) })
            seen += key
        }
        // A label saved before a room was added still gets its section.
        byRoom.filterKeys { it !in seen }.forEach { (key, members) ->
            val room = members.firstOrNull()?.room ?: key
            groups += HomeGroup(room, members.sortedBy { it.displayName.lowercase(Locale.ROOT) })
        }
        val unassigned = home.filter { it.room.isNullOrBlank() }
            .sortedBy { it.displayName.lowercase(Locale.ROOT) }
        if (unassigned.isNotEmpty()) groups += HomeGroup(NO_ROOM, unassigned)
        return groups
    }

    fun normalize(raw: String): String =
        Normalizer.normalize(raw.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(COMBINING_MARKS, "")
            .replace(NON_WORD, " ")
            .replace(WHITESPACE, " ")
            .trim()

    private val COMBINING_MARKS = Regex("\\p{Mn}+")
    private val NON_WORD = Regex("[^a-z0-9]+")
    private val WHITESPACE = Regex("\\s+")
}
