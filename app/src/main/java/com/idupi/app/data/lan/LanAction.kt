package com.idupi.app.data.lan

import java.text.Normalizer
import java.util.Locale

/**
 * The common LAN action vocabulary (lan-devices Design): power, volume, mute,
 * keys, launch, open_url, input and info.
 *
 * `parse` accepts both the wire names the server normalizes (`power_off`,
 * `volume_set`, `launch`…) and the Spanish phrases the owner says
 * ("apaga", "sube", "volumen 30", "abre YouTube"). Unknown text returns null:
 * the executor then answers with a clear sentence instead of guessing.
 */
sealed interface LanAction {
    data object PowerOff : LanAction
    data object PowerOn : LanAction
    data class VolumeUp(val steps: Int = 1) : LanAction
    data class VolumeDown(val steps: Int = 1) : LanAction
    data class VolumeSet(val value: Int) : LanAction
    data object VolumeGet : LanAction
    data object MuteOn : LanAction
    data object MuteOff : LanAction
    data object Home : LanAction
    data object Back : LanAction
    data object Up : LanAction
    data object Down : LanAction
    data object Left : LanAction
    data object Right : LanAction
    data object Ok : LanAction
    data object Play : LanAction
    data object Pause : LanAction
    data object Menu : LanAction
    data object Info : LanAction

    /** Opens the TV's own search (C4): `KEYCODE_SEARCH` or the webOS search key. */
    data object TvSearch : LanAction

    /** Types into the TV's focused field through its IME (C4). */
    data class SendText(val text: String) : LanAction

    data class Launch(val query: String) : LanAction
    data class OpenUrl(val url: String) : LanAction
    data class Input(val name: String) : LanAction

    companion object {

        fun parse(raw: String, value: String? = null): LanAction? {
            val rawText = raw.trim()
            if (rawText.isEmpty()) return null
            val valueText = value?.trim()?.takeIf { it.isNotEmpty() }
            val wire = rawText.lowercase(Locale.ROOT)
            val phrase = normalize(rawText)

            // Structured `do: { action, value }` pairs (the server's wire form).
            when (wire) {
                "volume_set", "volumen_set", "volumen", "volume" -> {
                    val number = valueText?.toIntOrNull()?.takeIf { it in 0..100 }
                        ?: return null
                    return VolumeSet(number)
                }
                "volume_up", "sube", "subir" -> {
                    val steps = valueText?.let { raw ->
                        raw.toIntOrNull()?.takeIf { it in 1..50 } ?: return null
                    } ?: 1
                    return VolumeUp(steps)
                }
                "volume_down", "baja", "bajar" -> {
                    val steps = valueText?.let { raw ->
                        raw.toIntOrNull()?.takeIf { it in 1..50 } ?: return null
                    } ?: 1
                    return VolumeDown(steps)
                }
                "volume_get", "volumen_get", "get_volume" -> return VolumeGet
                "mute", "silenciar", "silencio" -> {
                    if (valueText != null) {
                        return when (normalize(valueText)) {
                            "on", "true", "1", "si" -> MuteOn
                            "off", "false", "0", "no" -> MuteOff
                            else -> null
                        }
                    }
                }
                "launch", "abrir_app", "app" -> valueText?.let { return Launch(it) }
                "open_url", "abrir_url", "url" -> valueText?.let { return OpenUrl(it) }
                "input", "entrada", "cambiar_entrada" -> valueText?.let { return Input(it) }
                "key", "tecla" -> valueText?.let { return keyAction(normalize(it)) }
                "search", "buscar" -> return TvSearch
                "text", "escribir", "send_text" ->
                    valueText?.takeIf { it.isNotEmpty() }?.let { return SendText(it) }
            }

            // A URL is case-sensitive, so it leaves the verb before normalization.
            val rawLower = rawText.lowercase(Locale.ROOT)
            listOf("abre http", "abrir http", "open http", "abre www").forEach { prefix ->
                if (rawLower.startsWith(prefix)) {
                    return OpenUrl(rawText.substringAfter(' ', "").trim())
                }
            }

            return when {
                phrase == "power off" || phrase == "poweroff" ||
                    phrase == "apaga" || phrase.startsWith("apaga ") ||
                    phrase == "apagala" || phrase.startsWith("apagala ") ||
                    phrase == "apagar" || phrase.startsWith("apagar ") -> PowerOff
                phrase == "power on" || phrase == "poweron" ||
                    phrase == "enciende" || phrase.startsWith("enciende ") ||
                    phrase == "encender" || phrase.startsWith("encender ") ||
                    phrase == "prende" || phrase.startsWith("prende ") -> PowerOn
                phrase in VOLUME_GET -> VolumeGet
                phrase in VOLUME_UP || phrase.startsWith("sube ") ||
                    phrase.startsWith("volume up") ->
                    VolumeUp(phraseSteps(phrase))
                phrase in VOLUME_DOWN || phrase.startsWith("baja ") ||
                    phrase.startsWith("volume down") ->
                    VolumeDown(phraseSteps(phrase))
                phrase in MUTE_ON -> MuteOn
                phrase in MUTE_OFF -> MuteOff
                VOLUME_PHRASE.matches(phrase) -> {
                    val number = VOLUME_PHRASE.find(phrase)!!.groupValues[1].toIntOrNull()
                    number?.takeIf { it in 0..100 }?.let { VolumeSet(it) }
                }
                phrase == "home" || phrase == "inicio" || phrase == "casa" -> Home
                phrase == "back" || phrase == "atras" || phrase == "volver" -> Back
                phrase in UP_PHRASES -> Up
                phrase in DOWN_PHRASES -> Down
                phrase in LEFT_PHRASES -> Left
                phrase in RIGHT_PHRASES -> Right
                phrase in OK_PHRASES -> Ok
                phrase == "play" || phrase == "reproducir" -> Play
                phrase == "pause" || phrase == "pausa" || phrase == "pausar" -> Pause
                phrase == "menu" || phrase == "ajustes" -> Menu
                phrase == "info" || phrase == "informacion" -> Info
                phrase == "busca" || phrase == "buscar" || phrase == "buscador" -> TvSearch
                phrase.startsWith("escribe ") || phrase.startsWith("escribir ") ->
                    SendText(rawText.substringAfter(' ').trim()).takeIf { it.text.isNotEmpty() }
                phrase.startsWith("abre ") -> Launch(rawText.substringAfter(' ', "").trim())
                phrase.startsWith("abrir ") -> Launch(rawText.substringAfter(' ', "").trim())
                phrase.startsWith("lanza ") -> Launch(rawText.substringAfter(' ', "").trim())
                phrase.startsWith("pon ") -> Launch(rawText.substringAfter(' ', "").trim())
                phrase.startsWith("entrada ") -> Input(rawText.substringAfter(' ', "").trim())
                phrase.startsWith("input ") -> Input(rawText.substringAfter(' ', "").trim())
                phrase.startsWith("key ") -> keyAction(normalize(rawText.substringAfter(' ', "")))
                else -> null
            }
        }

        private fun keyAction(name: String): LanAction? = when (name.trim()) {
            "home", "inicio", "casa" -> Home
            "back", "atras", "volver" -> Back
            "up", "arriba" -> Up
            "down", "abajo" -> Down
            "left", "izquierda" -> Left
            "right", "derecha" -> Right
            "ok", "enter", "aceptar" -> Ok
            "play", "reproducir" -> Play
            "pause", "pausa", "pausar" -> Pause
            "menu", "ajustes" -> Menu
            "info", "informacion" -> Info
            "search", "busca", "buscar" -> TvSearch
            else -> null
        }

        private fun phraseSteps(phrase: String): Int =
            phrase.split(' ').firstNotNullOfOrNull { it.toIntOrNull() }
                ?.takeIf { it in 1..50 } ?: 1

        private val VOLUME_GET = setOf(
            "cual es el volumen",
            "que volumen",
            "cuanto volumen",
            "volumen actual",
            "estado del volumen",
            "volume get",
            "get volume",
        )
        private val VOLUME_UP = setOf(
            "sube",
            "subir",
            "volume up",
            "volumen arriba",
            "sube el volumen",
        )
        private val VOLUME_DOWN = setOf(
            "baja",
            "bajar",
            "volume down",
            "volumen abajo",
            "baja el volumen",
        )
        private val MUTE_ON = setOf("silencia", "silenciar", "mute", "mute on", "mudo", "mutea")
        private val MUTE_OFF = setOf(
            "unmute",
            "mute off",
            "quita el silencio",
            "activa el sonido",
            "desmutea",
        )
        private val UP_PHRASES = setOf("up", "arriba")
        private val DOWN_PHRASES = setOf("down", "abajo")
        private val LEFT_PHRASES = setOf("left", "izquierda")
        private val RIGHT_PHRASES = setOf("right", "derecha")
        private val OK_PHRASES = setOf("ok", "enter", "aceptar")
        private val VOLUME_PHRASE =
            Regex("^(?:volumen|volume|vol)\\s+(?:al\\s+|a\\s+)?(\\d{1,3})$")

        private fun normalize(raw: String): String =
            Normalizer.normalize(raw.lowercase(Locale.ROOT), Normalizer.Form.NFD)
                .replace(COMBINING_MARKS, "")
                .replace(NON_WORD, " ")
                .replace(WHITESPACE, " ")
                .trim()
    }
}

/** Volume is the one action the owner may repeat while a command is running. */
fun LanAction.canRepeat(): Boolean =
    this is LanAction.VolumeUp || this is LanAction.VolumeDown

/** Wire name used by the server command, the capability list and the log. */
fun LanAction.wireName(): String = when (this) {
    LanAction.PowerOff -> "power_off"
    LanAction.PowerOn -> "power_on"
    is LanAction.VolumeUp -> "volume_up"
    is LanAction.VolumeDown -> "volume_down"
    is LanAction.VolumeSet -> "volume_set"
    LanAction.VolumeGet -> "volume_get"
    LanAction.MuteOn -> "mute_on"
    LanAction.MuteOff -> "mute_off"
    LanAction.Home -> "key_home"
    LanAction.Back -> "key_back"
    LanAction.Up -> "key_up"
    LanAction.Down -> "key_down"
    LanAction.Left -> "key_left"
    LanAction.Right -> "key_right"
    LanAction.Ok -> "key_ok"
    LanAction.Play -> "key_play"
    LanAction.Pause -> "key_pause"
    LanAction.Menu -> "key_menu"
    LanAction.Info -> "info"
    LanAction.TvSearch -> "key_search"
    is LanAction.SendText -> "send_text"
    is LanAction.Launch -> "launch"
    is LanAction.OpenUrl -> "open_url"
    is LanAction.Input -> "input"
}

private val COMBINING_MARKS = Regex("\\p{Mn}+")
private val NON_WORD = Regex("[^a-z0-9]+")
private val WHITESPACE = Regex("\\s+")
