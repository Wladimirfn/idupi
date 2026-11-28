package com.idupi.app.data.phone.guardian

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** How hard the guardian restricts one watched package. */
@Serializable
enum class GuardianLevel(val wire: String, val label: String) {
    @SerialName("none")
    NONE("none", "Sin límites"),

    @SerialName("background")
    BACKGROUND("background", "Segundo plano"),

    @SerialName("strict")
    STRICT("strict", "Estricto"),

    @SerialName("stop")
    STOP("stop", "Parar al apagar"),
    ;

    companion object {
        fun fromWire(value: String?): GuardianLevel? = entries.firstOrNull { it.wire == value }
    }
}

/** Where a watched package came from. */
@Serializable
enum class GuardianSource(val wire: String) {
    @SerialName("owner")
    OWNER("owner"),

    @SerialName("suggested")
    SUGGESTED("suggested"),
    ;

    companion object {
        fun fromWire(value: String?): GuardianSource? = entries.firstOrNull { it.wire == value }
    }
}

/** The state a package had before IDUPI restricted it, so restore is exact. */
@Serializable
data class GuardianOriginal(
    /** AppOps RUN_ANY_IN_BACKGROUND mode as read (`allow`, `ignore`, ...). */
    val runAnyInBackground: String = "",
    /** Standby bucket as read (`active`, `working_set`, `exempted`, ...). */
    val standby: String = "",
)

/** One persisted watch-list row. */
@Serializable
data class GuardianEntry(
    val packageName: String,
    val level: GuardianLevel = GuardianLevel.STRICT,
    val addedAtMillis: Long = 0L,
    val source: GuardianSource = GuardianSource.OWNER,
    /**
     * Read once, before the first restriction. Null means the original could
     * not be read and restore falls back to the old allow/active pair.
     */
    val original: GuardianOriginal? = null,
)

/** What the last pass did; shown in Ajustes and returned by the command. */
@Serializable
data class GuardianReport(
    val apps: Int = 0,
    val failures: Int = 0,
    val ramBeforeMb: Long? = null,
    val ramAfterMb: Long? = null,
    val atMillis: Long = 0L,
)

/** Durable guardian state: switch, watch list, last report and screen-off throttle. */
@Serializable
data class GuardianState(
    val enabled: Boolean = false,
    val entries: List<GuardianEntry> = emptyList(),
    val lastReport: GuardianReport? = null,
    val lastScreenOffPassAtMillis: Long = 0L,
)

/**
 * JSON of the guardian store. Corrupt or hand-edited values read as the default
 * (off, empty), never crash the Settings screen. Blank/duplicate packages are
 * dropped and the list is bounded.
 */
object GuardianStateCodec {

    const val MAX_ENTRIES = 100

    private val json = Json { ignoreUnknownKeys = true }

    fun encode(state: GuardianState): String = json.encodeToString(state)

    fun decode(raw: String?): GuardianState {
        if (raw.isNullOrBlank()) return GuardianState()
        val decoded = runCatching { json.decodeFromString<GuardianState>(raw) }
            .getOrDefault(GuardianState())
        val entries = decoded.entries
            .asSequence()
            .filter { it.packageName.isNotBlank() }
            .distinctBy { it.packageName }
            .take(MAX_ENTRIES)
            .toList()
        return decoded.copy(entries = entries)
    }
}
