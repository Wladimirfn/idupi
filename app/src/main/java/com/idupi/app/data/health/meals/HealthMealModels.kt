package com.idupi.app.data.health.meals

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.Serializable

/**
 * Food log read models (task D2): one locally persisted meal entry, the meal
 * type inferred from the hour, and the optional AI estimate.
 *
 * `mealType` is stored as its stable token, not the enum name, so a future
 * type or an old blob still decodes. Everything here is plain Kotlin.
 */
enum class MealType(val token: String, val label: String) {
    BREAKFAST("desayuno", "Desayuno"),
    LUNCH("almuerzo", "Almuerzo"),
    ONCE("once", "Once"),
    DINNER("cena", "Cena"),
    SNACK("snack", "Snack");

    companion object {
        /**
         * Owner-local hour to meal type: 05-10 desayuno, 11-14 almuerzo,
         * 15-18 once, 19-21 cena, everything else snack.
         */
        fun infer(hour: Int): MealType = when (hour.coerceIn(0, 23)) {
            in 5..10 -> BREAKFAST
            in 11..14 -> LUNCH
            in 15..18 -> ONCE
            in 19..21 -> DINNER
            else -> SNACK
        }

        fun fromToken(token: String?, fallbackHour: Int = 12): MealType =
            entries.firstOrNull { it.token == token } ?: infer(fallbackHour)
    }
}

/** The agent's approximate, non-medical estimate of one meal. */
@Serializable
data class HealthMealEstimate(
    val kcalMin: Int? = null,
    val kcalMax: Int? = null,
    val protein: String = "",
    val carbs: String = "",
    val fat: String = "",
    val suggestion: String = "",
    /** True when the reply was plain text, not the strict JSON shape. */
    val plain: Boolean = false,
) {
    val hasRange: Boolean get() = kcalMin != null && kcalMax != null

    /** "800-1100 kcal aprox."; null when there is no range. */
    fun rangeLabel(): String? {
        val min = kcalMin ?: return null
        val max = kcalMax ?: return null
        return "$min-$max kcal aprox."
    }

    /** One compact line for the list: range plus qualitative macros. */
    fun summaryLabel(): String {
        val parts = mutableListOf<String>()
        rangeLabel()?.let { parts += it }
        val macros = listOfNotNull(
            protein.takeIf { it.isNotBlank() }?.let { "proteína $it" },
            carbs.takeIf { it.isNotBlank() }?.let { "carbos $it" },
            fat.takeIf { it.isNotBlank() }?.let { "grasas $it" },
        )
        if (macros.isNotEmpty()) parts += macros.joinToString(", ")
        return parts.joinToString(" · ")
    }
}

@Serializable
data class HealthMealEntry(
    val id: String,
    val atMillis: Long,
    /** [MealType.token]; a missing value is inferred from [atMillis]. */
    val mealType: String = "",
    val text: String = "",
    val photoPath: String? = null,
    val estimate: HealthMealEstimate? = null,
) {
    fun type(zone: ZoneId = ZoneId.systemDefault()): MealType {
        val hour = Instant.ofEpochMilli(atMillis).atZone(zone).hour
        return MealType.fromToken(mealType, hour)
    }
}

/** "Hoy" card line: how many meals and the estimated kcal range total. */
data class HealthMealDaySummary(
    val count: Int,
    val kcalMin: Int?,
    val kcalMax: Int?,
) {
    val hasEstimate: Boolean get() = kcalMin != null && kcalMax != null

    fun line(): String? {
        if (count == 0) return null
        val meals = if (count == 1) "1 comida" else "$count comidas"
        val range = if (kcalMin != null && kcalMax != null) {
            " · $kcalMin-$kcalMax kcal aprox."
        } else {
            ""
        }
        return "$meals$range"
    }
}

object HealthMeals {

    fun dayKey(atMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(atMillis).atZone(zone).toLocalDate().toString()

    fun today(
        entries: List<HealthMealEntry>,
        todayKey: String,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<HealthMealEntry> =
        entries.filter { dayKey(it.atMillis, zone) == todayKey }
            .sortedByDescending { it.atMillis }

    fun daySummary(
        entries: List<HealthMealEntry>,
        todayKey: String,
        zone: ZoneId = ZoneId.systemDefault(),
    ): HealthMealDaySummary {
        val today = today(entries, todayKey, zone)
        val mins = today.mapNotNull { it.estimate?.kcalMin }
        val maxes = today.mapNotNull { it.estimate?.kcalMax }
        return HealthMealDaySummary(
            count = today.size,
            kcalMin = mins.takeIf { it.isNotEmpty() }?.sum(),
            kcalMax = maxes.takeIf { it.isNotEmpty() }?.sum(),
        )
    }

    fun dateLabel(atMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val time = Instant.ofEpochMilli(atMillis).atZone(zone)
        return String.format(java.util.Locale.US, "%02d:%02d", time.hour, time.minute)
    }

    fun sorted(entries: List<HealthMealEntry>): List<HealthMealEntry> =
        entries.sortedByDescending { it.atMillis }

    fun dateKeyOf(date: LocalDate): String = date.toString()
}
