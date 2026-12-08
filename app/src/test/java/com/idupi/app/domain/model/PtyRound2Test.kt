package com.idupi.app.domain.model

import java.time.Instant
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Round 2 wire decoration of terminal items (`state`, `lastActivityAt`,
 * `title`) plus the pure display helpers the Terminales card and the follow
 * view use. Same Json configuration as the client, so an older server without
 * the new fields still decodes to defaults.
 */
class PtyRound2Test {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    @Test
    fun `parses the round 2 decoration fields`() {
        val payload = """
            {"id":"pty-1","pid":42,"alive":true,"state":"working",
             "lastActivityAt":"2026-12-06T12:00:05.000Z","title":"IDUPI"}
        """.trimIndent()

        val info = json.decodeFromString<PtyInfo>(payload)

        assertEquals("working", info.state)
        assertEquals("2026-12-06T12:00:05.000Z", info.lastActivityAt)
        assertEquals("IDUPI", info.title)
        assertEquals(PtyLiveState.WORKING, ptyLiveStateOf(info))
    }

    @Test
    fun `an older item defaults the round 2 fields`() {
        val info = json.decodeFromString<PtyInfo>("""{"id":"pty-2","alive":true}""")

        assertEquals("", info.state)
        assertNull(info.lastActivityAt)
        assertNull(info.title)
    }

    @Test
    fun `state falls back to alive, exit code and error`() {
        assertEquals(
            PtyLiveState.WORKING,
            ptyLiveStateOf(PtyInfo(id = "a", alive = true)),
        )
        assertEquals(
            PtyLiveState.CRASHED,
            ptyLiveStateOf(PtyInfo(id = "b", alive = false, exitCode = 1)),
        )
        assertEquals(
            PtyLiveState.CRASHED,
            ptyLiveStateOf(PtyInfo(id = "c", alive = false, error = "spawn failed")),
        )
        assertEquals(
            PtyLiveState.FINISHED,
            ptyLiveStateOf(PtyInfo(id = "d", alive = false, exitCode = 0)),
        )
        assertEquals(
            PtyLiveState.FINISHED,
            ptyLiveStateOf(PtyInfo(id = "e", alive = false)),
        )
    }

    @Test
    fun `an explicit state wins over the derived one`() {
        val pty = PtyInfo(id = "p", alive = true, state = "idle")
        assertEquals(PtyLiveState.IDLE, ptyLiveStateOf(pty))
    }

    @Test
    fun `the server title wins over the context project`() {
        val display = ptyDisplay(
            PtyInfo(
                id = "p",
                title = "Servidor nuevo",
                context = PtyContext(project = "IDUPI"),
            )
        )
        assertEquals("Servidor nuevo", display.title)
    }

    @Test
    fun `relative activity reads seconds, minutes, hours and days`() {
        val base = Instant.parse("2026-12-06T12:00:00Z").toEpochMilli()

        assertEquals("hace 5 s", relativeLastActivity("2026-12-06T11:59:55Z", base))
        assertEquals("hace 3 min", relativeLastActivity("2026-12-06T11:57:00Z", base))
        assertEquals("hace 2 h", relativeLastActivity("2026-12-06T10:00:00Z", base))
        assertEquals("hace 4 d", relativeLastActivity("2026-12-02T12:00:00Z", base))
        assertEquals("ahora", relativeLastActivity("2026-12-06T12:00:30Z", base))
    }

    @Test
    fun `a missing or malformed activity timestamp yields null`() {
        assertNull(relativeLastActivity(null))
        assertNull(relativeLastActivity("  "))
        assertNull(relativeLastActivity("not-a-date"))
    }

    @Test
    fun `an idle terminal is neither working nor crashed`() {
        assertTrue(ptyLiveStateOf(PtyInfo(id = "p", state = "idle")) == PtyLiveState.IDLE)
        assertFalse(ptyLiveStateOf(PtyInfo(id = "p", state = "idle")) == PtyLiveState.WORKING)
    }
}
