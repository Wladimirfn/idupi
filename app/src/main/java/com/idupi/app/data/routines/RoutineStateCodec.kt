package com.idupi.app.data.routines

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * JSON codec of [RoutineSuggestionState] (task H1). Pure, so the JVM tests
 * cover the round trip and the legacy load: a missing blob, an empty string,
 * old keys or a corrupt value all decode to the safe defaults (suggestions ON,
 * no timestamps) instead of throwing.
 */
object RoutineStateCodec {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(state: RoutineSuggestionState): String =
        json.encodeToString<RoutineSuggestionState>(state)

    fun decode(raw: String?): RoutineSuggestionState {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return RoutineSuggestionState()
        return runCatching { json.decodeFromString<RoutineSuggestionState>(text) }
            .getOrDefault(RoutineSuggestionState())
    }
}
