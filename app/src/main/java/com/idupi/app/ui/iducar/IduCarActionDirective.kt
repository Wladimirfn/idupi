package com.idupi.app.ui.iducar

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * R10h: one action the driver asked for, decoded from the car agent's answer.
 *
 * It is the same vocabulary the R9e intent router used, now carried by the
 * single agent turn: route, cancel_route, a car command by its shared wire
 * name, a web media transport, or the alerts briefing.
 */
internal sealed interface IduCarAction {
    data class Route(val destination: String) : IduCarAction
    data object CancelRoute : IduCarAction
    data class Command(val command: CarVoiceCommandIntent) : IduCarAction
    data class Media(val command: WebMediaCommand) : IduCarAction
    data object Briefing : IduCarAction
}

/**
 * R10h: the `ACCION:` contract of the car agent turn.
 *
 * The car sends [SYSTEM_INSTRUCTION] with the PC turn. When the driver asked
 * for an action, the reply's first line is `ACCION: {json}` followed by an
 * optional short confirmation; otherwise it is a plain spoken answer. The
 * phone executes a valid directive and speaks only the remainder, so the raw
 * directive line is never read aloud, not even when it is invalid.
 *
 * Parsing is tolerant about packaging (case, bold markers, prose around the
 * object, code fences) and strict about meaning: an unknown intent, an unknown
 * command name, an invalid media action or a blank destination returns null
 * and the whole answer stays a plain spoken reply.
 */
internal object IduCarActionDirective {

    /** The literal the model must put at the start of the directive line. */
    const val MARKER = "ACCION:"

    private val MARKER_LINE = Regex(
        """^\s*(?:\*\*)?acci[oó]n\s*:\s*(?:\*\*)?\s*""",
        RegexOption.IGNORE_CASE,
    )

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

    /**
     * The contract appended to the car's PC turn. English, like the rest of the
     * phone prompt: the model follows the decoding rules more reliably, while
     * the spoken confirmation it may append stays in neutral Spanish.
     */
    val SYSTEM_INSTRUCTION: String = buildString {
        appendLine("Car action contract for this turn (IDUPI car assistant).")
        appendLine(
            "- If the driver asked for an action, the FIRST line of your answer must be exactly " +
                "`ACCION: <json>`: one JSON object on that line, nothing before it.",
        )
        appendLine("- Allowed actions, one object only:")
        appendLine("""  {"intent":"route","destination":"<full place, street and number when heard>"}""")
        appendLine("""  {"intent":"cancel_route"}""")
        appendLine("""  {"intent":"command","name":"<${COMMANDS.keys.joinToString("|")}>"}""")
        appendLine("""  {"intent":"media","action":"play|pause|next|previous"}""")
        appendLine("""  {"intent":"briefing"}""")
        appendLine(
            "- route navigates to the place; cancel_route stops the current navigation; command " +
                "runs the named car action (vehicle_briefing is the car status, never the alerts " +
                "summary); media is the web player transport; briefing is the alerts, " +
                "notifications or messages summary.",
        )
        appendLine(
            "- The phone executes the action for you; do not perform it yourself. After the " +
                "ACCION line you may add one short spoken confirmation in neutral Latin American " +
                "Spanish. The phone speaks only that confirmation, never the ACCION line.",
        )
        appendLine(
            "- If the request is a question or a conversation, do not emit an ACCION line: answer " +
                "normally with the spoken text only.",
        )
    }.trimEnd()

    /** The typed action in [raw], or null when there is no valid directive. */
    fun parse(raw: String?): IduCarAction? {
        val text = raw ?: return null
        val marker = findMarker(text) ?: return null
        val after = text.substring(marker.last + 1)
        val candidate = extractJsonObject(after) ?: return null
        val root = runCatching { Json.parseToJsonElement(candidate).jsonObject }.getOrNull()
            ?: return null
        return when (root.token("intent")?.lowercase()) {
            "route" -> root.token("destination")
                ?.takeIf { it.isNotBlank() }
                ?.let { IduCarAction.Route(it.trim()) }

            "cancel_route" -> IduCarAction.CancelRoute

            "command" -> COMMANDS[root.token("name")?.lowercase()]
                ?.let { IduCarAction.Command(it) }

            "media" -> MEDIA_ACTIONS[root.token("action")?.lowercase()]
                ?.let { IduCarAction.Media(it) }

            "briefing" -> IduCarAction.Briefing

            else -> null
        }
    }

    /**
     * The part of the answer that may be spoken: the directive line and its
     * JSON object removed, everything else kept. An `ACCION:` line is always
     * removed, valid or not, so the marker can never reach TTS. Null or blank
     * input answers "".
     */
    fun spokenRemainder(raw: String?): String {
        val text = raw ?: return ""
        val marker = findMarker(text) ?: return text.trim()
        val after = marker.last + 1
        val json = extractJsonObject(text.substring(after))
        val end = if (json != null) {
            val relative = text.substring(after).indexOf(json)
            if (relative >= 0) after + relative + json.length else lineEnd(text, after)
        } else {
            lineEnd(text, after)
        }
        val remainder = text.substring(0, marker.first) + " " + text.substring(end)
        return remainder
            .lines()
            .joinToString("\n") { it.trim() }
            .trim()
            .replace(Regex("""\n{2,}"""), "\n")
            .trim()
    }

    private fun findMarker(text: String): IntRange? {
        var start = 0
        while (start <= text.length) {
            val end = text.indexOf('\n', start).let { if (it < 0) text.length else it }
            val line = text.substring(start, end)
            val match = MARKER_LINE.find(line)
            if (match != null && match.range.first == 0) {
                return (start + match.range.first)..(start + match.range.last)
            }
            if (end >= text.length) return null
            start = end + 1
        }
        return null
    }

    private fun lineEnd(text: String, from: Int): Int =
        text.indexOf('\n', from).let { if (it < 0) text.length else it }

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
