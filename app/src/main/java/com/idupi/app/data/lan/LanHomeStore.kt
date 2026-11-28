package com.idupi.app.data.lan

import android.content.Context

/**
 * Persisted home labels (home-control T2): room/nickname per device, the room
 * list and the default device per kind per room. Preferences JSON, app-private;
 * a corrupt value reads as the defaults.
 */
class LanHomeStore(context: Context) {

    private val preferences = context.applicationContext
        .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun load(): LanHomeState =
        LanHomeCodec.decode(preferences.getString(KEY_STATE, null))

    @Synchronized
    fun save(state: LanHomeState) {
        preferences.edit().putString(KEY_STATE, LanHomeCodec.encode(state)).apply()
    }

    private companion object {
        const val PREFERENCES_NAME = "idupi_lan_home"
        const val KEY_STATE = "state"
    }
}
