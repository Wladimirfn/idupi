package com.idupi.app.domain.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Remembered agent choices for "Abrir terminal" on a project (G1).
 *
 * [defaultAgentId] is the global default picked once; [perProject] overrides
 * it for a given project id. Both are empty on a fresh install, and a value
 * that no longer corresponds to a detected agent is simply ignored by
 * [TerminalAgentPicker.resolve], so nothing crashes after an agent is
 * uninstalled.
 */
@Serializable
data class TerminalAgentPreferences(
    val defaultAgentId: String = "",
    val perProject: Map<String, String> = emptyMap()
) {
    /** Agent remembered for [projectId], or empty when none was chosen. */
    fun forProject(projectId: String): String = perProject[projectId].orEmpty()

    /** This value with [agentId] stored for [projectId] (blank clears it). */
    fun withProject(projectId: String, agentId: String): TerminalAgentPreferences {
        val next = perProject.toMutableMap()
        if (agentId.isBlank()) next.remove(projectId) else next[projectId] = agentId
        return copy(perProject = next)
    }

    /** This value with a new global default (blank clears it). */
    fun withDefault(agentId: String): TerminalAgentPreferences = copy(defaultAgentId = agentId)

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** Persisted form for the single DataStore string key. */
        fun encode(preferences: TerminalAgentPreferences): String =
            json.encodeToString(preferences)

        /**
         * Reads the persisted form. A blank/garbage value (older build, manual
         * edit) lowers to the empty default instead of throwing.
         */
        fun decode(raw: String?): TerminalAgentPreferences {
            if (raw.isNullOrBlank()) return TerminalAgentPreferences()
            return runCatching {
                json.decodeFromString<TerminalAgentPreferences>(raw)
            }.getOrDefault(TerminalAgentPreferences())
        }
    }
}

/**
 * Pure selection rules for the agent picker (G1): given the remembered
 * preferences and the currently detected agents, which agent should be
 * selected/opened.
 *
 * Precedence: the project's own agent, then the server's `terminalAgentId`
 * (P3 — it replaces the local global default), then the local global default,
 * then the first detected agent. A remembered id that is no longer detected
 * falls through to the next rule, so an uninstalled agent never leaves the
 * picker empty-handed.
 */
object TerminalAgentPicker {

    fun detected(agents: List<AgentInfo>): List<AgentInfo> = agents.filter { it.available }

    /**
     * The id that should be preselected for [projectId], or null when the PC
     * reports no available agent at all.
     *
     * [serverDefaultAgentId] is the shared setting's `terminalAgentId`; when it
     * names an available agent it wins over the phone's remembered global
     * default, while a per-project override still wins over both.
     */
    fun resolve(
        preferences: TerminalAgentPreferences,
        projectId: String,
        agents: List<AgentInfo>,
        serverDefaultAgentId: String? = null,
    ): String? {
        val available = detected(agents)
        if (available.isEmpty()) return null
        val ids = available.map { it.id }.toSet()
        val forProject = preferences.forProject(projectId)
        if (forProject.isNotEmpty() && forProject in ids) return forProject
        val serverDefault = serverDefaultAgentId?.takeIf { it.isNotEmpty() && it in ids }
        if (serverDefault != null) return serverDefault
        val global = preferences.defaultAgentId
        if (global.isNotEmpty() && global in ids) return global
        return available.first().id
    }
}
