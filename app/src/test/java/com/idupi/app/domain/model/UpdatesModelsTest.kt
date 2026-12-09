package com.idupi.app.domain.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wire-shape coverage for the updates inbox models (updates-inbox T5, S9).
 *
 * The server keeps adding fields (name/kind/source/usedBy/notes arrived after
 * the first feed contract), so every model is parsed leniently like the rest
 * of the app: `ignoreUnknownKeys` plus defaults on every field. These tests
 * feed the exact server documents and pin the one derived rule the UI depends
 * on: the inbox counts items with `updateAvailable` or `status: broken` (S8,
 * "nothing shows when everything is current").
 */
class UpdatesModelsTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    @Test
    fun `the feed parses the server shape, including fields added later`() {
        val raw = """
            {
              "items": [
                {
                  "id": "npm:@google/gemini-cli",
                  "name": "@google/gemini-cli",
                  "kind": "npm",
                  "source": "npm",
                  "installed": "0.1.0",
                  "latest": "0.2.0",
                  "updateAvailable": true,
                  "usedBy": ["opencode", "gentle-ai"],
                  "update": ["npm", "install", "-g", "@google/gemini-cli@latest"],
                  "status": "ok",
                  "notesUrl": "https://example.test/notes",
                  "notes": [],
                  "futureField": {"still": "ignored"}
                },
                {
                  "id": "mcp:broken-launcher",
                  "name": "broken-launcher",
                  "kind": "mcp",
                  "source": "mcp",
                  "installed": "1.0.0",
                  "latest": null,
                  "updateAvailable": false,
                  "usedBy": [],
                  "update": null,
                  "status": "broken",
                  "notesUrl": null,
                  "notes": ["El lanzador no existe"]
                }
              ],
              "tracked": 2,
              "refreshedAt": "2026-12-10T00:00:00.000Z",
              "refreshing": false,
              "error": null
            }
        """.trimIndent()

        val feed = json.decodeFromString<UpdatesFeed>(raw)

        assertEquals(2, feed.tracked)
        assertEquals("2026-12-10T00:00:00.000Z", feed.refreshedAt)
        assertFalse(feed.refreshing)
        assertNull(feed.error)
        val npm = feed.items.first()
        assertEquals(listOf("opencode", "gentle-ai"), npm.usedBy)
        assertTrue(npm.canApply)
        assertEquals(2, feed.inboxCount)
        assertTrue(feed.items.last().isBroken)
    }

    @Test
    fun `a feed error block is parsed instead of failing the load`() {
        val raw = """
            {
              "items": [],
              "tracked": 0,
              "refreshedAt": null,
              "refreshing": false,
              "error": {"code": "IDUPI_CLI_FAILED", "message": "idu-pi no responde"}
            }
        """.trimIndent()

        val feed = json.decodeFromString<UpdatesFeed>(raw)

        assertEquals("IDUPI_CLI_FAILED", feed.error?.code)
        assertEquals("idu-pi no responde", feed.error?.message)
        assertEquals(0, feed.inboxCount)
    }

    @Test
    fun `an item with update null cannot be applied`() {
        val item = UpdateItem(
            id = "npm-pin:@upstash/context7-mcp",
            updateAvailable = true,
            update = null,
            notes = listOf("Fijado en package.json"),
        )

        assertFalse(item.canApply)
        assertTrue(item.contributesToInbox())
    }

    @Test
    fun `an item without a newer version and not broken stays out of the inbox`() {
        val item = UpdateItem(
            id = "npm:gentle-ai",
            installed = "1.4.0",
            latest = "1.4.0",
            updateAvailable = false,
            update = listOf("npm", "install", "-g", "gentle-ai@latest"),
        )

        assertFalse(item.contributesToInbox())
    }

    @Test
    fun `notes parse as releases newest first`() {
        val raw = """
            {
              "id": "npm:@google/gemini-cli",
              "url": "https://example.test/notes",
              "releases": [
                {"version": "0.2.0", "body": "Arregla el arranque."},
                {"version": "0.1.5", "body": "Menos memoria."}
              ]
            }
        """.trimIndent()

        val notes = json.decodeFromString<UpdateNotes>(raw)

        assertEquals(2, notes.releases.size)
        assertEquals("0.2.0", notes.releases.first().version)
        assertEquals("Arregla el arranque.", notes.releases.first().body)
    }

    @Test
    fun `the summary parses pending, ready and failed`() {
        val pending = json.decodeFromString<UpdateSummary>("""{"status":"pending"}""")
        val ready = json.decodeFromString<UpdateSummary>(
            """{"status":"ready","text":"Resumen listo.","error":null}"""
        )
        val failed = json.decodeFromString<UpdateSummary>(
            """{"status":"failed","text":"","error":"el agente no respondió"}"""
        )

        assertEquals(UpdateSummary.STATUS_PENDING, pending.status)
        assertEquals("Resumen listo.", ready.text)
        assertEquals("el agente no respondió", failed.error)
        assertTrue(ready.isReady)
        assertTrue(failed.isFailed)
    }

    @Test
    fun `the job parses queued items and the awaiting confirmation state`() {
        val raw = """
            {
              "id": "job-1",
              "origin": "owner",
              "status": "awaiting_confirmation",
              "createdAt": "2026-12-10T00:00:00.000Z",
              "startedAt": "2026-12-10T00:00:01.000Z",
              "finishedAt": null,
              "items": [
                {
                  "id": "npm:@google/gemini-cli",
                  "name": "@google/gemini-cli",
                  "from": "0.1.0",
                  "to": "0.2.0",
                  "verdict": "review",
                  "status": "awaiting_confirmation",
                  "code": null,
                  "note": "Cambio de versión mayor.",
                  "outputTail": null
                }
              ]
            }
        """.trimIndent()

        val job = json.decodeFromString<UpdateJob>(raw)

        assertEquals(UpdateJob.STATUS_AWAITING_CONFIRMATION, job.status)
        assertTrue(job.isAwaitingConfirmation)
        assertFalse(job.isFinished)
        val item = job.items.first()
        assertEquals("review", item.verdict)
        assertEquals("Cambio de versión mayor.", item.note)
        assertEquals(1, job.awaitingConfirmationIds().size)
    }

    @Test
    fun `a done job reports finished`() {
        val job = json.decodeFromString<UpdateJob>(
            """{"id":"job-1","origin":"owner","status":"done","items":[]}"""
        )

        assertTrue(job.isFinished)
        assertFalse(job.isAwaitingConfirmation)
        assertTrue(job.awaitingConfirmationIds().isEmpty())
    }

    @Test
    fun `settings parse with a safe default`() {
        assertEquals(false, json.decodeFromString<UpdatesSettings>("{}").autoUpdate)
        assertEquals(true, json.decodeFromString<UpdatesSettings>("""{"autoUpdate":true}""").autoUpdate)
    }
}
