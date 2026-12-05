package com.idupi.app.data.phone.project

import com.idupi.app.domain.model.AgentInfo
import com.idupi.app.domain.model.Project
import com.idupi.app.domain.model.TerminalAgentPicker
import com.idupi.app.domain.model.TerminalAgentPreferences

/** Step of the guided "open a project" flow shown in the bubble (G2). */
enum class ProjectOpenStep { PROJECT, AGENT, TARGET }

/** One side effect the bubble must run to advance the guided flow. */
sealed interface ProjectOpenAction {

    /** Create the PTY in [project]'s path with [agentId], then open it in [target]. */
    data class CreateTerminal(
        val project: Project,
        val agentId: String,
        val target: ProjectTarget,
    ) : ProjectOpenAction

    /** Read the agents again ("Volver a detectar"); [redetect] probes the PC. */
    data class DetectAgents(val redetect: Boolean) : ProjectOpenAction
}

/** Pure snapshot of the guided flow; null outside an active flow. */
data class ProjectOpenState(
    val step: ProjectOpenStep = ProjectOpenStep.PROJECT,
    val title: String = "",
    val hint: String = "",
    val projects: List<Project> = emptyList(),
    val agents: List<AgentInfo> = emptyList(),
    val selectedProject: Project? = null,
    val selectedAgentId: String? = null,
    val target: ProjectTarget? = null,
    val allowRedetect: Boolean = false,
    val busy: Boolean = false,
)

/** @property state null ends the flow; [actions] run in order. */
data class ProjectOpenDecision(
    val state: ProjectOpenState? = null,
    val actions: List<ProjectOpenAction> = emptyList(),
)

/**
 * Guided flow behind "quiero avanzar en un proyecto" (G2): project, then
 * agent, then target. Pure Kotlin, so every tap and every voice answer is
 * pinned by a JVM test; the bubble controller only executes [ProjectOpenAction]s.
 */
object ProjectOpenFlow {

    const val TITLE_PROJECT = "¿En qué proyecto?"
    const val TITLE_AGENT = "¿Con qué agente?"
    const val TITLE_TARGET = "¿Dónde lo abro?"
    const val HINT_PROJECT = "Elige uno o dime el nombre."
    const val HINT_AGENT = "El primero es el predeterminado; di el nombre o el número."
    const val HINT_TARGET = "Puedes decir «en el PC», «en el teléfono» o «en los dos»."
    const val HINT_NO_AGENTS =
        "No hay agentes disponibles en la PC. Instala uno y toca «Volver a detectar»."

    fun start(
        projects: List<Project>,
        agents: List<AgentInfo>,
        preferences: TerminalAgentPreferences,
        query: String?,
        agentQuery: String?,
        target: ProjectTarget?,
        lastTarget: ProjectTarget?,
    ): ProjectOpenDecision {
        val match = ProjectNameMatcher.match(query, projects)
        // The first step may already remember a target (said in the same
        // sentence or the last one used), so later steps only have to confirm it.
        val defaultTarget = target ?: lastTarget
        return when (match) {
            is ProjectMatch.One -> agentStep(
                project = match.project,
                agents = agents,
                preferences = preferences,
                agentQuery = agentQuery,
                target = defaultTarget,
            )
            is ProjectMatch.Ambiguous -> projectStep(
                candidates = match.candidates,
                hint = if (query.isNullOrBlank()) HINT_PROJECT else "Hay varios proyectos parecidos. Elige uno.",
                agents = agents,
                target = defaultTarget,
            )
            ProjectMatch.None -> projectStep(
                candidates = projects,
                hint = if (query.isNullOrBlank()) {
                    HINT_PROJECT
                } else {
                    "No encontré «$query». Elige uno o toca Cancelar."
                },
                agents = agents,
                target = defaultTarget,
            )
        }
    }

    fun chooseProject(
        state: ProjectOpenState,
        index: Int,
        agents: List<AgentInfo> = state.agents,
        preferences: TerminalAgentPreferences = TerminalAgentPreferences(),
    ): ProjectOpenDecision {
        val project = state.projects.getOrNull(index) ?: return ProjectOpenDecision(state)
        return agentStep(project, agents, preferences, agentQuery = null, target = state.target)
    }

    fun chooseAgent(state: ProjectOpenState, index: Int): ProjectOpenDecision {
        val agent = state.agents.getOrNull(index) ?: return ProjectOpenDecision(state)
        return targetStep(state, state.selectedProject, agent.id)
    }

    fun chooseTarget(state: ProjectOpenState, target: ProjectTarget): ProjectOpenDecision {
        val project = state.selectedProject ?: return ProjectOpenDecision(state)
        val agentId = state.selectedAgentId ?: return ProjectOpenDecision(state)
        return ProjectOpenDecision(
            state = state.copy(step = ProjectOpenStep.TARGET, target = target, busy = true),
            actions = listOf(ProjectOpenAction.CreateTerminal(project, agentId, target)),
        )
    }

    /** The "Volver a detectar" tap: re-read [agents] and rebuild the agent step. */
    fun onAgentsLoaded(
        state: ProjectOpenState,
        agents: List<AgentInfo>,
        preferences: TerminalAgentPreferences,
    ): ProjectOpenDecision {
        if (state.step != ProjectOpenStep.AGENT) return ProjectOpenDecision(state)
        val project = state.selectedProject ?: return ProjectOpenDecision(state)
        return agentStep(project, agents, preferences, agentQuery = null, target = state.target)
    }

    /**
     * One typed or spoken answer to the active step ("el segundo", a project
     * name, "en el PC", a bare "claude"). Null means the answer does not belong
     * to the flow, so the bubble treats it as a normal request.
     */
    fun answer(state: ProjectOpenState, raw: String): ProjectOpenDecision? {
        if (raw.isBlank()) return null
        return when (state.step) {
            ProjectOpenStep.PROJECT -> answerProject(state, raw)
            ProjectOpenStep.AGENT -> answerAgent(state, raw)
            ProjectOpenStep.TARGET -> ProjectIntentParser.targetOf(raw)
                ?.let { chooseTarget(state, it) }
        }
    }

    private fun answerProject(state: ProjectOpenState, raw: String): ProjectOpenDecision? {
        ordinalIndex(raw)?.let { index -> return chooseProject(state, index) }
        return when (val match = ProjectNameMatcher.match(raw, state.projects)) {
            is ProjectMatch.One -> {
                val index = state.projects.indexOfFirst { it.id == match.project.id }
                if (index < 0) null else chooseProject(state, index)
            }
            is ProjectMatch.Ambiguous -> ProjectOpenDecision(
                state.copy(projects = match.candidates, hint = "¿Cuál de estos? Dime el nombre o el número."),
            )
            ProjectMatch.None -> null
        }
    }

    private fun answerAgent(state: ProjectOpenState, raw: String): ProjectOpenDecision? {
        ordinalIndex(raw)?.let { index -> return chooseAgent(state, index) }
        val folded = ProjectIntentParser.fold(raw)
        if (folded.isEmpty()) return null
        val index = state.agents.indexOfFirst { agent ->
            val label = ProjectIntentParser.fold(agent.label)
            val id = ProjectIntentParser.fold(agent.id)
            folded == label || folded == id || folded.contains(label) || label.contains(folded)
        }
        return if (index < 0) {
            ProjectIntentParser.agentOf(raw)?.let { said ->
                state.agents.indexOfFirst { it.id == said }.takeIf { it >= 0 }
            }?.let { chooseAgent(state, it) }
        } else {
            chooseAgent(state, index)
        }
    }

    private fun projectStep(
        candidates: List<Project>,
        hint: String,
        agents: List<AgentInfo>,
        target: ProjectTarget?,
    ): ProjectOpenDecision =
        ProjectOpenDecision(
            ProjectOpenState(
                step = ProjectOpenStep.PROJECT,
                title = TITLE_PROJECT,
                hint = hint,
                // Most recently used first: the PC exposes no activity
                // timestamp, so the active project leads the list.
                projects = candidates.sortedByDescending { it.isActive },
                // The agent step is built from these once a project is picked.
                agents = TerminalAgentPicker.detected(agents),
                target = target,
            ),
        )

    private fun agentStep(
        project: Project,
        agents: List<AgentInfo>,
        preferences: TerminalAgentPreferences,
        agentQuery: String?,
        target: ProjectTarget?,
    ): ProjectOpenDecision {
        val available = TerminalAgentPicker.detected(agents)
        val selected = explicitAgent(agentQuery, available)
            ?: TerminalAgentPicker.resolve(preferences, project.id, agents)
        // The remembered/default agent leads the list, so "one tap" on the
        // first option opens the project with the same agent as last time.
        val ordered = if (selected != null) {
            available.sortedByDescending { it.id == selected }
        } else {
            available
        }
        return ProjectOpenDecision(
            ProjectOpenState(
                step = ProjectOpenStep.AGENT,
                title = TITLE_AGENT,
                hint = if (available.isEmpty()) HINT_NO_AGENTS else HINT_AGENT,
                agents = ordered,
                selectedProject = project,
                selectedAgentId = selected,
                target = target,
                allowRedetect = available.isEmpty(),
                busy = false,
            ),
        )
    }

    private fun targetStep(
        state: ProjectOpenState,
        project: Project?,
        agentId: String,
    ): ProjectOpenDecision {
        val safeProject = project ?: return ProjectOpenDecision(state)
        return ProjectOpenDecision(
            state.copy(
                step = ProjectOpenStep.TARGET,
                title = TITLE_TARGET,
                hint = HINT_TARGET,
                selectedProject = safeProject,
                selectedAgentId = agentId,
                target = state.target ?: ProjectTarget.PHONE,
                allowRedetect = false,
                busy = false,
            ),
        )
    }

    private fun explicitAgent(query: String?, available: List<AgentInfo>): String? {
        if (query.isNullOrBlank()) return null
        val folded = ProjectIntentParser.fold(query)
        return available.firstOrNull { agent ->
            val label = ProjectIntentParser.fold(agent.label)
            val id = ProjectIntentParser.fold(agent.id)
            id == folded || label == folded || label.contains(folded) || id.contains(folded)
        }?.id
    }

    private val ORDINALS = mapOf(
        "primero" to 0, "primera" to 0, "1" to 0, "uno" to 0, "una" to 0,
        "segundo" to 1, "segunda" to 1, "2" to 1, "dos" to 1,
        "tercero" to 2, "tercera" to 2, "3" to 2, "tres" to 2,
        "cuarto" to 3, "cuarta" to 3, "4" to 3, "cuatro" to 3,
        "quinto" to 4, "quinta" to 4, "5" to 4, "cinco" to 4,
        "sexto" to 5, "sexta" to 5, "6" to 5, "seis" to 5,
        "septimo" to 6, "septima" to 6, "7" to 6, "siete" to 6,
        "octavo" to 7, "octava" to 7, "8" to 7, "ocho" to 7,
        "noveno" to 8, "novena" to 8, "9" to 8, "nueve" to 8,
        "decimo" to 9, "decima" to 9, "10" to 9, "diez" to 9,
    )

    /** Zero-based index of "el segundo" / "la 2" / "dos"; null otherwise. */
    fun ordinalIndex(raw: String): Int? {
        val tokens = ProjectIntentParser.fold(raw).split(' ').filter { it.isNotEmpty() }
        for (token in tokens) {
            ORDINALS[token]?.let { return it }
        }
        return null
    }
}
