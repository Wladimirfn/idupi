package com.idupi.app.data.phone.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `media` command parsing (presentations F1): list reads recent images with
 * fixed filters; pull carries 1..30 MediaStore ids. Mirrors phone-store.mjs.
 */
class MediaCommandParserTest {

    private fun media(raw: String): PhoneCommand.Media =
        valid("""{"id":"phc-1","type":"media","args":{$raw}}""") as PhoneCommand.Media

    private fun valid(raw: String): PhoneCommand {
        val result = CommandParser.parse(raw)
        assertTrue("expected valid, got $result", result is CommandParseResult.Valid)
        return (result as CommandParseResult.Valid).command
    }

    private fun invalid(raw: String): CommandParseResult.Invalid {
        val result = CommandParser.parse(raw)
        assertTrue("expected invalid, got $result", result is CommandParseResult.Invalid)
        return result as CommandParseResult.Invalid
    }

    @Test
    fun `list defaults to every source and thirty images`() {
        val command = media(""""action":"list"""")
        assertEquals("list", command.action)
        assertEquals("all", command.app)
        assertEquals(null, command.sinceMinutes)
        assertEquals(30, command.limit)
    }

    @Test
    fun `list takes the app filter, since minutes and limit`() {
        val command = media(
            """"action":"list","app":"whatsapp","since":240,"limit":12"""
        )
        assertEquals("whatsapp", command.app)
        assertEquals(240, command.sinceMinutes)
        assertEquals(12, command.limit)
    }

    @Test
    fun `pull keeps unique numeric ids`() {
        val command = media(""""action":"pull","ids":["12","13","12"]""")
        assertEquals("pull", command.action)
        assertEquals(listOf("12", "13"), command.ids)
    }

    @Test
    fun `unknown arguments and bad filters are refused`() {
        for (raw in listOf(
            """"action":"list","app":"gallery"""",
            """"action":"list","since":0""",
            """"action":"list","since":"hoy"""",
            """"action":"list","limit":61""",
            """"action":"list","ids":["1"]""",
            """"action":"pull"""",
            """"action":"pull","ids":[]""",
            """"action":"pull","ids":["abc"]""",
            """"action":"pull","ids":["-1"]""",
            """"action":"pull","ids":["1"],"app":"camera"""",
            """"action":"nope"""",
        )) {
            assertTrue("expected invalid: $raw", invalid(
                """{"id":"phc-1","type":"media","args":{$raw}}"""
            ).error.isNotEmpty())
        }
        assertEquals(
            "falta la acción",
            invalid("""{"id":"phc-1","type":"media","args":{}}""").error,
        )
    }
}
