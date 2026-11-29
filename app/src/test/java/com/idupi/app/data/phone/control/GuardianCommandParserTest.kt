package com.idupi.app.data.phone.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `guardian` command parsing (phone-guardian T2). The watch list is owned by
 * the app; the command only names one of the four actions plus the exact
 * arguments that action needs.
 */
class GuardianCommandParserTest {

    private fun guardian(raw: String): PhoneCommand.Guardian =
        valid("""{"id":"phc-1","type":"guardian","args":{$raw}}""") as PhoneCommand.Guardian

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
    fun `list and run take no package or level`() {
        assertEquals("list", guardian(""""action":"list"""").action)
        assertEquals("run", guardian(""""action":"run"""").action)
        assertNull(guardian(""""action":"list"""").packageName)
        assertEquals(
            "argumento no permitido",
            invalid("""{"id":"phc-1","type":"guardian","args":""" +
                """{"action":"list","package":"com.example.app"}}""").error,
        )
        assertEquals(
            "argumento no permitido",
            invalid("""{"id":"phc-1","type":"guardian","args":""" +
                """{"action":"run","level":"strict"}}""").error,
        )
    }

    @Test
    fun `add needs the package and one known level`() {
        val command = guardian(
            """"action":"add","package":"com.example.app","level":"strict""""
        )
        assertEquals("add", command.action)
        assertEquals("com.example.app", command.packageName)
        assertEquals("strict", command.level)

        assertEquals(
            "falta el paquete",
            invalid("""{"id":"phc-1","type":"guardian","args":{"action":"add","level":"strict"}}""")
                .error,
        )
        assertEquals(
            "nivel inválido",
            invalid("""{"id":"phc-1","type":"guardian","args":{"action":"add","package":"com.example.app"}}""")
                .error,
        )
        assertEquals(
            "nivel inválido",
            invalid(
                """{"id":"phc-1","type":"guardian","args":""" +
                    """{"action":"add","package":"com.example.app","level":"extreme"}}"""
            ).error,
        )
        assertEquals(
            "paquete inválido",
            invalid("""{"id":"phc-1","type":"guardian","args":{"action":"add","package":"whatsapp","level":"strict"}}""")
                .error,
        )
    }

    @Test
    fun `remove takes only the package`() {
        val command = guardian(""""action":"remove","package":"com.example.app"""")
        assertEquals("remove", command.action)
        assertEquals("com.example.app", command.packageName)

        assertEquals(
            "falta el paquete",
            invalid("""{"id":"phc-1","type":"guardian","args":{"action":"remove"}}""").error,
        )
        assertEquals(
            "argumento no permitido",
            invalid(
                """{"id":"phc-1","type":"guardian","args":""" +
                    """{"action":"remove","package":"com.example.app","level":"strict"}}"""
            ).error,
        )
    }

    @Test
    fun `rejects unknown actions and keys`() {
        assertEquals(
            "acción inválida",
            invalid("""{"id":"phc-1","type":"guardian","args":{"action":"pause"}}""").error,
        )
        assertEquals(
            "argumento desconocido: extra",
            invalid("""{"id":"phc-1","type":"guardian","args":{"action":"list","extra":1}}""")
                .error,
        )
        assertEquals(
            "falta la acción",
            invalid("""{"id":"phc-1","type":"guardian","args":{}}""").error,
        )
    }

    @Test
    fun `add carries the owner-turn approval hints`() {
        val command = guardian(
            """"action":"add","package":"com.example.app","level":"strict",""" +
                """"approvalId":"apr-1","approvalCategory":"optimization""""
        )
        assertNotNull(command.approval)
        assertEquals("apr-1", command.approval?.approvalId)
        assertEquals("optimization", command.approval?.category)
    }
}
