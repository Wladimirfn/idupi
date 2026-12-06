package com.idupi.app.data.settings

import android.util.Log
import com.idupi.app.data.remote.IduPiHttpException
import com.idupi.app.domain.model.AppAgentBindingPartial
import com.idupi.app.domain.model.AppAgentCatalog
import com.idupi.app.domain.model.AppAgentPartial
import com.idupi.app.domain.model.AppAgentSettings
import com.idupi.app.domain.model.AppSettings
import com.idupi.app.domain.model.AppSettingsPartial
import com.idupi.app.domain.model.AppTheme
import com.idupi.app.domain.model.AppThemePartial
import com.idupi.app.domain.model.TerminalAgentPreferences
import com.idupi.app.domain.model.ThemeMode
import com.idupi.app.domain.model.ThemePreset
import com.idupi.app.domain.model.ThemeSettings
import com.idupi.app.domain.model.mergedWith
import com.idupi.app.domain.model.shouldRefetchCatalog
import com.idupi.app.domain.model.toAppTheme
import com.idupi.app.domain.model.toAppThemeColors
import com.idupi.app.domain.model.toThemeColors
import com.idupi.app.domain.model.toThemeSettings
import com.idupi.app.domain.repository.IduPiClientSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

/**
 * Server-authoritative settings sync (desk-phone parity P3).
 *
 * The server owns the theme and the agent choices; DataStore is the offline
 * cache. On connect the first `settings` frame is applied locally. A theme or
 * agent change is applied optimistically and pushed with the last known
 * revision:
 *
 * - success: the returned body (new revision) becomes the local state;
 * - unreachable: the optimistic value stays and the merged patch is queued,
 *   then pushed when the stream reconnects;
 * - 409: the body is fetched again and the same patch is retried once against
 *   the fresh revision;
 * - any other rejection: the optimistic value is rolled back.
 *
 * Injected [clientSource] and [repository] keep this testable on the JVM: no
 * Android type is touched here, and no setting value ever reaches the log.
 *
 * ## Theme-loss guard (R11)
 *
 * Installing 2.44/2.45 erased the owner's CUSTOM colours: the server's
 * `app-settings.json` was brand new (revision 0) and the first frame applied
 * its factory defaults over the local DataStore theme. Two deterministic rules
 * prevent it from happening again:
 *
 * 1. **Revision 0 is never authoritative.** A body at revision 0 has never
 *    been written by a client, so it only holds the server's factory defaults.
 *    When the local theme or agent is non-default, the local values are PUT
 *    instead of applied (first-sync seeding), and the phone records the seeding
 *    in DataStore. The rule reads the revision itself rather than the recorded
 *    flag, so a later server wipe is protected too.
 * 2. **A non-CUSTOM theme never carries the custom palette.** When the server
 *    mode is DARK or LIGHT, its `custom` block is whatever the server last
 *    stored (factory defaults on a fresh server). The local custom colours are
 *    kept, so the owner's last CUSTOM palette survives switching modes, and
 *    switching back to CUSTOM pushes that palette so the server cannot answer
 *    with its factory block.
 */
class AppSettingsSync(
    private val clientSource: IduPiClientSource,
    private val repository: SettingsRepository,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {

    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    /** Loading, transient read failure, or a missing route on an older server. */
    private val _catalogReadState = MutableStateFlow(AgentCatalogReadState())
    val catalogReadState: StateFlow<AgentCatalogReadState> = _catalogReadState.asStateFlow()

    /** True while the last push could not reach the server and is queued. */
    private val _offline = MutableStateFlow(false)
    val offline: StateFlow<Boolean> = _offline.asStateFlow()

    /** Neutral copy for a server rejection; null when the last write landed. */
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val mutex = Mutex()
    private val catalogMutex = Mutex()
    private var revision: Int? = null
    private var lastSeenCatalogRevision: Int? = null
    private var fetchedCatalogRevision: Int? = null
    private var fetchedCatalogs: Map<String, AppAgentCatalog>? = null
    private var lifecycleScope: CoroutineScope? = null
    private var pending: AppSettingsPartial? = null
    private var started = false

    /** Starts the cache load and the settings stream once per process. */
    fun start(scope: CoroutineScope) {
        if (started) return
        started = true
        lifecycleScope = scope
        scope.launch {
            loadCache()
            retryAgentCatalog()
            // The client stream recovers from network drops on its own; it
            // ends only when the server refuses the request (for example an
            // empty token before MainActivity applies the saved profile). A
            // slow outer retry lets the sync come back after reconfiguration
            // instead of staying dead for the life of the process.
            while (true) {
                try {
                    clientSource.client.appSettingsFlow().collect { server ->
                        onServerSettings(server)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (ended: Exception) {
                    Log.w(TAG, "settings stream ended kind=${ended.javaClass.simpleName}")
                }
                delay(STREAM_RETRY_MS)
            }
        }
    }

    suspend fun updateTheme(patch: AppThemePartial) {
        mutate(theme = patch, agent = null)
    }

    suspend fun updateAgent(patch: AppAgentPartial) {
        mutate(theme = null, agent = patch)
    }

    fun retryAgentCatalog() {
        lifecycleScope?.launch { refreshAgentCatalog() }
    }

    /** Refetches the full catalog without touching settings or the theme palette. */
    internal suspend fun refreshAgentCatalog() = catalogMutex.withLock {
        _catalogReadState.update { it.copy(loading = true, errorAgentId = null) }
        try {
            val response = clientSource.client.getAgentCatalog()
            mutex.withLock {
                val catalogs = response.agents.associateBy { it.id }
                fetchedCatalogs = catalogs
                fetchedCatalogRevision = response.catalogRevision
                    ?: fetchedCatalogRevision
                    ?: lastSeenCatalogRevision
                response.catalogRevision?.let { next ->
                    val previous = lastSeenCatalogRevision
                    if (previous == null || next > previous) lastSeenCatalogRevision = next
                }
                _settings.update {
                    it.copy(
                        catalogRevision = fetchedCatalogRevision,
                        options = it.options.copy(agentCatalogs = catalogs),
                    )
                }
                repository.setAppSettingsCache(
                    json.encodeToString(AppSettings.serializer(), _settings.value),
                )
            }
            _catalogReadState.value = AgentCatalogReadState(loading = false)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (rejected: IduPiHttpException) {
            if (rejected.statusCode == NOT_FOUND) {
                // Older servers keep the legacy options and legacy agent PUT.
                _catalogReadState.value = AgentCatalogReadState(
                    loading = false,
                    unsupported = true,
                )
            } else {
                markCatalogReadError(rejected.javaClass.simpleName)
            }
        } catch (offline: Exception) {
            markCatalogReadError(offline.javaClass.simpleName)
        }
    }

    private fun markCatalogReadError(kind: String) {
        Log.w(TAG, "agent catalog read failed kind=$kind")
        _catalogReadState.value = AgentCatalogReadState(
            loading = false,
            errorAgentId = _settings.value.agent.terminalAgentId,
        )
    }

    fun clearError() {
        _error.value = null
    }

    private suspend fun loadCache() {
        mutex.withLock {
            val raw = try {
                repository.appSettingsCache.first()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ""
            }
            val cached = raw.takeIf { it.isNotBlank() }?.let { text ->
                try {
                    json.decodeFromString(AppSettings.serializer(), text)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            }
            if (cached != null) {
                revision = cached.revision
                lastSeenCatalogRevision = cached.catalogRevision
                _settings.value = cached
            } else {
                val theme = try {
                    repository.themeSettings.first()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    ThemeSettings()
                }
                _settings.value = AppSettings(theme = theme.toAppTheme())
            }
        }
    }

    private suspend fun onServerSettings(server: AppSettings) {
        val refetch = mutex.withLock {
            val refetch = shouldRefetchCatalog(lastSeenCatalogRevision, server.catalogRevision)
            server.catalogRevision?.let { next ->
                val previous = lastSeenCatalogRevision
                if (previous == null || next > previous) lastSeenCatalogRevision = next
            }
            _offline.value = false
            revision = server.revision
            if (pending == null) {
                if (adoptLocalFirstLocked(server)) return@withLock refetch
                applyServerLocked(server)
                return@withLock refetch
            }
            // Keep the optimistic local values, adopt the server's options and
            // try to flush the queued patch against the fresh revision.
            val incoming = withFreshestCatalog(server)
            _settings.update {
                it.copy(
                    catalogRevision = incoming.catalogRevision,
                    options = incoming.options,
                )
            }
            if (pushLocked() == PushResult.REJECTED) {
                pending = null
                applyServerLocked(server)
            }
            refetch
        }
        if (refetch) retryAgentCatalog()
    }

    /** A catalog GET is newer than an options snapshot at the same or older revision. */
    private fun withFreshestCatalog(server: AppSettings): AppSettings {
        val fetchedRevision = fetchedCatalogRevision ?: return server
        if (server.catalogRevision != null && server.catalogRevision > fetchedRevision) return server
        val catalogs = fetchedCatalogs ?: return server.copy(catalogRevision = fetchedRevision)
        return server.copy(
            catalogRevision = fetchedRevision,
            options = server.options.copy(agentCatalogs = catalogs),
        )
    }

    private suspend fun mutate(theme: AppThemePartial?, agent: AppAgentPartial?) {
        mutex.withLock {
            val themeBefore = theme?.let { currentTheme() }
            val agentBefore = _settings.value.agent
            val pendingBefore = pending

            // R11 rule 2b: switching to CUSTOM sends the phone's palette with
            // it, so the server can never answer the request with its factory
            // custom block and overwrite the last colours the owner picked.
            val effectiveTheme = theme?.let { patch ->
                if (patch.mode == ThemeMode.CUSTOM.name &&
                    patch.custom == null &&
                    themeBefore != null
                ) {
                    patch.copy(custom = themeBefore.custom.toAppThemeColors())
                } else {
                    patch
                }
            }

            if (effectiveTheme != null && themeBefore != null) {
                repository.setThemeSettings(themeBefore.mergedWith(effectiveTheme))
                _settings.update { it.copy(theme = it.theme.mergedWith(effectiveTheme)) }
            }
            if (agent != null) {
                _settings.update { it.copy(agent = it.agent.mergedWith(agent)) }
            }

            pending = mergePending(
                pendingBefore,
                AppSettingsPartial(theme = effectiveTheme, agent = agent),
            )
            // While the stream is down every tap must stay instant: the local
            // value is already applied and the queued patch goes out when the
            // settings stream reconnects.
            if (_offline.value) return@withLock
            when (pushLocked()) {
                PushResult.PUSHED, PushResult.QUEUED -> Unit
                PushResult.REJECTED -> {
                    pending = pendingBefore
                    if (theme != null && themeBefore != null) {
                        repository.setThemeSettings(themeBefore)
                        _settings.update { it.copy(theme = themeBefore.toAppTheme()) }
                    }
                    if (agent != null) {
                        _settings.update { it.copy(agent = agentBefore) }
                    }
                    _error.value = MESSAGE_SAVE_FAILED
                }
            }
        }
    }

    private suspend fun currentTheme(): ThemeSettings = try {
        repository.themeSettings.first()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        _settings.value.theme.toThemeSettings()
    }

    private suspend fun currentAgentPreferences(): TerminalAgentPreferences = try {
        repository.terminalAgentPreferences.first()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        TerminalAgentPreferences()
    }

    /**
     * R11 rule 1: a body at revision 0 was never written by a client, so its
     * theme and agent are the server's factory defaults and say nothing about
     * this phone. When the local choices are non-default, the phone PUTs them
     * (first-sync seeding) instead of pulling the defaults.
     *
     * Returns true when the frame was handled locally and must not be applied.
     * The check reads the revision rather than the DataStore seeding flag, so
     * the same rule protects a later server wipe. A queued or rejected seed
     * keeps the local values either way; a rejection is retried on the next
     * frame instead of overwriting the palette.
     */
    private suspend fun adoptLocalFirstLocked(server: AppSettings): Boolean {
        if (server.revision != 0) return false
        // Only the theme decides this guard: a client never wrote here, so a
        // factory-default theme carries no palette. The agent is seeded too,
        // but only when the server is still on its factory agent as well.
        if (server.theme != AppTheme()) return false

        val localTheme = currentTheme()
        val localAgent = currentAgentPreferences()
        val themePatch = localTheme.takeIf { it != ThemeSettings() }?.let { theme ->
            val wire = theme.toAppTheme()
            AppThemePartial(mode = wire.mode, preset = wire.preset, custom = wire.custom)
        }
        val agentPatch = localAgent.defaultAgentId
            .takeIf {
                server.agent == AppAgentSettings() &&
                    it.isNotBlank() &&
                    it != AppAgentSettings().terminalAgentId
            }
            ?.let { id -> AppAgentPartial(terminalAgentId = id) }
        if (themePatch == null && agentPatch == null) return false

        pending = AppSettingsPartial(theme = themePatch, agent = agentPatch)
        // Recorded when the decision is made: the rule itself is stateless, so
        // a process that dies before the flush is still protected.
        repository.setAppSettingsSeeded()
        return when (pushLocked()) {
            PushResult.PUSHED, PushResult.QUEUED -> true
            PushResult.REJECTED -> {
                pending = null
                true
            }
        }
    }

    private suspend fun pushLocked(): PushResult {
        val patch = pending ?: return PushResult.PUSHED
        return try {
            val body = clientSource.client.putAppSettings(patch, baseRevision = revision)
            pending = null
            _offline.value = false
            applyServerLocked(body)
            PushResult.PUSHED
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (rejected: IduPiHttpException) {
            if (rejected.statusCode == CONFLICT) {
                retryAfterConflictLocked(patch)
            } else {
                _error.value = MESSAGE_SAVE_FAILED
                PushResult.REJECTED
            }
        } catch (offline: Exception) {
            // Unreachable server: keep the optimistic value and the queued patch.
            Log.w(TAG, "settings push deferred kind=${offline.javaClass.simpleName}")
            _offline.value = true
            PushResult.QUEUED
        }
    }

    private suspend fun retryAfterConflictLocked(patch: AppSettingsPartial): PushResult = try {
        val fresh = clientSource.client.getAppSettings()
        revision = fresh.revision
        val incoming = withFreshestCatalog(fresh)
        _settings.update { it.copy(catalogRevision = incoming.catalogRevision, options = incoming.options) }
        val body = clientSource.client.putAppSettings(patch, baseRevision = fresh.revision)
        pending = null
        _offline.value = false
        applyServerLocked(body)
        PushResult.PUSHED
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (rejected: IduPiHttpException) {
        _error.value = MESSAGE_SAVE_FAILED
        PushResult.REJECTED
    } catch (offline: Exception) {
        Log.w(TAG, "settings retry deferred kind=${offline.javaClass.simpleName}")
        _offline.value = true
        PushResult.QUEUED
    }

    private suspend fun applyServerLocked(server: AppSettings) {
        val incoming = withFreshestCatalog(server)
        revision = incoming.revision
        // R11 rule 2: a non-CUSTOM server mode carries no custom palette, so
        // the owner's last CUSTOM colours survive mode switches.
        val theme = incoming.theme.withLocalCustomWhenNotCustom(currentTheme())
        val applied = incoming.copy(theme = theme)
        _settings.value = applied
        repository.setThemeSettings(theme.toThemeSettings())
        repository.setAppSettingsCache(json.encodeToString(AppSettings.serializer(), applied))
        _error.value = null
    }

    private fun mergePending(
        previous: AppSettingsPartial?,
        next: AppSettingsPartial,
    ): AppSettingsPartial = AppSettingsPartial(
        theme = mergeTheme(previous?.theme, next.theme),
        agent = mergeAgent(previous?.agent, next.agent),
        baseRevision = previous?.baseRevision ?: next.baseRevision,
    )

    private fun mergeTheme(
        previous: AppThemePartial?,
        next: AppThemePartial?,
    ): AppThemePartial? {
        if (previous == null) return next
        if (next == null) return previous
        return AppThemePartial(
            mode = next.mode ?: previous.mode,
            preset = next.preset ?: previous.preset,
            custom = next.custom ?: previous.custom,
        )
    }

    private fun mergeAgent(
        previous: AppAgentPartial?,
        next: AppAgentPartial?,
    ): AppAgentPartial? {
        if (previous == null) return next
        if (next == null) return previous
        return AppAgentPartial(
            agent = next.agent ?: previous.agent,
            provider = next.provider ?: previous.provider,
            model = next.model ?: previous.model,
            effort = next.effort ?: previous.effort,
            terminalAgentId = next.terminalAgentId ?: previous.terminalAgentId,
            bindings = mergeBindings(previous.bindings, next.bindings),
        )
    }

    private fun mergeBindings(
        previous: Map<String, AppAgentBindingPartial>?,
        next: Map<String, AppAgentBindingPartial>?,
    ): Map<String, AppAgentBindingPartial>? {
        if (previous == null) return next
        if (next == null) return previous
        val merged = previous.toMutableMap()
        next.forEach { (agentId, binding) ->
            val before = merged[agentId]
            merged[agentId] = if (before == null) binding else AppAgentBindingPartial(
                provider = binding.provider ?: before.provider,
                model = binding.model ?: before.model,
                effort = binding.effort ?: before.effort,
            )
        }
        return merged
    }

    private enum class PushResult { PUSHED, QUEUED, REJECTED }

    companion object {
        private const val TAG = "AppSettingsSync"
        private const val CONFLICT = 409
        private const val NOT_FOUND = 404
        private const val STREAM_RETRY_MS = 10_000L

        const val MESSAGE_SAVE_FAILED = "No se pudo guardar el ajuste."
    }
}

/** Catalog transport state, separate from the server's per-agent degraded status. */
data class AgentCatalogReadState(
    val loading: Boolean = true,
    val errorAgentId: String? = null,
    val unsupported: Boolean = false,
)

/**
 * Overlays an in-memory [ThemeSettings] with a wire patch. Kept here so the
 * sync tests can pin the optimistic apply without touching DataStore keys.
 */
internal fun ThemeSettings.mergedWith(patch: AppThemePartial): ThemeSettings = copy(
    mode = patch.mode?.let { name -> ThemeMode.entries.firstOrNull { it.name == name } }
        ?: mode,
    preset = patch.preset?.let { name -> ThemePreset.entries.firstOrNull { it.name == name } }
        ?: preset,
    custom = patch.custom?.toThemeColors() ?: custom,
)

/**
 * R11 rule 2: keeps the local custom palette when the server mode is not
 * CUSTOM. A server that never received a CUSTOM write answers its factory
 * defaults in that block, and those must never replace the owner's colours.
 */
internal fun AppTheme.withLocalCustomWhenNotCustom(local: ThemeSettings): AppTheme =
    if (mode == ThemeMode.CUSTOM.name) this else copy(custom = local.custom.toAppThemeColors())
