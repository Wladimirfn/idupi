package com.idupi.app.data.vehicle.nav

import com.idupi.app.data.phone.offline.OfflineAssistantPolicy
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

/** What a spoken navigation request asks IDUCar to do. */
sealed interface IduCarNavVoiceCommand {
    data class Navigate(val query: String) : IduCarNavVoiceCommand
    data object Cancel : IduCarNavVoiceCommand
}

/**
 * Pure routing decision for the cockpit voice hook: local navigation
 * cancellation phrases plus the wider "take me to X" family, matched
 * accent- and case-insensitively so the driver's natural phrasing reaches the
 * own route instead of the general assistant.
 */
internal object IduCarNavVoicePolicy {

    private val CANCEL_PHRASES = setOf(
        "cancela la ruta",
        "cancela la navegacion",
        "cancela el viaje",
        "cancela el destino",
        "deten la navegacion",
        "detener la navegacion",
        "deten la ruta",
        "detener la ruta",
        "para la navegacion",
        "parar la navegacion",
        "termina la navegacion",
        "quita la ruta",
    )

    /**
     * Every supported navigation verb, with the leading fillers the owner uses
     * naturally ("oye", "por favor", "IDUPI"). The destination keeps the
     * owner's capitalisation and accents for the reply and the geocoder.
     */
    private val NAV_PREFIX = Regex(
        """^(?:(?:oye|hey|hola|idupi|por favor|disculpa|me puedes|puedes|podr[ií]as|quiero que|quiero|necesito que|te pido que|hazme el favor de)[,\s]+)*""" +
            """(?:ll[eé]vame|ll[eé]veme|ll[eé]vanos|y[eé]vame|lleva\s+me|llevarme|vamos|voy|ir|""" +
            """c[oó]mo\s+llego|c[oó]mo\s+llegar|como\s+llegar|""" +
            """navega|navegar|ruta|dir[ií]geme|gu[ií]ame|""" +
            """d[oó]nde\s+queda|d[oó]nde\s+est[aá]|""" +
            """dame\s+indicaciones\s+para\s+ir|dame\s+indicaciones\s+para|dame\s+indicaciones|""" +
            """indicaciones\s+para\s+ir|indicaciones\s+para|indicaciones)""" +
            """(?:\s+(?:a|al|hacia|para|hasta))?\s+(.+)$""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * "Llévame" is often transcribed as "llame" (usted form). Only that form,
     * and only when a place-like connector follows, becomes navigation:
     * "llama a mamá" (tú form) still belongs to the call path.
     */
    private val MISHEARD_NAV_PREFIX = Regex(
        """^(?:(?:oye|hey|hola|idupi|por favor|disculpa|me puedes|puedes|podr[ií]as|quiero que|quiero|necesito que|te pido que|hazme el favor de)[,\s]+)*""" +
            """llame\s+(?:al|a\s+la|a)\s+(.+)$""",
        RegexOption.IGNORE_CASE,
    )

    private val NAV_PREFIX_EN = Regex(
        """^(?:(?:hey|hi|hello|please)[,\s]+)*""" +
            """(?:take\s+me\s+to|navigate\s+to|give\s+me\s+directions\s+to)\s+(.+)$""",
        RegexOption.IGNORE_CASE,
    )

    private val TRAILING_POLITE = Regex("""\s+(?:por favor|please)\s*$""", RegexOption.IGNORE_CASE)

    fun match(prompt: String): IduCarNavVoiceCommand? {
        val cleaned = OfflineAssistantPolicy.normalize(prompt)
        if (cleaned in CANCEL_PHRASES) return IduCarNavVoiceCommand.Cancel
        val place = originalQuery(prompt) ?: return null
        return IduCarNavVoiceCommand.Navigate(place)
    }

    private fun originalQuery(prompt: String): String? {
        val trimmed = prompt.trim().trimStart('¿', '¡', '"', '\'', '-', ' ')
        val match = MISHEARD_NAV_PREFIX.find(trimmed)
            ?: NAV_PREFIX.find(trimmed)
            ?: NAV_PREFIX_EN.find(trimmed)
            ?: return null
        return match.groupValues[1]
            .trim()
            .trimEnd('.', '!', '?', ',', ';', ' ')
            .replace(TRAILING_POLITE, "")
            .trim()
            .takeIf { it.length >= 2 }
    }
}

/** Neutral Spanish wording for the own-route replies. */
internal object IduCarNavReplyPolicy {

    fun routeSummary(label: String, distanceMeters: Double, durationSeconds: Double): String {
        val kilometres = distanceMeters / 1000.0
        val kilometresText = if (kilometres >= 10.0) {
            kilometres.roundToInt().toString()
        } else {
            String.format(Locale.forLanguageTag("es"), "%.1f", kilometres)
        }
        val minutes = ceil(durationSeconds / 60.0).toInt().coerceAtLeast(1)
        return "Ruta a $label: $kilometresText km, $minutes min. Abriendo Waze."
    }

    /**
     * R8c: the geocoder missed, so the navigation app searches on its own.
     * Short enough for TTS while the app opens.
     */
    fun searchingInWaze(query: String): String = "Buscando $query en Waze."

    fun routeFailed(label: String): String = "No pude calcular la ruta a $label."

    /** Our own route failed, but Waze still navigates there on its own. */
    fun wazeOnly(label: String): String = "Abriendo Waze hacia $label."

    const val CANCELLED = "Navegación cancelada."
}
