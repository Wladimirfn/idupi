package com.idupi.app.data.health.nudge

import android.content.Context

/**
 * Persisted nudge bookkeeping (task D1): the "Recordatorios de salud" switch
 * and the last-ask timestamps. Small, private JSON via [HealthNudgeStateCodec]
 * so a corrupt value never blocks the Salud screen or the worker.
 */
class HealthNudgeStore(context: Context) {

    private val preferences = context.applicationContext
        .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun load(): HealthNudgeState =
        HealthNudgeStateCodec.decode(preferences.getString(KEY_STATE, null))

    @Synchronized
    fun save(state: HealthNudgeState) {
        preferences.edit().putString(KEY_STATE, HealthNudgeStateCodec.encode(state)).apply()
    }

    fun setEnabled(enabled: Boolean): HealthNudgeState = update { it.copy(enabled = enabled) }

    private fun update(block: (HealthNudgeState) -> HealthNudgeState): HealthNudgeState {
        val next = block(load())
        save(next)
        return next
    }

    private companion object {
        const val PREFERENCES_NAME = "idupi_health_nudge"
        const val KEY_STATE = "state"
    }
}
