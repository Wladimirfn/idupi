package com.idupi.app.data.phone.guardian

import android.content.Context

/**
 * Persisted guardian state (phone-guardian T2): the off-by-default switch, the
 * watch list and the last pass report. Small, private and JSON so a corrupt
 * value never blocks Ajustes.
 */
class GuardianStore(context: Context) {

    private val preferences = context.applicationContext
        .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun load(): GuardianState =
        GuardianStateCodec.decode(preferences.getString(KEY_STATE, null))

    @Synchronized
    fun save(state: GuardianState) {
        preferences.edit().putString(KEY_STATE, GuardianStateCodec.encode(state)).apply()
    }

    fun setEnabled(enabled: Boolean): GuardianState = update { it.copy(enabled = enabled) }

    fun add(
        packageName: String,
        level: GuardianLevel,
        source: GuardianSource,
        atMillis: Long = System.currentTimeMillis(),
    ): GuardianState = update { state ->
        val clean = packageName.trim()
        if (clean.isEmpty()) return@update state
        val existing = state.entries.firstOrNull { it.packageName == clean }
        val entry = if (existing == null) {
            GuardianEntry(
                packageName = clean,
                level = level,
                addedAtMillis = atMillis,
                source = source,
            )
        } else {
            existing.copy(level = level, source = source)
        }
        val entries = (state.entries.filterNot { it.packageName == clean } + entry)
            .take(GuardianStateCodec.MAX_ENTRIES)
        state.copy(entries = entries)
    }

    fun setLevel(packageName: String, level: GuardianLevel): GuardianState =
        update { state ->
            state.copy(
                entries = state.entries.map {
                    if (it.packageName == packageName) it.copy(level = level) else it
                }
            )
        }

    /**
     * Records the pre-restriction state exactly once: a later pass or a manual
     * run never overwrites what the phone had before IDUPI touched it.
     */
    fun setOriginal(packageName: String, original: GuardianOriginal): GuardianState =
        update { state ->
            state.copy(
                entries = state.entries.map {
                    if (it.packageName == packageName && it.original == null) {
                        it.copy(original = original)
                    } else {
                        it
                    }
                }
            )
        }

    fun remove(packageName: String): GuardianState = update { state ->
        state.copy(entries = state.entries.filterNot { it.packageName == packageName })
    }

    fun saveReport(report: GuardianReport): GuardianState =
        update { it.copy(lastReport = report) }

    fun markScreenOffPass(atMillis: Long): GuardianState =
        update { it.copy(lastScreenOffPassAtMillis = atMillis) }

    private fun update(block: (GuardianState) -> GuardianState): GuardianState {
        val next = block(load())
        save(next)
        return next
    }

    private companion object {
        const val PREFERENCES_NAME = "idupi_guardian"
        const val KEY_STATE = "state"
    }
}
