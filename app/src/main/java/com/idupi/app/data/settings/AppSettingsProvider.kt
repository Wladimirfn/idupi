package com.idupi.app.data.settings

import com.idupi.app.data.IduPiClientProvider
import kotlinx.coroutines.CoroutineScope

/**
 * Process-wide [AppSettingsSync] holder (desk-phone parity P3).
 *
 * Production installs it from `IduPiApp.onCreate`, so every ViewModel, the
 * bubble service and the settings screen read the same stream. JVM tests never
 * install it, which keeps the provider out of their way: consumers treat a null
 * value as "no server sync available" and fall back to DataStore only.
 */
object AppSettingsProvider {

    @Volatile
    private var instance: AppSettingsSync? = null

    /** Installs and starts the sync once per process. */
    fun start(scope: CoroutineScope): AppSettingsSync {
        instance?.let { return it }
        val created = AppSettingsSync(IduPiClientProvider, SettingsProvider.repository)
        instance = created
        created.start(scope)
        return created
    }

    /** Null before [start] (tests, or a process without an Application hook). */
    fun getOrNull(): AppSettingsSync? = instance

    /** The server terminal default, or null when no settings body is known. */
    fun terminalAgentId(): String? = instance?.settings?.value?.terminalAgentIdOrNull()

    internal fun resetForTests() {
        instance = null
    }
}
