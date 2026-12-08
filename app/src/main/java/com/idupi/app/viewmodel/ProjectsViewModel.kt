package com.idupi.app.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.idupi.app.data.IduPiClientProvider
import com.idupi.app.data.remote.IduPiHttpException
import com.idupi.app.data.settings.AppSettingsProvider
import com.idupi.app.data.settings.SettingsProvider
import com.idupi.app.data.settings.SettingsRepository
import com.idupi.app.domain.model.AgentInfo
import com.idupi.app.domain.model.FileNode
import com.idupi.app.domain.model.Project
import com.idupi.app.domain.model.TerminalAgentPicker
import com.idupi.app.domain.model.TerminalAgentPreferences
import com.idupi.app.domain.repository.IduPiClientSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class ProjectsViewModel(
    private val clientSource: IduPiClientSource = IduPiClientProvider,
    private val settingsRepository: SettingsRepository = SettingsProvider.repository,
    /** P3: shared terminal agent; replaces the phone's global default. */
    private val serverTerminalAgentId: () -> String? = { AppSettingsProvider.terminalAgentId() },
) : ViewModel() {

    private val client get() = clientSource.client

    private val _projects = MutableStateFlow<List<Project>>(emptyList())
    val projects = _projects.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading = _isLoading.asStateFlow()

    // File Tree Explorer states
    private val _projectFiles = MutableStateFlow<List<FileNode>>(emptyList())
    val projectFiles = _projectFiles.asStateFlow()

    private val _activeProjectId = MutableStateFlow<String>("idupi")
    val activeProjectId = _activeProjectId.asStateFlow()

    private val _selectedFileContent = MutableStateFlow<String?>(null)
    val selectedFileContent = _selectedFileContent.asStateFlow()

    private val _selectedFileName = MutableStateFlow<String?>(null)
    val selectedFileName = _selectedFileName.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    fun clearError() {
        _errorMessage.value = null
    }

    init {
        refreshProjects()
        loadProjectFiles("idupi")
        loadAgentPreferences()
    }

    private val _addProjectError = MutableStateFlow<String?>(null)
    val addProjectError = _addProjectError.asStateFlow()

    private val _isAddingProject = MutableStateFlow(false)
    val isAddingProject = _isAddingProject.asStateFlow()

    // Remote Directory Browser states
    private val _browseData = MutableStateFlow<com.idupi.app.domain.model.DirectoryBrowseResponse?>(null)
    val browseData = _browseData.asStateFlow()

    private val _isBrowsing = MutableStateFlow(false)
    val isBrowsing = _isBrowsing.asStateFlow()

    private val _browseError = MutableStateFlow<String?>(null)
    val browseError = _browseError.asStateFlow()

    fun openDirectoryBrowser(initialPath: String? = null) {
        loadBrowsePath(initialPath)
    }

    fun loadBrowsePath(path: String? = null) {
        viewModelScope.launch {
            _isBrowsing.value = true
            _browseError.value = null
            try {
                _browseData.value = client.browseDirectory(path)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to browse directory path: $path", e)
                _browseError.value = "No se pudo explorar la carpeta: ${e.localizedMessage}"
            } finally {
                _isBrowsing.value = false
            }
        }
    }

    fun navigateBrowseUp() {
        val parent = _browseData.value?.parentPath
        loadBrowsePath(parent)
    }

    fun addNewProject(name: String, path: String, onSuccess: () -> Unit) {
        viewModelScope.launch {
            _isAddingProject.value = true
            _addProjectError.value = null
            try {
                client.addProject(name, path)
                _isAddingProject.value = false
                refreshProjects()
                onSuccess()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to add project $name", e)
                _isAddingProject.value = false
                _addProjectError.value = "No se pudo agregar el proyecto: ${e.localizedMessage}"
            }
        }
    }

    // --- Create a project folder (round 2) ---------------------------------

    private val _createProjectError = MutableStateFlow<String?>(null)
    val createProjectError = _createProjectError.asStateFlow()

    private val _isCreatingProject = MutableStateFlow(false)
    val isCreatingProject = _isCreatingProject.asStateFlow()

    fun clearCreateProjectError() {
        _createProjectError.value = null
    }

    /**
     * Creates a folder under the PC's projects root (`POST /projects/create`).
     * 409 (exists) and 400 (invalid name) are shown inline instead of as a raw
     * exception, so the dialog can keep the typed name for a fix.
     */
    fun createProject(name: String, onSuccess: () -> Unit) {
        val trimmed = name.trim()
        if (trimmed.isBlank()) {
            _createProjectError.value = "Escribe un nombre para el proyecto."
            return
        }
        if (_isCreatingProject.value) return
        viewModelScope.launch {
            _isCreatingProject.value = true
            _createProjectError.value = null
            try {
                client.createProject(trimmed)
                _isCreatingProject.value = false
                refreshProjects()
                onSuccess()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to create project", e)
                _isCreatingProject.value = false
                _createProjectError.value = createProjectErrorText(e)
            }
        }
    }

    private fun createProjectErrorText(error: Exception): String = when {
        error is IduPiHttpException && error.statusCode == 409 ->
            "Ya existe una carpeta con ese nombre."
        error is IduPiHttpException && error.statusCode == 400 ->
            "Nombre no válido. Usa entre 1 y 64 caracteres, sin barras."
        else ->
            "No se pudo crear el proyecto: ${error.localizedMessage}"
    }

    // Multi-selection & Project Deletion states
    private val _selectedProjectIds = MutableStateFlow<Set<String>>(emptySet())
    val selectedProjectIds = _selectedProjectIds.asStateFlow()

    private val _isSelectionMode = MutableStateFlow(false)
    val isSelectionMode = _isSelectionMode.asStateFlow()

    private val _isRemovingProjects = MutableStateFlow(false)
    val isRemovingProjects = _isRemovingProjects.asStateFlow()

    fun toggleProjectSelection(projectId: String) {
        val current = _selectedProjectIds.value.toMutableSet()
        if (current.contains(projectId)) {
            current.remove(projectId)
            if (current.isEmpty()) {
                _isSelectionMode.value = false
            }
        } else {
            current.add(projectId)
            _isSelectionMode.value = true
        }
        _selectedProjectIds.value = current
    }

    fun selectAllProjects() {
        val allIds = _projects.value.map { it.id }.toSet()
        _selectedProjectIds.value = allIds
        if (allIds.isNotEmpty()) {
            _isSelectionMode.value = true
        }
    }

    fun clearSelection() {
        _selectedProjectIds.value = emptySet()
        _isSelectionMode.value = false
    }

    fun enterSelectionMode(initialId: String? = null) {
        _isSelectionMode.value = true
        if (initialId != null) {
            _selectedProjectIds.value = setOf(initialId)
        }
    }

    fun exitSelectionMode() {
        clearSelection()
    }

    fun removeProjects(projectIds: List<String>, deleteFiles: Boolean = false, onSuccess: () -> Unit = {}) {
        viewModelScope.launch {
            _isRemovingProjects.value = true
            try {
                val ok = client.removeProjects(projectIds, deleteFiles)
                if (ok) {
                    clearSelection()
                    refreshProjects()
                    onSuccess()
                } else {
                    _errorMessage.value = "No se pudieron eliminar los proyectos seleccionados"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to remove projects $projectIds", e)
                _errorMessage.value = "Error al eliminar proyecto: ${e.localizedMessage}"
            } finally {
                _isRemovingProjects.value = false
            }
        }
    }

    fun clearAddProjectError() {
        _addProjectError.value = null
    }

    fun refreshProjects() {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                _projects.value = client.getProjects()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to load projects", e)
                _errorMessage.value = "No se pudieron cargar los proyectos: ${e.localizedMessage}"
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun loadProjectFiles(projectId: String) {
        viewModelScope.launch {
            try {
                _projectFiles.value = client.getProjectFiles(projectId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to load project files for $projectId", e)
                _projectFiles.value = emptyList()
                _errorMessage.value = "No se pudieron cargar los archivos del proyecto: ${e.localizedMessage}"
            }
        }
    }

    fun selectProject(projectId: String) {
        viewModelScope.launch {
            _activeProjectId.value = projectId
            try {
                client.selectProject(projectId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to select project $projectId", e)
                _errorMessage.value = "No se pudo seleccionar el proyecto: ${e.localizedMessage}"
            }
            refreshProjects()
            loadProjectFiles(projectId)
        }
    }

    fun openFile(fileName: String, path: String) {
        viewModelScope.launch {
            _selectedFileName.value = fileName
            _selectedFileContent.value = "Cargando archivo desde tu PC..."
            try {
                _selectedFileContent.value = client.getFileContent(_activeProjectId.value, path)
            } catch (e: Exception) {
                _selectedFileContent.value = "// Error al cargar archivo: ${e.localizedMessage}"
            }
        }
    }

    fun closeFile() {
        _selectedFileContent.value = null
        _selectedFileName.value = null
    }

    // --- Open a project terminal with a preferred agent (G1) ---

    /** Detected CLI agents on the PC, newest detection first. */
    private val _agents = MutableStateFlow<List<AgentInfo>>(emptyList())
    val agents: StateFlow<List<AgentInfo>> = _agents.asStateFlow()

    /** True while the agent list is being read (initial load or redetect). */
    private val _isDetectingAgents = MutableStateFlow(false)
    val isDetectingAgents: StateFlow<Boolean> = _isDetectingAgents.asStateFlow()

    /** Remembered default + per-project agent overrides. */
    private val _agentPreferences = MutableStateFlow(TerminalAgentPreferences())
    val agentPreferences: StateFlow<TerminalAgentPreferences> = _agentPreferences.asStateFlow()

    /** Project whose "Abrir terminal" picker is open; null when closed. */
    private val _terminalPickerProject = MutableStateFlow<Project?>(null)
    val terminalPickerProject: StateFlow<Project?> = _terminalPickerProject.asStateFlow()

    /** True while the chosen terminal is being created on the PC. */
    private val _isOpeningTerminal = MutableStateFlow(false)
    val isOpeningTerminal: StateFlow<Boolean> = _isOpeningTerminal.asStateFlow()

    /** id of a terminal the picker just created; the screen navigates to it. */
    private val _openTerminalId = MutableStateFlow<String?>(null)
    val openTerminalId: StateFlow<String?> = _openTerminalId.asStateFlow()

    /**
     * Preselected agent for a project: its own remembered agent, else the
     * server's shared terminal agent, else the local global default, else the
     * first detected one. Null when the PC reports no available agent.
     */
    fun preferredAgentFor(projectId: String): String? =
        TerminalAgentPicker.resolve(
            _agentPreferences.value,
            projectId,
            _agents.value,
            serverDefaultAgentId = serverTerminalAgentId(),
        )

    /** Opens the picker and refreshes the detected agents once. */
    fun openTerminalPicker(project: Project) {
        _terminalPickerProject.value = project
        if (_agents.value.isEmpty()) detectAgents()
    }

    fun closeTerminalPicker() {
        _terminalPickerProject.value = null
    }

    /** Reads the detected agents; [redetect] forces the PC to probe again. */
    fun detectAgents(redetect: Boolean = false) {
        if (_isDetectingAgents.value) return
        viewModelScope.launch {
            _isDetectingAgents.value = true
            try {
                _agents.value = client.getAgents(redetect = redetect)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to detect agents", e)
                _errorMessage.value = "No se pudieron detectar los agentes: ${e.localizedMessage}"
            } finally {
                _isDetectingAgents.value = false
            }
        }
    }

    /**
     * Remembers [agentId] for [project] as both its per-project preference and
     * the global default, so the next open preselects the same agent.
     */
    fun selectAgentForProject(project: Project, agentId: String) {
        val next = _agentPreferences.value
            .withProject(project.id, agentId)
            .withDefault(agentId)
        _agentPreferences.value = next
        viewModelScope.launch {
            try {
                settingsRepository.setTerminalAgentPreferences(next)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to persist agent preference", e)
            }
        }
    }

    /**
     * Creates a PTY in [project]'s path with [agentId] and publishes its id for
     * the screen to navigate to. The server validates the path and resolves the
     * command; an unknown agent surfaces as an error instead of a terminal.
     */
    fun openTerminal(project: Project, agentId: String) {
        if (_isOpeningTerminal.value) return
        viewModelScope.launch {
            _isOpeningTerminal.value = true
            try {
                selectAgentForProject(project, agentId)
                val created = client.createPty(
                    cols = TERMINAL_COLS,
                    rows = TERMINAL_ROWS,
                    cwd = project.path,
                    agentId = agentId,
                )
                if (created.id.isBlank()) {
                    _errorMessage.value =
                        created.error ?: "El servidor no devolvió una terminal válida."
                    return@launch
                }
                _terminalPickerProject.value = null
                _openTerminalId.value = created.id
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to open project terminal", e)
                _errorMessage.value = "No se pudo abrir la terminal: ${e.localizedMessage}"
            } finally {
                _isOpeningTerminal.value = false
            }
        }
    }

    /** The screen calls this once it has navigated to [openTerminalId]. */
    fun consumeOpenTerminalId() {
        _openTerminalId.value = null
    }

    /** Loads the remembered agent preferences from storage (once, on init). */
    private fun loadAgentPreferences() {
        viewModelScope.launch {
            try {
                _agentPreferences.value = settingsRepository.terminalAgentPreferences.first()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to load agent preferences", e)
            }
        }
    }

    private fun getMockCodeContent(fileName: String, path: String): String {
        return when (fileName) {
            "index.ts" -> """
// IDUPI - Active Bridge Server Core Entrypoint
import { AgentRouter } from "./agent-router";
import { localServer } from "./local-server";

console.log("[SYSTEM] Starting IDUPI active controller...");

const port = process.env.PORT || 8787;
localServer.listen(port, () => {
    console.log(`[SYSTEM] Server listening securely on port ${"$"}{port}`);
});
            """.trimIndent()
            
            "database.ts" -> """
// RCM Database Connection Pool
import { Pool } from "pg";

console.log("[DB] Connecting to PostgreSQL on port 5432...");

export const dbPool = new Pool({
    host: "localhost",
    user: "rcm_user",
    database: "rcm_metrics",
    password: process.env.DB_PASSWORD,
    port: 5432,
    max: 20
});
            """.trimIndent()
            
            "auth.ts" -> """
// JWT Handshake Verification Middleware
import { Request, Response, NextFunction } from "express";

export function secureHandshake(req: Request, res: Response, next: NextFunction) {
    const authHeader = req.headers.authorization;
    if (!authHeader || !authHeader.startsWith("Bearer ")) {
        return res.status(401).json({ error: "Unauthorized handshakes rejected." });
    }
    next();
}
            """.trimIndent()
            
            "rcm.test.ts" -> """
// RCM Unit Tests Suite
import { dbPool } from "../src/database";

describe("RCM Metrics Connection Integrity", () => {
    it("should handshake cleanly with postgres pool", async () => {
        const client = await dbPool.connect();
        const res = await client.query("SELECT NOW()");
        expect(res.rows[0]).toBeDefined();
        client.release();
    });
});
            """.trimIndent()
            
            "server.js" -> """
// IndustrialHub Express Server Gateway
const express = require('express');
const app = express();

app.get('/api/v1/status', (req, res) => {
    res.json({ status: "Connected", agents: ["IndustrialGateway"] });
});

app.listen(8080);
            """.trimIndent()

            "main.py" -> """
# Python IDUBOX Core Engine
import sys
import time

print("Loading IDUBOX components...")
time.sleep(0.5)
print("Ready.")
            """.trimIndent()

            "config.json" -> """
{
  "project": "IDUBOX",
  "version": "2.4.0",
  "local_ai": {
    "enabled": true,
    "model": "Gemma-2b-int4",
    "threads": 4
  }
}
            """.trimIndent()

            else -> """
// Context file: $fileName
// Location: $path

console.log("Viewing mock content for active file $fileName.");
            """.trimIndent()
        }
    }

    companion object {
        private const val TAG = "ProjectsViewModel"

        /** Initial PTY size; the terminal screen resizes to its fitted viewport. */
        private const val TERMINAL_COLS = 100
        private const val TERMINAL_ROWS = 30
    }
}
