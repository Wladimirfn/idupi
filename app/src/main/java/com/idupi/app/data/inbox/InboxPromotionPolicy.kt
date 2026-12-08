package com.idupi.app.data.inbox

import com.idupi.app.domain.model.InboxApp
import java.text.Normalizer
import java.util.Locale

/**
 * What the deterministic promotion detector reads. It never sees the full
 * Android notification, only the parsed capture, so it stays pure and JVM
 * testable.
 */
data class PromotionProbe(
    val text: String,
    val sender: String,
    val conversation: String,
    val app: String,
    val packageName: String = "",
    val isGroup: Boolean = false,
)

/**
 * Deterministic promotion detection for the owner's Spanish notifications
 * (B4).
 *
 * The detector only fires for app/business senders. A person writing "quedan 2
 * horas para la junta" in a 1:1 chat is never a promotion: urgency alone is
 * never enough, and a personal-looking sender disables the detector entirely
 * (the PC agent can still classify that message). A commercial urgency such as
 * "Consorcio: quedan 48 horas para contratar seguro de auto" has a business
 * sender, an urgency phrase and commercial vocabulary, so it is flagged before
 * the AI even sees it.
 */
object InboxPromotionPolicy {

    /**
     * Terms that are commercial by themselves: an offer, a discount, a
     * subscription or an explicit marketing label.
     */
    private val STRONG_TERMS = listOf(
        "oferta", "ofertas", "descuento", "descuentos", "dcto", "% dcto",
        "promocion", "promociones", "promo", "promos", "cupon", "cupones",
        "beneficio exclusivo", "beneficios exclusivos", "aprovecha", "aproveche",
        "imperdible", "ultima oportunidad", "ultimas unidades", "ultimos dias",
        "solo por hoy", "precio especial", "precios especiales", "2x1", "gratis",
        "sin costo", "cuotas sin interes", "financiacion", "suscripcion",
        "suscribete", "newsletter", "publicidad", "marketing", "valido hasta",
        "no te lo pierdas", "no te quedes sin", "renueva tu seguro",
    )

    /**
     * Commercial vocabulary that describes a product or service. On its own it
     * is normal conversation; combined with urgency it is an offer.
     */
    private val COMMERCIAL_TERMS = listOf(
        "seguro", "seguros", "contrata", "contratar", "contratacion", "cotiza",
        "cotizar", "cotizacion", "renueva", "renovar", "renovacion", "poliza",
        "cobertura", "membresia", "suscripcion", "compra", "comprar", "tienda",
        "credito", "prestamo", "tarjeta", "ahorra", "ahorro", "plan", "planes",
        "producto", "servicio", "servicios", "precio", "precios", "pago",
        "pagos", "tarifa", "tarifas", "bono", "bonos", "puntos", "rewards",
        "club", "premium", "upgrade", "instalacion", "mantencion", "reserva",
        "reservar",
    )

    /** Urgency/freshness phrasing. Never enough by itself. */
    private val URGENCY_TERMS = listOf(
        "quedan", "ultimo dia", "ultimos dias", "vence", "vencemos", "vencimiento",
        "antes de que", "antes del", "apurate", "apresurate", "solo hoy",
        "hoy mismo", "por tiempo limitado", "mientras dure", "agotarse",
        "se agota", "se acaba", "no esperes",
    )

    private val QUEDAN_PATTERN = Regex(
        "\\bquedan\\s+(?:pocas?\\s+|solo\\s+)?\\d+\\s+(?:horas?|dias?|semanas?|cupos?|unidades?)\\b",
    )

    private val NUMBER_PATTERN = Regex("^[\\s+()\\-\\d]{5,}$")

    /**
     * Words that mark a sender as an organization even when it is stored like
     * a contact name. The owner's building manager ("Consorcio"), a bank, an
     * insurer or a store must not pass as a person.
     */
    private val BUSINESS_MARKERS = listOf(
        "consorcio", "administracion", "administrador", "admin", "banco", "bancoestado",
        "estado", "seguro", "seguros", "aseguradora", "tienda", "store", "market",
        "supermercado", "oficial", "soporte", "servicio", "servicios", "notificaciones",
        "noticias", "info", "promo", "promociones", "ofertas", "club", "gimnasio",
        "colegio", "universidad", "instituto", "empresa", "consultora", "inmobiliaria",
        "clinica", "farmacia", "hotel", "aerolinea", "telecom", "internet", "energia",
        "municipalidad", "gobierno", "ministerio", "tributaria", "impuestos", "cobranza",
        "pagos", "facturacion", "entrega", "envio", "delivery", "reserva", "citas",
        "billetera", "fintech", "credito", "prestamo", "tarjeta", "suscripcion",
        "marketing", "ventas", "publicidad", "newsletter", "no-reply", "noreply",
    )

    /**
     * @return true when the capture is a promotion the owner must never be
     * alerted about. Deterministic false is not "not a promotion": the PC
     * classifier is the second opinion.
     */
    fun isPromotion(probe: PromotionProbe): Boolean {
        val text = fold(probe.text)
        if (text.isBlank()) return false
        // A group is people talking; commercial urgency there is not enough
        // evidence and the owner can silence the group instead.
        if (probe.isGroup) return false
        if (senderLooksPersonal(probe)) return false

        if (strongPatterns.any { it.containsMatchIn(text) }) return true
        val urgency = urgencyPatterns.any { it.containsMatchIn(text) } ||
            QUEDAN_PATTERN.containsMatchIn(text)
        if (!urgency) return false
        return commercialPatterns.any { it.containsMatchIn(text) }
    }

    /**
     * A 1:1 sender that looks like a person: a name, not a phone number, with
     * no organization marker. Mail from an unknown address is treated as a
     * person unless it carries one of those markers, which keeps a friend's
     * plain urgency from becoming a promotion.
     */
    fun senderLooksPersonal(probe: PromotionProbe): Boolean {
        if (probe.isGroup) return true
        val app = InboxApp.fromId(probe.app) ?: InboxApp.fromPackageName(probe.packageName)
        val sender = probe.sender.trim()
        val conversation = probe.conversation.trim()
        val raw = sender.ifBlank { conversation }
        if (raw.isBlank()) return false
        val folded = fold(raw)
        if (sender.isNotBlank() && NUMBER_PATTERN.matches(sender)) return false
        if (containsTerm(folded, businessPatterns)) return false
        // A marketing address inside a mail title is a business even when the
        // display name looks human.
        if (app?.isMail == true && (folded.contains("@") || folded.contains("no-reply"))) {
            return !containsTerm(folded, businessPatterns)
        }
        return true
    }

    /** Precompiled so one capture does not build dozens of regexes. */
    private val strongPatterns = STRONG_TERMS.map(::termPattern)
    private val commercialPatterns = COMMERCIAL_TERMS.map(::termPattern)
    private val urgencyPatterns = URGENCY_TERMS.map(::termPattern)
    private val businessPatterns = BUSINESS_MARKERS.map(::termPattern)

    private fun termPattern(term: String): Regex =
        Regex("(?<![\\p{L}\\p{N}])${Regex.escape(fold(term))}(?![\\p{L}\\p{N}])")

    private fun containsTerm(foldedText: String, patterns: List<Regex>): Boolean =
        patterns.any { it.containsMatchIn(foldedText) }

    /** Lowercase, accent-free text so "seguro" matches "següro"/"SEGURO". */
    internal fun fold(raw: String): String {
        val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("\\p{M}+"), "")
            .replace('\u00A0', ' ')
            .lowercase(Locale.ROOT)
            .trim()
    }
}
