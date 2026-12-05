package com.idupi.app.data.health.nudge

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * JSON codec of [HealthNudgeState] (task D1).
 *
 * Pure so the JVM tests cover both the round trip and the legacy load: a
 * missing blob, an empty string, old keys or a corrupt value all decode to the
 * safe defaults (reminders ON, no timestamps) instead of throwing.
 */
object HealthNudgeStateCodec {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(state: HealthNudgeState): String =
        json.encodeToString<HealthNudgeState>(state)

    fun decode(raw: String?): HealthNudgeState {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return HealthNudgeState()
        return runCatching { json.decodeFromString<HealthNudgeState>(text) }
            .getOrDefault(HealthNudgeState())
    }
}
