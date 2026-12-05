package com.idupi.app.data.phone.project

import com.idupi.app.domain.model.AgentInfo
import com.idupi.app.domain.model.Project
import com.idupi.app.domain.model.TerminalAgentPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectOpenFlowTest {

    private val projects = listOf(
        Project("idupi", "IDUPI", "C:/idupi", isActive = true),
        Project("optico", "Óptico", "C:/optico", isActive = false),
        Project("web", "Web Landing", "C:/web", isActive = false),
    )

    private val agents = listOf(
        AgentInfo(id = "claude", label = "Claude Code", command = "claude", available = true),
        AgentInfo(id = "opencode", label = "OpenCode", command = "opencode", available = true),
        AgentInfo(id = "codex", label = "Codex", command = "codex", available = false),
    )

    private val preferences = TerminalAgentPreferences(defaultAgentId = "opencode")

    @Test
    fun `a named project goes straight to the agent step`() {
        val decision = ProjectOpenFlow.start(
            projects = projects,
            agents = agents,
            preferences = preferences,
            query = "optico",
            agentQuery = null,
            target = null,
            lastTarget = null,
        )
        val state = decision.state!!
        assertEquals(ProjectOpenStep.AGENT, state.step)
        assertEquals("optico", state.selectedProject?.id)
        assertEquals("opencode", state.selectedAgentId)
        assertEquals(2, state.agents.size)
    }

    @Test
    fun `a generic request lists every project`() {
        val decision = ProjectOpenFlow.start(
            projects = projects,
            agents = agents,
            preferences = preferences,
            query = null,
            agentQuery = null,
            target = null,
            lastTarget = null,
        )
        val state = decision.state!!
        assertEquals(ProjectOpenStep.PROJECT, state.step)
        assertEquals(3, state.projects.size)
    }

    @Test
    fun `ambiguous query keeps only the candidates`() {
        val samePrefix = listOf(
            Project("idupi", "IDUPI", "C:/idupi", isActive = true),
            Project("idupi-server", "IDUPI Server", "C:/idupi-server", isActive = false),
        )
        val decision = ProjectOpenFlow.start(
            projects = samePrefix,
            agents = agents,
            preferences = preferences,
            query = "idup",
            agentQuery = null,
            target = null,
            lastTarget = null,
        )
        assertEquals(ProjectOpenStep.PROJECT, decision.state!!.step)
        assertEquals(2, decision.state!!.projects.size)
    }

    @Test
    fun `tapping project then agent lands on the target step with the phone default`() {
        val start = ProjectOpenFlow.start(
            projects, agents, preferences, query = null, agentQuery = null,
            target = null, lastTarget = null,
        )
        val afterProject = ProjectOpenFlow.chooseProject(start.state!!, 1, agents, preferences)
        assertEquals(ProjectOpenStep.AGENT, afterProject.state!!.step)
        assertEquals("optico", afterProject.state!!.selectedProject?.id)

        val afterAgent = ProjectOpenFlow.chooseAgent(afterProject.state!!, 0)
        assertEquals(ProjectOpenStep.TARGET, afterAgent.state!!.step)
        assertEquals(ProjectTarget.PHONE, afterAgent.state!!.target)
    }

    @Test
    fun `remembered target is the default`() {
        val start = ProjectOpenFlow.start(
            projects, agents, preferences, query = "idupi", agentQuery = null,
            target = null, lastTarget = ProjectTarget.BOTH,
        )
        val target = ProjectOpenFlow.chooseAgent(start.state!!, 0)
        assertEquals(ProjectTarget.BOTH, target.state!!.target)
    }

    @Test
    fun `choosing the target creates the terminal in that project and agent`() {
        val start = ProjectOpenFlow.start(
            projects, agents, preferences, query = "idupi", agentQuery = null,
            target = null, lastTarget = null,
        )
        val agent = ProjectOpenFlow.chooseAgent(start.state!!, 0)
        val action = ProjectOpenFlow.chooseTarget(agent.state!!, ProjectTarget.PC)
        assertTrue(action.state!!.busy)
        val create = action.actions.single() as ProjectOpenAction.CreateTerminal
        assertEquals("idupi", create.project.id)
        assertEquals("opencode", create.agentId)
        assertEquals(ProjectTarget.PC, create.target)
    }

    @Test
    fun `voice answers pick the project, the agent and the target`() {
        val start = ProjectOpenFlow.start(
            projects, agents, preferences, query = null, agentQuery = null,
            target = null, lastTarget = null,
        )
        val byOrdinal = ProjectOpenFlow.answer(start.state!!, "el segundo")!!
        assertEquals("optico", byOrdinal.state!!.selectedProject?.id)

        val byName = ProjectOpenFlow.answer(start.state!!, "web landing")!!
        assertEquals("web", byName.state!!.selectedProject?.id)

        val agent = ProjectOpenFlow.answer(byName.state!!, "opencode")!!
        assertEquals(ProjectOpenStep.TARGET, agent.state!!.step)

        val target = ProjectOpenFlow.answer(agent.state!!, "en el PC")!!
        assertEquals(ProjectTarget.PC, target.state!!.target)
        assertTrue(target.actions.single() is ProjectOpenAction.CreateTerminal)
    }

    @Test
    fun `an unrelated answer is not swallowed by the flow`() {
        val start = ProjectOpenFlow.start(
            projects, agents, preferences, query = null, agentQuery = null,
            target = null, lastTarget = null,
        )
        assertNull(ProjectOpenFlow.answer(start.state!!, "revisa mi correo"))
    }

    @Test
    fun `no detected agents blocks the agent step and offers a redetect`() {
        val decision = ProjectOpenFlow.start(
            projects = projects,
            agents = listOf(agents.last()),
            preferences = preferences,
            query = "idupi",
            agentQuery = null,
            target = null,
            lastTarget = null,
        )
        val state = decision.state!!
        assertEquals(ProjectOpenStep.AGENT, state.step)
        assertTrue(state.allowRedetect)
        assertEquals(ProjectOpenFlow.HINT_NO_AGENTS, state.hint)
    }
}
