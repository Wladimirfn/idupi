package com.idupi.app.data.health.meals

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * Strict-ish parser of the agent's meal reply (task D2).
 *
 * Preferred shape is a small JSON object with an approximate kcal range and
 * qualitative macros. When the reply is not that object (prose, a broken
 * object, or an object without a usable range) the whole reply becomes the
 * plain-text suggestion so the entry still shows something truthful. Null only
 * for an empty reply.
 */
object HealthMealEstimateParser {

    private const val MAX_TEXT = 400

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun parse(reply: String?): HealthMealEstimate? {
        val text = reply?.trim().orEmpty()
        if (text.isEmpty()) return null

        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start >= 0 && end > start) {
            parseJson(text.substring(start, end + 1))?.let { return it }
        }
        return HealthMealEstimate(suggestion = text.take(MAX_TEXT), plain = true)
    }

    private fun parseJson(raw: String): HealthMealEstimate? = runCatching {
        val obj = json.parseToJsonElement(raw).jsonObject
        val min = intOf(obj, "kcal_min", "kcalMin", "min", "kcal_estimadas_min")
        val max = intOf(obj, "kcal_max", "kcalMax", "max", "kcal_estimadas_max")
        val suggestion = stringOf(obj, "suggestion", "sugerencia", "consejo")

        if (min == null || max == null || min <= 0 || max < min) {
            if (suggestion.isBlank()) return@runCatching null
            return@runCatching HealthMealEstimate(
                suggestion = suggestion.take(MAX_TEXT),
                plain = true,
            )
        }

        HealthMealEstimate(
            kcalMin = min,
            kcalMax = max,
            protein = stringOf(obj, "protein", "proteina", "proteína", "proteinas"),
            carbs = stringOf(obj, "carbs", "carbohidratos", "carbos"),
            fat = stringOf(obj, "fat", "grasas", "grasa"),
            suggestion = suggestion,
            plain = false,
        )
    }.getOrNull()

    private fun intOf(obj: JsonObject, vararg keys: String): Int? {
        for (key in keys) {
            val value = obj[key] as? JsonPrimitive ?: continue
            if (!value.isString) {
                value.content.toIntOrNull()?.let { return it }
            } else {
                value.content.trim().toIntOrNull()?.let { return it }
            }
        }
        return null
    }

    private fun stringOf(obj: JsonObject, vararg keys: String): String {
        for (key in keys) {
            val value = obj[key] as? JsonPrimitive ?: continue
            if (!value.isString) continue
            val clean = value.content.trim()
            if (clean.isNotEmpty()) return clean
        }
        return ""
    }
}
