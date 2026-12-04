package com.idupi.app.data.vehicle.nav

/**
 * R7d hand-off from the on-device assistant to the own route.
 *
 * When the PC is unreachable, the local model may answer exactly
 * `RUTA: <lugar>`. The cockpit intercepts that line and starts the route
 * instead of reading it aloud. Pure parsing so the JVM tests can pin it.
 */
internal object IduCarNavRouteHandoff {

    const val PREFIX = "RUTA:"

    /**
     * One extra system-instruction line for the car on-device prompt. Kept in
     * neutral Spanish because it is model input, not an identifier.
     */
    const val SYSTEM_INSTRUCTION =
        "Si el usuario pide ir a un lugar, responde exactamente: RUTA: <lugar>."

    /**
     * Returns the destination when [reply] starts with the directive, or null
     * when it is a normal spoken answer. Only the first non-blank line counts,
     * so extra model chatter after it never becomes part of the destination.
     */
    fun parse(reply: String): String? {
        val firstLine = reply.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            ?: return null
        if (!firstLine.startsWith(PREFIX, ignoreCase = true)) return null
        return firstLine.substring(PREFIX.length)
            .trim()
            .trim('"', '\'', '«', '»', '*')
            .trimStart('-', ':', ' ')
            .trimEnd('.', '!', '?', ',', ';')
            .trim()
            .takeIf { it.length >= 2 }
    }
}
