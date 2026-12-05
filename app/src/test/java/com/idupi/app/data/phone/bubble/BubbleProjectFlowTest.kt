package com.idupi.app.data.phone.bubble

import com.idupi.app.FakeClientSource
import com.idupi.app.FakeIduPiClient
import com.idupi.app.data.phone.project.ProjectOpenStep
import com.idupi.app.data.phone.project.ProjectTarget
import com.idupi.app.domain.model.AgentInfo
import com.idupi.app.domain.model.Project
import com.idupi.app.domain.model.TerminalAgentPreferences
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The bubble half of G2: a recognized "quiero avanzar en un proyecto" opens a
 * pick list instead of reaching the PC agent, then creates the PTY with the
 * chosen agent and opens it on the phone, the PC or both.
 */
class BubbleProjectFlowTest {

    private lateinit var fake: FakeIduPiClient

    private val projects = listOf(
        Project("idupi", "IDUPI", "C:/idupi", isActive = true),
        Project("optico", "Óptico", "C:/optico", isActive = false),
    )

    private val agents = listOf(
        AgentInfo(id = "claude", label = "Claude Code", command = "claude", available = true),
        AgentInfo(id = "opencode", label = "OpenCode", command = "opencode", available = true),
    )

    @Before
    fun setUp() {
        fake = FakeIduPiClient()
        fake.projectsToReturn = projects
        fake.agentsToReturn = agents
    }

    private fun TestScope.controller(
        preferences: TerminalAgentPreferences = TerminalAgentPreferences(defaultAgentId = "opencode"),
        lastTarget: ProjectTarget? = null,
        openedOnPhone: MutableList<String> = mutableListOf(),
        remembered: MutableList<ProjectTarget> = mutableListOf(),
    ): BubbleChatController = BubbleChatController(
        clientSource = FakeClientSource(fake),
        scope = this,
        projectAgentPreferences = { preferences },
        projectTargetMemory = { lastTarget },
        rememberProjectTarget = { remembered += it },
        openPhoneTerminal = { openedOnPhone += it },
    )

    @Test
    fun `a named project never reaches the agent and asks for the agent`() = runTest {
        val controller = controller()

        controller.send("abre el proyecto IDUPI")
        advanceUntilIdle()

        assertTrue(fake.startedPhoneTurns.isEmpty())
        val prompt = controller.state.value.projectPrompt!!
        assertEquals(ProjectOpenStep.AGENT, prompt.step)
        // The remembered default (OpenCode) leads the one-tap list.
        assertEquals(listOf("OpenCode", "Claude Code"), prompt.options)
    }

    @Test
    fun `a generic request lists every project`() = runTest {
        val controller = controller()

        controller.send("quiero avanzar en un proyecto")
        advanceUntilIdle()

        val prompt = controller.state.value.projectPrompt!!
        assertEquals(ProjectOpenStep.PROJECT, prompt.step)
        assertEquals(listOf("IDUPI", "Óptico"), prompt.options)
    }

    @Test
    fun `a generic phrasing that names no project goes to the agent`() = runTest {
        val controller = controller()

        controller.send("sigamos con la receta")
        advanceUntilIdle()

        assertNull(controller.state.value.projectPrompt)
        assertEquals(listOf("sigamos con la receta"), fake.startedPhoneTurns)
        assertNull(fake.lastCreatedPtyCwd)
    }

    @Test
    fun `tapping project agent and PC opens the terminal on the PC`() = runTest {
        val openedOnPhone = mutableListOf<String>()
        val remembered = mutableListOf<ProjectTarget>()
        val controller = controller(openedOnPhone = openedOnPhone, remembered = remembered)

        controller.send("sigamos con IDUPI")
        advanceUntilIdle()
        controller.chooseAgent(1) // Claude Code (the default, OpenCode, is first)
        controller.chooseTarget(1) // PC
        advanceUntilIdle()

        assertEquals("C:/idupi", fake.lastCreatedPtyCwd)
        assertEquals("claude", fake.lastCreatedPtyAgentId)
        assertEquals(listOf("pty-1"), fake.openPtyOnPcCalls)
        assertTrue(openedOnPhone.isEmpty())
        assertEquals(listOf(ProjectTarget.PC), remembered)
        assertNull(controller.state.value.projectPrompt)
        val answer = controller.state.value.messages.last()
        assertEquals(BubbleMessageRole.ANSWER, answer.role)
        assertTrue(answer.text.contains("IDUPI"))
    }

    @Test
    fun `choosing the phone opens the terminal screen and does not touch the PC`() = runTest {
        val openedOnPhone = mutableListOf<String>()
        val controller = controller(openedOnPhone = openedOnPhone)

        controller.send("abre el proyecto optico")
        advanceUntilIdle()
        controller.chooseAgent(0) // OpenCode is the remembered default
        controller.chooseTarget(0) // Teléfono
        advanceUntilIdle()

        assertEquals(listOf("pty-1"), openedOnPhone)
        assertTrue(fake.openPtyOnPcCalls.isEmpty())
        assertEquals("C:/optico", fake.lastCreatedPtyCwd)
        assertEquals("opencode", fake.lastCreatedPtyAgentId)
    }

    @Test
    fun `both opens the phone screen and the PC window`() = runTest {
        val openedOnPhone = mutableListOf<String>()
        val controller = controller(openedOnPhone = openedOnPhone)

        controller.send("sigamos con idupi")
        advanceUntilIdle()
        controller.chooseAgent(0)
        controller.chooseTarget(2) // Ambos
        advanceUntilIdle()

        assertEquals(listOf("pty-1"), openedOnPhone)
        assertEquals(listOf("pty-1"), fake.openPtyOnPcCalls)
    }

    @Test
    fun `voice answers advance the flow`() = runTest {
        val controller = controller()

        controller.send("quiero avanzar en un proyecto")
        advanceUntilIdle()
        controller.send("el segundo")
        advanceUntilIdle()

        assertEquals(ProjectOpenStep.AGENT, controller.state.value.projectPrompt?.step)

        controller.send("opencode")
        advanceUntilIdle()
        assertEquals(ProjectOpenStep.TARGET, controller.state.value.projectPrompt?.step)

        controller.send("en el PC")
        advanceUntilIdle()
        assertEquals(listOf("pty-1"), fake.openPtyOnPcCalls)
    }

    @Test
    fun `ambiguous project stays a pick list`() = runTest {
        fake.projectsToReturn = listOf(
            Project("idupi", "IDUPI", "C:/idupi", isActive = true),
            Project("idupi-server", "IDUPI Server", "C:/idupi-server", isActive = false),
        )
        val controller = controller()

        controller.send("sigamos con idup")
        advanceUntilIdle()

        val prompt = controller.state.value.projectPrompt!!
        assertEquals(ProjectOpenStep.PROJECT, prompt.step)
        assertEquals(listOf("IDUPI", "IDUPI Server"), prompt.options)
    }

    @Test
    fun `cancel closes the pick list without creating anything`() = runTest {
        val controller = controller()

        controller.send("quiero avanzar en un proyecto")
        advanceUntilIdle()
        controller.cancelProjectFlow()
        advanceUntilIdle()

        assertNull(controller.state.value.projectPrompt)
        assertNull(fake.lastCreatedPtyCwd)
    }

    @Test
    fun `no agents offers a redetect instead of failing silently`() = runTest {
        fake.agentsToReturn = emptyList()
        val controller = controller()

        controller.send("abre el proyecto idupi")
        advanceUntilIdle()

        val prompt = controller.state.value.projectPrompt!!
        assertEquals(ProjectOpenStep.AGENT, prompt.step)
        assertTrue(prompt.allowRedetect)
        assertTrue(prompt.options.isEmpty())
    }
}
