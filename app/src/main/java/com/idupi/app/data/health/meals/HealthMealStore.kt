package com.idupi.app.data.health.meals

import android.content.Context

/**
 * Persisted food log (task D2) in private preferences. The list is capped at
 * [MAX_ENTRIES] (newest kept) so the JSON blob stays small. A corrupt value
 * loads as an empty log instead of blocking the screen.
 */
class HealthMealStore(context: Context) {

    private val preferences = context.applicationContext
        .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun load(): List<HealthMealEntry> =
        HealthMealCodec.decode(preferences.getString(KEY_ENTRIES, null))

    @Synchronized
    fun save(entries: List<HealthMealEntry>) {
        preferences.edit().putString(KEY_ENTRIES, HealthMealCodec.encode(entries)).apply()
    }

    @Synchronized
    fun add(entry: HealthMealEntry): List<HealthMealEntry> {
        val next = HealthMeals.sorted(load() + entry).take(MAX_ENTRIES)
        save(next)
        return next
    }

    @Synchronized
    fun update(entry: HealthMealEntry): List<HealthMealEntry> {
        val next = load().map { if (it.id == entry.id) entry else it }
        save(next)
        return next
    }

    @Synchronized
    fun remove(id: String): List<HealthMealEntry> {
        val next = load().filterNot { it.id == id }
        save(next)
        return next
    }

    private companion object {
        const val PREFERENCES_NAME = "idupi_health_meals"
        const val KEY_ENTRIES = "entries"
        const val MAX_ENTRIES = 300
    }
}
