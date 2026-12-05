package com.idupi.app.ui.screens.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Servidor del PC" (A1): the copy buttons must paste exactly what
 * `start-server.ps1` expects, run from the IDUPI folder at the repository root.
 */
class PcServerCommandsTest {

    @Test
    fun `restart and start commands match the script from the repo root`() {
        assertEquals(
            ".\\idupi-server\\scripts\\start-server.ps1 -Restart",
            PcServerCommands.restart.command,
        )
        assertEquals(
            ".\\idupi-server\\scripts\\start-server.ps1",
            PcServerCommands.start.command,
        )
    }

    @Test
    fun `both commands start with the server script path`() {
        PcServerCommands.commands.forEach { item ->
            assertTrue(
                "${item.title} must run the server script from the repo root",
                item.command.startsWith(".\\idupi-server\\scripts\\start-server.ps1"),
            )
        }
    }

    @Test
    fun `restart is the first command and start the second`() {
        assertEquals(2, PcServerCommands.commands.size)
        assertEquals(PcServerCommands.restart, PcServerCommands.commands[0])
        assertEquals(PcServerCommands.start, PcServerCommands.commands[1])
    }

    @Test
    fun `folder hint and notes name the IDUPI folder and the logs`() {
        assertTrue(PcServerCommands.folderHint.contains("cd \$HOME\\AndroidStudioProjects\\IDUPI"))
        val notes = PcServerCommands.notes.joinToString(" ")
        assertTrue(notes.contains("carpeta IDUPI"))
        assertTrue(notes.contains("idupi-server\\logs\\"))
    }

    @Test
    fun `every command has an explanation`() {
        PcServerCommands.commands.forEach { item ->
            assertTrue("${item.title} needs a description", item.description.isNotBlank())
        }
    }
}
