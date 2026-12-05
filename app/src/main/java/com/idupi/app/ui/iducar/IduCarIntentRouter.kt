package com.idupi.app.ui.iducar

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.idupi.app.data.car.CarAssistantCoordinator
import com.idupi.app.data.car.CarRouterSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * R9e: the structured meaning the AI decodes before any deterministic policy
 * runs. A routing decision never carries the driver's words back to the host.
 */
internal sealed interface IduCarIntent {
    data class Route(val destination: String) : IduCarIntent
    data object CancelRoute : IduCarIntent
    data class Command(val command: CarVoiceCommandIntent) : IduCarIntent
    data class Media(val command: WebMediaCommand) : IduCarIntent
    data object Briefing : IduCarIntent
    data object Assistant : IduCarIntent
}

/** R9e: one validated intent plus the model source that produced it. */
internal data class IduCarRoutedIntent(
    val intent: IduCarIntent,
    val source: CarRouterSource,
)

/**
 * R9e: AI-first routing for spoken and typed cockpit prompts.
 *
 * The router asks the AI for one strict JSON object, validates it against the
 * small intent enum, and returns null when anything is unknown, malformed or
 * late. Null means the host keeps its deterministic policies exactly as they
 * were, so a router failure never makes the car less capable.
 *
 * Logging is content-free by construction: only the intent name, the source
 * and the elapsed time. The words and the destination never reach logcat and
 * nothing is cached.
 */
internal object IduCarIntentRouter {

    private const val TAG = "IduCarVoice"

    /**
     * Routing must feel instant while driving, so it gets its own short budget
     * instead of the assistant's 90 s turn. After this the deterministic path
     * decides without waiting for a network round trip.
     *
     * R10g: the owner's 2.40 drive log (2026-12-05 09:58-10:02) shows the PC
     * router answering correctly in 3,938-4,025 ms and the old 4,000 ms budget
     * cutting 5 of 9 prompts off. 6,500 ms clears that observed tail while the
     * cockpit still falls back quickly when the PC is silent.
     */
    const val BUDGET_MS = 6_500L

    /** Extra line for the on-device model, which needs the output contract. */
    const val SYSTEM_INSTRUCTION =
        "Eres un enrutador de intenciones de un auto. Responde solo con un objeto JSON válido " +
            "y nada más: sin explicación, sin bloques de código."

    /** The existing command policy, keyed by its shared wire names. */
    private val COMMANDS: Map<String, CarVoiceCommandIntent> = listOf(
        CarVoiceCommandIntent.ToggleRecording,
        CarVoiceCommandIntent.ReadAlertsSummary,
        CarVoiceCommandIntent.VehicleBriefing,
    ).associateBy { it.wireName }

    private val MEDIA_ACTIONS: Map<String, WebMediaCommand> = linkedMapOf(
        "play" to WebMediaCommand.PLAY,
        "pause" to WebMediaCommand.PAUSE,
        "next" to WebMediaCommand.NEXT,
        "previous" to WebMediaCommand.PREVIOUS,
    )

    /** Wire names offered to the model; kept in the policy's declaration order. */
    val commandNames: List<String> get() = COMMANDS.keys.toList()

    /**
     * One strict router prompt. It lists the allowed intents with one example
     * shape each, tells the model to repair obvious speech-recognition errors,
     * and carries the driver's phrase last so the model has one job.
     */
    fun buildPrompt(spoken: String): String = buildString {
        appendLine("Eres el enrutador de comandos por voz de IDUCar, un auto.")
        appendLine("El conductor habla en español y el reconocimiento de voz puede equivocarse.")
        appendLine(
            "Corrige los errores evidentes de dictado: «llame al mall» significa «llévame al mall»; " +
                "«llama a mamá» es una llamada o un comando, nunca una ruta.",
        )
        appendLine("Elige UNA sola intención y responde únicamente con un objeto JSON, sin texto adicional.")
        appendLine()
        appendLine("Intenciones permitidas:")
        appendLine("""{"intent":"route","destination":"Presidente Ibáñez 2191, Puerto Montt"}""")
        appendLine("""{"intent":"cancel_route"}""")
        appendLine("""{"intent":"command","name":"<${commandNames.joinToString("|")}>"}""")
        appendLine("""{"intent":"media","action":"play|pause|next|previous"}""")
        appendLine("""{"intent":"briefing"}""")
        appendLine("""{"intent":"assistant"}""")
        appendLine()
        appendLine("Reglas:")
        appendLine("- route: el lugar completo, con calle y número si se dijo.")
        appendLine("- cancel_route: solo para cancelar o detener la navegación actual.")
        appendLine("- command: una acción del auto; name debe ser uno de los nombres listados.")
        appendLine("- command vehicle_briefing: estado, resumen o diagnóstico del auto.")
        appendLine("- media: solo play, pause, next o previous sobre el reproductor.")
        appendLine("- briefing: solo el resumen de alertas, notificaciones o mensajes; nunca el estado del auto.")
        appendLine("- assistant: cualquier pregunta general; el asistente normal la responde.")
        appendLine("Usa assistant cuando no sea ninguna de las anteriores.")
        appendLine()
        append("Frase del conductor: «").append(spoken.trim()).append('»')
    }

    /**
     * Parses and validates the model output.
     *
     * Tolerant about packaging (code fences, prose, an enclosing array) and
     * strict about meaning: the intent must be known and the fields it needs
     * must be a non-blank string. Anything else returns null.
     */
    fun parse(raw: String?): IduCarIntent? {
        val candidate = extractJsonObject(raw ?: return null) ?: return null
        val root = runCatching { Json.parseToJsonElement(candidate).jsonObject }.getOrNull()
            ?: return null
        return when (root.token("intent")?.lowercase()) {
            "route" -> root.token("destination")
                ?.takeIf { it.isNotBlank() }
                ?.let { IduCarIntent.Route(it.trim()) }

            "cancel_route" -> IduCarIntent.CancelRoute

            "command" -> COMMANDS[root.token("name")?.lowercase()]
                ?.let { IduCarIntent.Command(it) }

            "media" -> MEDIA_ACTIONS[root.token("action")?.lowercase()]
                ?.let { IduCarIntent.Media(it) }

            "briefing" -> IduCarIntent.Briefing

            "assistant" -> IduCarIntent.Assistant

            else -> null
        }
    }

    /**
     * The thin AI call: PC agent first, on-device model only when the owner
     * enabled it, and both inside [BUDGET_MS]. Returns null on every failure
     * and logs exactly one content-free line.
     */
    suspend fun route(context: Context, spoken: String): IduCarRoutedIntent? {
        val startedAt = SystemClock.elapsedRealtime()
        val text = withContext(Dispatchers.IO) {
            CarAssistantCoordinator.askRouterText(
                context = context,
                prompt = buildPrompt(spoken),
                systemInstruction = SYSTEM_INSTRUCTION,
                budgetMs = BUDGET_MS,
            )
        }
        val intent = text?.let { parse(it.text) }
        val source = text?.source ?: CarRouterSource.NONE
        Log.i(TAG, logLine(intent, source, SystemClock.elapsedRealtime() - startedAt))
        return intent?.let { IduCarRoutedIntent(it, source) }
    }

    /**
     * Log body: the intent (or fallback), the model source and elapsed
     * milliseconds. Never the words, never the destination.
     */
    fun logLine(intent: IduCarIntent?, source: CarRouterSource, elapsedMs: Long): String =
        "intent router: ${intentToken(intent)} source=${source.token} " +
            "elapsedMs=${elapsedMs.coerceAtLeast(0L)}"

    private fun intentToken(intent: IduCarIntent?): String = when (intent) {
        is IduCarIntent.Route -> "route"
        IduCarIntent.CancelRoute -> "cancel_route"
        is IduCarIntent.Command -> "command"
        is IduCarIntent.Media -> "media"
        IduCarIntent.Briefing -> "briefing"
        IduCarIntent.Assistant -> "assistant"
        null -> "fallback"
    }

    /** First balanced JSON object, ignoring braces inside string literals. */
    private fun extractJsonObject(raw: String): String? {
        val start = raw.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (index in start until raw.length) {
            val char = raw[index]
            if (inString) {
                when {
                    escaped -> escaped = false
                    char == '\\' -> escaped = true
                    char == '"' -> inString = false
                }
                continue
            }
            when (char) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return raw.substring(start, index + 1)
                }
            }
        }
        return null
    }

    /**
     * String value for [key]; numbers, objects and blanks do not qualify. The
     * key match ignores case because models occasionally title-case schema
     * fields, but the value itself is returned verbatim.
     */
    private fun JsonObject.token(key: String): String? {
        val element = this[key] ?: entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value
        return (element as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }
}
