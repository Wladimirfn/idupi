package com.idupi.app.viewmodel

import com.idupi.app.FakeClientSource
import com.idupi.app.FakeIduPiClient
import com.idupi.app.MainDispatcherRule
import com.idupi.app.data.remote.IduPiHttpException
import com.idupi.app.data.settings.InMemorySettingsRepository
import com.idupi.app.domain.model.AgentInfo
import com.idupi.app.domain.model.Project
import com.idupi.app.domain.model.TerminalAgentPreferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class ProjectsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private lateinit var fake: FakeIduPiClient

    @Before
    fun setUp() {
        fake = FakeIduPiClient()
    }

    @Test
    fun `init loads projects from client`() = runTest {
        fake.projectsToReturn = listOf(Project(id = "p1", name = "Project One", path = "/p1", isActive = true))

        val viewModel = ProjectsViewModel(FakeClientSource(fake), InMemorySettingsRepository())
        advanceUntilIdle()

        assertEquals(fake.projectsToReturn, viewModel.projects.value)
        assertNull(viewModel.errorMessage.value)
    }

    @Test
    fun `refreshProjects sets errorMessage when client throws`() = runTest {
        fake.failWith = RuntimeException("projects unavailable")

        val viewModel = ProjectsViewModel(FakeClientSource(fake), InMemorySettingsRepository())
        advanceUntilIdle()

        assertNotNull(viewModel.errorMessage.value)
        assertTrue(viewModel.errorMessage.value!!.contains("projects unavailable"))
    }

    @Test
    fun `selectProject delegates to client with the given id`() = runTest {
        val viewModel = ProjectsViewModel(FakeClientSource(fake), InMemorySettingsRepository())
        advanceUntilIdle()

        viewModel.selectProject("p2")
        advanceUntilIdle()

        assertEquals("p2", fake.lastSelectedProjectId)
        assertEquals("p2", viewModel.activeProjectId.value)
    }

    @Test
    fun `clearError resets errorMessage to null`() = runTest {
        fake.failWith = RuntimeException("boom")
        val viewModel = ProjectsViewModel(FakeClientSource(fake), InMemorySettingsRepository())
        advanceUntilIdle()
        assertNotNull(viewModel.errorMessage.value)

        viewModel.clearError()

        assertNull(viewModel.errorMessage.value)
    }

    @Test
    fun `addNewProject sets addProjectError when client throws`() = runTest {
        val viewModel = ProjectsViewModel(FakeClientSource(fake), InMemorySettingsRepository())
        advanceUntilIdle()

        fake.failWith = RuntimeException("add project failed")
        var onSuccessCalled = false
        viewModel.addNewProject("New Project", "/path", onSuccess = { onSuccessCalled = true })
        advanceUntilIdle()

        assertNotNull(viewModel.addProjectError.value)
        assertTrue(viewModel.addProjectError.value!!.contains("add project failed"))
        assertEquals(false, onSuccessCalled)
        assertEquals(false, viewModel.isAddingProject.value)
    }

    @Test
    fun `loadBrowsePath loads directory browse result and navigateBrowseUp navigates to parent`() = runTest {
        val viewModel = ProjectsViewModel(FakeClientSource(fake), InMemorySettingsRepository())
        advanceUntilIdle()

        val sampleBrowse = com.idupi.app.domain.model.DirectoryBrowseResponse(
            currentPath = "C:\\Users\\Developer\\dev",
            parentPath = "C:\\Users\\Developer",
            directories = listOf(
                com.idupi.app.domain.model.RemoteDirectoryItem(name = "SampleProject", path = "C:\\Users\\Developer\\dev\\SampleProject", isProject = true)
            )
        )
        fake.browseDirectoryToReturn = sampleBrowse

        viewModel.loadBrowsePath("C:\\Users\\Developer\\dev")
        advanceUntilIdle()

        assertEquals("C:\\Users\\Developer\\dev", fake.lastBrowsedPath)
        assertEquals(sampleBrowse, viewModel.browseData.value)
        assertEquals(false, viewModel.isBrowsing.value)

        viewModel.navigateBrowseUp()
        advanceUntilIdle()

        assertEquals("C:\\Users\\Developer", fake.lastBrowsedPath)
    }

    @Test
    fun `multi selection mode toggles selectAll and clearSelection correctly`() = runTest {
        fake.projectsToReturn = listOf(
            Project(id = "p1", name = "Project One", path = "/p1", isActive = false),
            Project(id = "p2", name = "Project Two", path = "/p2", isActive = false)
        )
        val viewModel = ProjectsViewModel(FakeClientSource(fake), InMemorySettingsRepository())
        advanceUntilIdle()

        viewModel.toggleProjectSelection("p1")
        assertEquals(setOf("p1"), viewModel.selectedProjectIds.value)
        assertEquals(true, viewModel.isSelectionMode.value)

        viewModel.selectAllProjects()
        assertEquals(setOf("p1", "p2"), viewModel.selectedProjectIds.value)
        assertEquals(true, viewModel.isSelectionMode.value)

        viewModel.clearSelection()
        assertEquals(emptySet<String>(), viewModel.selectedProjectIds.value)
        assertEquals(false, viewModel.isSelectionMode.value)
    }

    @Test
    fun `removeProjects calls client and clears selection on success`() = runTest {
        val viewModel = ProjectsViewModel(FakeClientSource(fake), InMemorySettingsRepository())
        advanceUntilIdle()

        var onSuccessCalled = false
        viewModel.toggleProjectSelection("p1")
        viewModel.removeProjects(listOf("p1"), deleteFiles = true, onSuccess = { onSuccessCalled = true })
        advanceUntilIdle()

        assertEquals(listOf("p1"), fake.lastRemovedProjectIds)
        assertEquals(true, fake.lastDeleteFilesFlag)
        assertEquals(true, onSuccessCalled)
        assertEquals(emptySet<String>(), viewModel.selectedProjectIds.value)
        assertEquals(false, viewModel.isSelectionMode.value)
    }

    // --- Open a project terminal with the preferred agent (G1) ---

    private val claude = AgentInfo(id = "claude", label = "Claude Code", command = "claude", available = true)
    private val opencode = AgentInfo(id = "opencode", label = "OpenCode", command = "opencode", available = true)

    @Test
    fun `openTerminalPicker detects agents once and preselects the first available`() = runTest {
        fake.agentsToReturn = listOf(claude, opencode)
        val settings = InMemorySettingsRepository()
        val viewModel = ProjectsViewModel(FakeClientSource(fake), settings)
        val project = Project(id = "p1", name = "One", path = "/p1", isActive = true)

        viewModel.openTerminalPicker(project)
        advanceUntilIdle()

        assertEquals(project, viewModel.terminalPickerProject.value)
        assertEquals(listOf(false), fake.getAgentsRedetectCalls)
        assertEquals("claude", viewModel.preferredAgentFor("p1"))
    }

    @Test
    fun `the server terminal default is preselected over the local global default`() = runTest {
        fake.agentsToReturn = listOf(claude, opencode)
        val settings = InMemorySettingsRepository(
            initialTerminalAgentPreferences = TerminalAgentPreferences(defaultAgentId = "opencode")
        )
        val viewModel = ProjectsViewModel(FakeClientSource(fake), settings) { "claude" }
        advanceUntilIdle()
        viewModel.detectAgents()
        advanceUntilIdle()

        assertEquals("claude", viewModel.preferredAgentFor("p1"))
    }

    @Test
    fun `openTerminal creates the pty in the project path with the chosen agent and navigates`() = runTest {
        fake.agentsToReturn = listOf(claude, opencode)
        fake.ptyCreateResult = fake.ptyCreateResult.copy(id = "pty-abc")
        val settings = InMemorySettingsRepository()
        val viewModel = ProjectsViewModel(FakeClientSource(fake), settings)
        val project = Project(id = "p1", name = "One", path = "/p1", isActive = true)
        advanceUntilIdle()

        viewModel.openTerminal(project, agentId = "opencode")
        advanceUntilIdle()

        assertEquals("/p1", fake.lastCreatedPtyCwd)
        assertEquals("opencode", fake.lastCreatedPtyAgentId)
        assertEquals("pty-abc", viewModel.openTerminalId.value)
        assertNull(viewModel.terminalPickerProject.value)

        // It remembered the choice as both the project and the global default.
        assertEquals(
            "opencode",
            settings.terminalAgentPreferences.first().forProject("p1")
        )
        assertEquals("opencode", settings.terminalAgentPreferences.first().defaultAgentId)
    }

    @Test
    fun `a remembered project agent is preselected over the global default`() = runTest {
        fake.agentsToReturn = listOf(claude, opencode)
        val settings = InMemorySettingsRepository(
            initialTerminalAgentPreferences = TerminalAgentPreferences(
                defaultAgentId = "opencode",
                perProject = mapOf("p1" to "claude")
            )
        )
        val viewModel = ProjectsViewModel(FakeClientSource(fake), settings)
        advanceUntilIdle()
        viewModel.detectAgents()
        advanceUntilIdle()

        assertEquals("claude", viewModel.preferredAgentFor("p1"))
        // Another project falls back to the global default.
        assertEquals("opencode", viewModel.preferredAgentFor("p2"))
    }

    @Test
    fun `consumeOpenTerminalId clears the one-shot navigation id`() = runTest {
        val viewModel = ProjectsViewModel(FakeClientSource(fake), InMemorySettingsRepository())
        val project = Project(id = "p1", name = "One", path = "/p1", isActive = true)
        advanceUntilIdle()

        viewModel.openTerminal(project, "claude")
        advanceUntilIdle()
        assertNotNull(viewModel.openTerminalId.value)

        viewModel.consumeOpenTerminalId()
        assertNull(viewModel.openTerminalId.value)
    }

    @Test
    fun `openTerminal surfaces an error when the create fails`() = runTest {
        val viewModel = ProjectsViewModel(FakeClientSource(fake), InMemorySettingsRepository())
        val project = Project(id = "p1", name = "One", path = "/p1", isActive = true)
        advanceUntilIdle()

        fake.failWith = RuntimeException("server down")
        viewModel.openTerminal(project, "claude")
        advanceUntilIdle()

        assertNotNull(viewModel.errorMessage.value)
        assertNull(viewModel.openTerminalId.value)
    }

    @Test
    fun `createProject trims the name, calls the client and refreshes`() = runTest {
        val viewModel = ProjectsViewModel(FakeClientSource(fake), InMemorySettingsRepository())
        advanceUntilIdle()
        var succeeded = false

        viewModel.createProject("  Nueva App  ") { succeeded = true }
        advanceUntilIdle()

        assertEquals("Nueva App", fake.createdProjectName)
        assertTrue(succeeded)
        assertNull(viewModel.createProjectError.value)
        assertFalse(viewModel.isCreatingProject.value)
    }

    @Test
    fun `createProject 409 shows the exists message inline`() = runTest {
        val viewModel = ProjectsViewModel(FakeClientSource(fake), InMemorySettingsRepository())
        advanceUntilIdle()
        fake.failCreateProjectWith = IduPiHttpException(409, "fake://create", "EXISTS")
        var succeeded = false

        viewModel.createProject("Duplicado") { succeeded = true }
        advanceUntilIdle()

        assertFalse(succeeded)
        assertEquals("Ya existe una carpeta con ese nombre.", viewModel.createProjectError.value)
    }

    @Test
    fun `createProject 400 shows the invalid-name message inline`() = runTest {
        val viewModel = ProjectsViewModel(FakeClientSource(fake), InMemorySettingsRepository())
        advanceUntilIdle()
        fake.failCreateProjectWith = IduPiHttpException(400, "fake://create", "INVALID_NAME")

        viewModel.createProject("a/b") {}
        advanceUntilIdle()

        assertTrue(viewModel.createProjectError.value!!.startsWith("Nombre no válido"))
    }

    @Test
    fun `createProject with a blank name never reaches the client`() = runTest {
        val viewModel = ProjectsViewModel(FakeClientSource(fake), InMemorySettingsRepository())
        advanceUntilIdle()

        viewModel.createProject("   ") {}
        advanceUntilIdle()

        assertNull(fake.createdProjectName)
        assertEquals("Escribe un nombre para el proyecto.", viewModel.createProjectError.value)
    }
}
