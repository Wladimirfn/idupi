package com.idupi.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Selection rules for the project-terminal agent picker (G1): precedence of
 * per-project preference over the global default over the first detected one,
 * and graceful fallback when a remembered agent is no longer installed.
 */
class TerminalAgentPickerTest {

    private val claude = AgentInfo(id = "claude", label = "Claude Code", command = "claude", available = true)
    private val opencode = AgentInfo(id = "opencode", label = "OpenCode", command = "opencode", available = true)
    private val codexMissing = AgentInfo(id = "codex", label = "Codex", command = "codex", available = false)

    @Test
    fun `detected keeps only available agents`() {
        val detected = TerminalAgentPicker.detected(listOf(claude, codexMissing, opencode))
        assertEquals(listOf("claude", "opencode"), detected.map { it.id })
    }

    @Test
    fun `no available agent resolves to null`() {
        assertNull(
            TerminalAgentPicker.resolve(
                TerminalAgentPreferences(),
                projectId = "p1",
                agents = listOf(codexMissing)
            )
        )
    }

    @Test
    fun `project preference wins over the global default`() {
        val prefs = TerminalAgentPreferences(
            defaultAgentId = "opencode",
            perProject = mapOf("p1" to "claude")
        )
        assertEquals(
            "claude",
            TerminalAgentPicker.resolve(prefs, "p1", listOf(claude, opencode))
        )
    }

    @Test
    fun `global default is used when the project has none`() {
        val prefs = TerminalAgentPreferences(defaultAgentId = "opencode")
        assertEquals(
            "opencode",
            TerminalAgentPicker.resolve(prefs, "p9", listOf(claude, opencode))
        )
    }

    @Test
    fun `first detected agent is used when nothing is remembered`() {
        assertEquals(
            "claude",
            TerminalAgentPicker.resolve(TerminalAgentPreferences(), "p1", listOf(claude, opencode))
        )
    }

    @Test
    fun `a remembered agent that is no longer detected falls back`() {
        val prefs = TerminalAgentPreferences(
            defaultAgentId = "codex",
            perProject = mapOf("p1" to "codex")
        )
        // codex is not available now; the first detected available agent wins.
        assertEquals(
            "claude",
            TerminalAgentPicker.resolve(prefs, "p1", listOf(claude, codexMissing, opencode))
        )
    }

    @Test
    fun `the server terminal agent replaces the local global default`() {
        val prefs = TerminalAgentPreferences(defaultAgentId = "opencode")
        assertEquals(
            "claude",
            TerminalAgentPicker.resolve(
                prefs,
                "p9",
                listOf(claude, opencode),
                serverDefaultAgentId = "claude",
            )
        )
    }

    @Test
    fun `a per-project agent still wins over the server terminal agent`() {
        val prefs = TerminalAgentPreferences(perProject = mapOf("p1" to "opencode"))
        assertEquals(
            "opencode",
            TerminalAgentPicker.resolve(
                prefs,
                "p1",
                listOf(claude, opencode),
                serverDefaultAgentId = "claude",
            )
        )
    }

    @Test
    fun `an unavailable server terminal agent falls back to the local default`() {
        val prefs = TerminalAgentPreferences(defaultAgentId = "opencode")
        assertEquals(
            "opencode",
            TerminalAgentPicker.resolve(
                prefs,
                "p1",
                listOf(claude, opencode),
                serverDefaultAgentId = "codex",
            )
        )
    }

    @Test
    fun `withProject sets and clears one override without touching the default`() {
        val prefs = TerminalAgentPreferences(defaultAgentId = "opencode")
            .withProject("p1", "claude")
        assertEquals("claude", prefs.forProject("p1"))
        assertEquals("opencode", prefs.defaultAgentId)

        val cleared = prefs.withProject("p1", "")
        assertEquals("", cleared.forProject("p1"))
        assertEquals("opencode", cleared.defaultAgentId)
    }

    @Test
    fun `decode of blank or garbage lowers to the empty record`() {
        assertEquals(TerminalAgentPreferences(), TerminalAgentPreferences.decode(null))
        assertEquals(TerminalAgentPreferences(), TerminalAgentPreferences.decode(""))
        assertEquals(TerminalAgentPreferences(), TerminalAgentPreferences.decode("{not json"))
    }

    @Test
    fun `encode round-trips through decode`() {
        val prefs = TerminalAgentPreferences(
            defaultAgentId = "opencode",
            perProject = mapOf("p1" to "claude", "p2" to "pi")
        )
        assertEquals(prefs, TerminalAgentPreferences.decode(TerminalAgentPreferences.encode(prefs)))
    }
}
