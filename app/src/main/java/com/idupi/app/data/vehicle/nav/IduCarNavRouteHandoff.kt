package com.idupi.app.data.vehicle.nav

/**
 * R7d/R7e hand-off from the on-device assistant to the own route.
 *
 * When the PC is unreachable, the local model may answer exactly
 * `RUTA: <lugar>`. The cockpit intercepts that line and starts the route
 * instead of reading it aloud. Pure parsing so the JVM tests can pin it.
 */
internal object IduCarNavRouteHandoff {

    const val PREFIX = "RUTA"

    /**
     * One extra system-instruction line for the car on-device prompt. It stays
     * short (under 400 characters) so it does not slow the small model, and it
     * carries a few destination examples plus a normal-answer example. Neutral
     * Spanish because it is model input, not an identifier.
     */
    const val SYSTEM_INSTRUCTION =
        "Si el usuario pide ir a un lugar, responde exactamente: RUTA: <lugar>. " +
            "Ejemplos: \"quiero ir a Osorno\" -> RUTA: Osorno; " +
            "\"llévame al mall\" -> RUTA: mall; " +
            "\"cómo llego a Temuco\" -> RUTA: Temuco; " +
            "\"qué hora es\" -> responde normalmente."

    private val LEADING_DECORATION = charArrayOf(
        ' ', '\t',
        '"', '\'', '«', '»', '“', '”', '‘', '’',
        '*', '-', '–', '—',
    )

    private val SEPARATORS = charArrayOf(':', '-', '–', '—')

    /**
     * Returns the destination when [reply] starts with the directive, or null
     * when it is a normal spoken answer. Only the first non-blank line counts,
     * so extra model chatter after it never becomes part of the destination.
     *
     * Accepts "RUTA:", "Ruta:", "RUTA -", leading whitespace and leading
     * quotes/bullets around the directive.
     */
    fun parse(reply: String): String? {
        val firstLine = reply.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            ?: return null
        val opened = firstLine.trimStart(*LEADING_DECORATION)
        if (!opened.startsWith(PREFIX, ignoreCase = true)) return null

        val rest = opened.substring(PREFIX.length).trimStart()
        if (rest.isEmpty() || rest[0] !in SEPARATORS) return null

        return rest.substring(1)
            .trim()
            .trimStart('-', ':', '–', '—', ' ')
            .trim('"', '\'', '«', '»', '*', '“', '”', '‘', '’')
            .trimEnd('.', '!', '?', ',', ';')
            .trim()
            .takeIf { it.length >= 2 }
    }
}
