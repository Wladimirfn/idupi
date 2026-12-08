package com.idupi.app.data.routines

import android.content.Context

/**
 * Persisted suggestion bookkeeping (task H1): the "Sugerencias de rutina"
 * switch, the caps/cooldowns and the dismissals. Small, private JSON so a
 * corrupt value never blocks the screen or the worker.
 */
class RoutineSuggestionStore(context: Context) {

    private val preferences = context.applicationContext
        .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun load(): RoutineSuggestionState =
        RoutineStateCodec.decode(preferences.getString(KEY_STATE, null))

    @Synchronized
    fun save(state: RoutineSuggestionState) {
        preferences.edit().putString(KEY_STATE, RoutineStateCodec.encode(state)).apply()
    }

    fun setEnabled(enabled: Boolean): RoutineSuggestionState = update { it.copy(enabled = enabled) }

    /** "No me sugieras esto" on a notification. */
    fun dismiss(kind: RoutineSuggestionKind, nowMillis: Long): RoutineSuggestionState =
        update { RoutineSuggestionPolicy.dismiss(it, kind, nowMillis) }

    private fun update(block: (RoutineSuggestionState) -> RoutineSuggestionState): RoutineSuggestionState {
        val next = block(load())
        save(next)
        return next
    }

    private companion object {
        const val PREFERENCES_NAME = "idupi_routines"
        const val KEY_STATE = "state"
    }
}
