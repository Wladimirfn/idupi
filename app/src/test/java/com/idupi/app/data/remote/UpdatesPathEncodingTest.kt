package com.idupi.app.data.remote

import io.ktor.http.Url
import java.net.URLDecoder
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * RED-first coverage for the updates id path encoding (updates-inbox T5, S9).
 *
 * Feed ids contain ':', '/' and '@' (`npm:@google/gemini-cli`,
 * `winget:Git.Git`). An unencoded '/' turns one id into two path segments and
 * the server answers 404, so every id MUST travel as ONE percent-encoded path
 * segment. There is no Ktor MockEngine in this project, so the last tests pin
 * what Ktor's own URL parser does with the encoded segment: the exact path
 * `RealIduPiClient.send()` puts on the wire.
 */
class UpdatesPathEncodingTest {

    @Test
    fun `an npm scoped id stays one path segment`() {
        assertEquals(
            "npm%3A%40google%2Fgemini-cli",
            updatesPathSegment("npm:@google/gemini-cli"),
        )
    }

    @Test
    fun `a winget id encodes the colon and keeps the dots`() {
        assertEquals("winget%3AGit.Git", updatesPathSegment("winget:Git.Git"))
    }

    @Test
    fun `plain ids are left readable`() {
        assertEquals("gentle-ai", updatesPathSegment("gentle-ai"))
        assertEquals("engram", updatesPathSegment("engram"))
    }

    @Test
    fun `spaces and percent signs are encoded, never a literal plus`() {
        assertEquals("a%20b", updatesPathSegment("a b"))
        assertEquals("100%25", updatesPathSegment("100%"))
    }

    @Test
    fun `the encoded segment round-trips back to the original id`() {
        val ids = listOf(
            "npm:@google/gemini-cli",
            "winget:Git.Git",
            "mcp:some/server@launcher",
            "npm-pin:@upstash/context7-mcp",
        )
        ids.forEach { id ->
            assertEquals(id, URLDecoder.decode(updatesPathSegment(id), "UTF-8"))
        }
    }

    @Test
    fun `Ktor keeps the encoded id as a single segment in the request path`() {
        val url = Url(
            "http://10.0.2.2:8788/api/v1/updates/" +
                updatesPathSegment("npm:@google/gemini-cli") +
                "/notes"
        )

        assertEquals(
            "/api/v1/updates/npm%3A%40google%2Fgemini-cli/notes",
            url.encodedPath,
        )
        val segment = url.encodedPath
            .removePrefix("/api/v1/updates/")
            .removeSuffix("/notes")
        assertEquals("npm:@google/gemini-cli", URLDecoder.decode(segment, "UTF-8"))
    }

    @Test
    fun `a summary path is built with the same single segment`() {
        val url = Url(
            "http://10.0.2.2:8788/api/v1/updates/" +
                updatesPathSegment("winget:Git.Git") +
                "/summary"
        )

        assertEquals("/api/v1/updates/winget%3AGit.Git/summary", url.encodedPath)
    }
}
