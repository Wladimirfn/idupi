package com.idupi.app.data.vehicle.nav

import com.idupi.app.data.phone.offline.OfflineAssistantIntent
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
 * Pure routing decision for the cockpit voice hook. "llévame a X" is already
 * parsed by [OfflineAssistantPolicy]; this layer adds the local navigation
 * cancellation phrases and keeps the decision testable without Android.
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
     * Same navigation markers the offline parser knows, but run over the raw
     * prompt so the destination keeps the owner's capitalisation and accents
     * for the reply and the geocoder.
     */
    private val NAV_PREFIX = Regex(
        """^(?:(?:oye|hey|hola|por favor|disculpa|me puedes|puedes|podr[ií]as|quiero que|necesito que|te pido que|hazme el favor de)[,\s]+)*""" +
            """(?:dame indicaciones para ir|dame indicaciones para|dame indicaciones a|""" +
            """indicaciones para ir|indicaciones para|indicaciones a|""" +
            """c[oó]mo llegar|c[oó]mo llego|ll[eé]vame|llevarme|ruta a|ruta hacia|ruta para|""" +
            """navega a|navegar a|gu[ií]ame a)\s+(?:a\s+|al\s+|a la\s+|hasta\s+)?(.+)$""",
        RegexOption.IGNORE_CASE,
    )

    private val TRAILING_POR_FAVOR = Regex("""\s+por favor\s*$""", RegexOption.IGNORE_CASE)

    fun match(prompt: String): IduCarNavVoiceCommand? {
        val cleaned = OfflineAssistantPolicy.normalize(prompt)
        if (cleaned in CANCEL_PHRASES) return IduCarNavVoiceCommand.Cancel

        val intent = OfflineAssistantPolicy.match(prompt)
        if (intent is OfflineAssistantIntent.OpenMaps && intent.navigate) {
            val parsed = intent.query?.trim().orEmpty()
            if (parsed.length < 2) return null
            val original = originalQuery(prompt)
                ?.takeIf { OfflineAssistantPolicy.normalize(it) == OfflineAssistantPolicy.normalize(parsed) }
            return IduCarNavVoiceCommand.Navigate(original ?: parsed)
        }
        return null
    }

    private fun originalQuery(prompt: String): String? {
        val match = NAV_PREFIX.find(prompt.trim()) ?: return null
        return match.groupValues[1]
            .trim()
            .trimEnd('.', '!', '?', ',', ' ')
            .replace(TRAILING_POR_FAVOR, "")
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

    fun notFound(query: String): String = "No encontré $query."

    fun routeFailed(label: String): String = "No pude calcular la ruta a $label."

    const val CANCELLED = "Navegación cancelada."
}
