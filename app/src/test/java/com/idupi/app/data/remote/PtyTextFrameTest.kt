package com.idupi.app.data.remote

import com.idupi.app.domain.model.PtyTextEvent
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `GET /api/v1/pty/{id}/text` frame decoding: the three events the follow view
 * consumes (`tail`, `lines`, `exit`), plus unknown/malformed frames that must
 * be skipped instead of breaking the stream.
 */
class PtyTextFrameTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `tail decodes the replay lines`() {
        val event = parsePtyTextFrame(json, "tail", """{"lines":["a","b"]}""")

        assertTrue(event is PtyTextEvent.Tail)
        assertEquals(listOf("a", "b"), (event as PtyTextEvent.Tail).lines)
    }

    @Test
    fun `lines decodes new complete lines`() {
        val event = parsePtyTextFrame(json, "lines", """{"lines":["ps> dir"]}""")

        assertTrue(event is PtyTextEvent.Lines)
        assertEquals(listOf("ps> dir"), (event as PtyTextEvent.Lines).lines)
    }

    @Test
    fun `exit decodes the exit code, including null`() {
        assertEquals(
            PtyTextEvent.Exit(0),
            parsePtyTextFrame(json, "exit", """{"exitCode":0}"""),
        )
        assertEquals(
            PtyTextEvent.Exit(null),
            parsePtyTextFrame(json, "exit", """{"exitCode":null}"""),
        )
    }

    @Test
    fun `unknown events are ignored`() {
        assertNull(parsePtyTextFrame(json, "heartbeat", """{"lines":[]}"""))
        assertNull(parsePtyTextFrame(json, null, """{"lines":[]}"""))
    }

    @Test
    fun `malformed json is skipped, not fatal`() {
        assertNull(parsePtyTextFrame(json, "tail", "{\"lines\":[\"unterminated\""))
        assertNull(parsePtyTextFrame(json, "lines", "not json"))
    }
}
