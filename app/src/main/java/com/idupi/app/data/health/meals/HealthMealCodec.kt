package com.idupi.app.data.health.meals

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * JSON codec of the local food log (task D2).
 *
 * Pure so the JVM tests cover both the round trip and the legacy load: an
 * absent blob, an empty string, an unknown field or a missing field all decode
 * to safe defaults instead of throwing. Entries with no `mealType` keep an
 * empty token and [HealthMealEntry.type] infers it from the hour.
 */
object HealthMealCodec {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(entries: List<HealthMealEntry>): String =
        json.encodeToString<List<HealthMealEntry>>(entries)

    fun decode(raw: String?): List<HealthMealEntry> {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return emptyList()
        return runCatching { json.decodeFromString<List<HealthMealEntry>>(text) }
            .getOrDefault(emptyList())
    }
}
