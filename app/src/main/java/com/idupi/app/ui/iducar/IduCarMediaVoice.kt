package com.idupi.app.ui.iducar

import java.net.URLEncoder

internal enum class MediaSearchTarget(val label: String) {
    YOUTUBE("YouTube"),
    YOUTUBE_MUSIC("YouTube Music"),
}

/** Spanish voice intent handled before the general IDUPI assistant. */
internal sealed interface CarMediaVoiceIntent {
    data class Search(val target: MediaSearchTarget, val query: String) : CarMediaVoiceIntent
    data class Transport(val command: WebMediaCommand) : CarMediaVoiceIntent
}

/**
 * Pure Spanish parser for the in-car media commands.
 *
 * Unknown phrases return null so the host can forward them to the general
 * assistant exactly as before.
 */
internal object CarMediaVoiceIntentParser {

    private val searchPattern = Regex(
        """^(?:pon|reproduce|busca|buscar)\s+(.+?)\s+en\s+(youtube\s*music|youtube|musica)$""",
    )

    fun parse(spoken: String): CarMediaVoiceIntent? {
        val normalized = normalize(spoken)
        if (normalized.isEmpty()) return null

        transportCommand(normalized)?.let { return CarMediaVoiceIntent.Transport(it) }

        val match = searchPattern.matchEntire(normalized) ?: return null
        val query = match.groupValues[1].trim()
        if (query.isEmpty()) return null
        val target = when (match.groupValues[2].replace(" ", "")) {
            "youtubemusic", "musica" -> MediaSearchTarget.YOUTUBE_MUSIC
            else -> MediaSearchTarget.YOUTUBE
        }
        return CarMediaVoiceIntent.Search(target, query)
    }

    fun searchUrl(target: MediaSearchTarget, query: String): String {
        val encoded = URLEncoder.encode(query, "UTF-8")
        return when (target) {
            MediaSearchTarget.YOUTUBE -> "https://m.youtube.com/results?search_query=$encoded"
            MediaSearchTarget.YOUTUBE_MUSIC -> "https://music.youtube.com/search?q=$encoded"
        }
    }

    private fun transportCommand(normalized: String): WebMediaCommand? = when (normalized) {
        "pausa", "pausar", "pausa la musica", "deten la musica", "detener la musica" ->
            WebMediaCommand.PAUSE
        "sigue", "continua", "reproduce", "play", "continua la musica" ->
            WebMediaCommand.PLAY
        "siguiente", "siguiente cancion", "next" -> WebMediaCommand.NEXT
        "anterior", "cancion anterior", "previous" -> WebMediaCommand.PREVIOUS
        else -> null
    }

    private fun normalize(value: String): String = value
        .trim()
        .lowercase()
        .replace('á', 'a')
        .replace('é', 'e')
        .replace('í', 'i')
        .replace('ó', 'o')
        .replace('ú', 'u')
        .replace('ü', 'u')
        .replace(Regex("""\s+"""), " ")
        .trimEnd('.', ',', ';', '!', '?', '¡', '¿')
        .trim()
}

/** In-car actions that used to live in the voice dock's action row (A7). */
internal sealed interface CarVoiceCommandIntent {

    /**
     * R9e: stable wire name shared by the deterministic parser and the car
     * action directive, so both paths use the same command vocabulary.
     */
    val wireName: String

    data object ToggleRecording : CarVoiceCommandIntent {
        override val wireName: String = "toggle_recording"
    }

    data object ReadAlertsSummary : CarVoiceCommandIntent {
        override val wireName: String = "read_alerts_summary"
    }

    data object VehicleBriefing : CarVoiceCommandIntent {
        override val wireName: String = "vehicle_briefing"
    }
}

/**
 * Pure Spanish parser for the one-mic voice dock. Unknown phrases return null
 * so the host can forward them to the general assistant as before.
 *
 * R10g: the owner asked for "un resumen del estado de mi auto" and the old
 * parser routed it to the alerts summary because any phrase containing
 * "resumen" matched. The cases below are ordered so a vehicle noun plus a
 * status cue always wins over alert wording.
 */
internal object CarVoiceCommandIntentParser {

    /** Nouns that point at the car itself, never at its notifications. */
    private val VEHICLE_NOUNS = setOf(
        "auto", "carro", "coche", "vehiculo", "camioneta", "suzuki", "celerio",
    )

    /** Single-word cues that ask about the vehicle state. */
    private val STATUS_CUES = setOf(
        "estado", "resumen", "informe", "revisa", "revision", "diagnostico", "salud",
    )

    /** Multi-word cues; normalized text has no accents and single spaces. */
    private val STATUS_PHRASES = listOf("como esta", "como va", "como anda")

    /** Alert/notification nouns that always mean the alerts summary. */
    private val ALERT_NOUNS = setOf(
        "alerta", "alertas", "notificacion", "notificaciones",
    )

    /** Message nouns only mean the alerts summary next to a reading cue. */
    private val MESSAGE_NOUNS = setOf("mensaje", "mensajes")

    private val READ_CUES = setOf("lee", "leeme", "leer", "resumen")

    /** Exact phrases kept from the previous policy. */
    private val EXACT_BRIEFING_PHRASES = listOf(
        "como esta mi auto", "estado del auto", "informe del auto",
        "estado de mi auto", "informe de mi auto",
    )

    fun parse(spoken: String): CarVoiceCommandIntent? {
        val normalized = normalize(spoken)
        if (normalized.isEmpty()) return null

        if (containsAny(
                normalized,
                "graba una nota", "grabar una nota", "graba nota", "grabar nota",
                "deten la grabacion", "detener la grabacion", "para la grabacion",
                "parar la grabacion",
            )
        ) {
            return CarVoiceCommandIntent.ToggleRecording
        }

        if (EXACT_BRIEFING_PHRASES.any { normalized.contains(it) }) {
            return CarVoiceCommandIntent.VehicleBriefing
        }

        val words = normalized.split(' ').toSet()
        val mentionsVehicle = words.any { it in VEHICLE_NOUNS }
        val mentionsStatus = words.any { it in STATUS_CUES } ||
            STATUS_PHRASES.any { normalized.contains(it) }
        if (mentionsVehicle && mentionsStatus) {
            return CarVoiceCommandIntent.VehicleBriefing
        }

        val mentionsAlerts = words.any { it in ALERT_NOUNS }
        val readsMessages = words.any { it in MESSAGE_NOUNS } &&
            words.any { it in READ_CUES }
        if (mentionsAlerts || readsMessages || normalized.contains("resumen")) {
            return CarVoiceCommandIntent.ReadAlertsSummary
        }

        return null
    }

    private fun containsAny(normalized: String, vararg phrases: String): Boolean =
        phrases.any { normalized.contains(it) }

    internal fun normalize(value: String): String =
        java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFD)
            .replace(Regex("""\p{Mn}+"""), "")
            .lowercase()
            .replace(Regex("""[^a-z0-9]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
}
