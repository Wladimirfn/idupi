package com.idupi.app.data.phone.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `devices` command parsing (lan-devices T1): the Design's
 * `{ action: list|scan|pair|pin|do, id?, pin?, do?: { action, value? } }`.
 */
class DevicesCommandParserTest {

    private fun devices(raw: String): PhoneCommand.Devices =
        valid("""{"id":"phc-1","type":"devices","args":{$raw}}""") as PhoneCommand.Devices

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
    fun `list and scan take nothing else`() {
        assertEquals("list", devices(""""action":"list"""").action)
        assertEquals("scan", devices(""""action":"scan"""").action)
        assertEquals(
            "argumento no permitido",
            invalid("""{"id":"phc-1","type":"devices","args":""" +
                """{"action":"list","id":"lan-tv"}}""").error,
        )
        assertEquals(
            "argumento no permitido",
            invalid("""{"id":"phc-1","type":"devices","args":""" +
                """{"action":"scan","do":{"action":"power_off"}}}""").error,
        )
    }

    @Test
    fun `pair needs an id and takes no pin`() {
        val command = devices(""""action":"pair","id":"LG TV"""")
        assertEquals("pair", command.action)
        assertEquals("LG TV", command.deviceId)
        assertEquals(
            "falta el id",
            invalid("""{"id":"phc-1","type":"devices","args":{"action":"pair"}}""").error,
        )
        assertEquals(
            "argumento no permitido",
            invalid("""{"id":"phc-1","type":"devices","args":""" +
                """{"action":"pair","id":"lan-tv","pin":"123456"}}""").error,
        )
    }

    @Test
    fun `pin needs the code`() {
        val command = devices(""""action":"pin","id":"lan-tv","pin":"A1B2C3"""")
        assertEquals("pin", command.action)
        assertEquals("A1B2C3", command.pin)
        assertEquals(
            "falta el PIN",
            invalid("""{"id":"phc-1","type":"devices","args":""" +
                """{"action":"pin","id":"lan-tv"}}""").error,
        )
        assertEquals(
            "PIN inválido",
            invalid("""{"id":"phc-1","type":"devices","args":""" +
                """{"action":"pin","id":"lan-tv","pin":"12 34"}}""").error,
        )
    }

    @Test
    fun `do carries the common action and its value`() {
        val command = devices(
            """"action":"do","id":"lan-tv","do":{"action":"volume_set","value":"35"}"""
        )
        assertEquals("do", command.action)
        assertEquals("volume_set", command.doAction)
        assertEquals("35", command.doValue)

        val numeric = devices(
            """"action":"do","id":"lan-tv","do":{"action":"volume_set","value":35}"""
        )
        assertEquals("35", numeric.doValue)

        val phrase = devices(
            """"action":"do","id":"lan-tv","do":{"action":"abre youtube"}"""
        )
        assertEquals("abre youtube", phrase.doAction)
        assertNull(phrase.doValue)
    }

    @Test
    fun `do rejects bad shapes`() {
        assertEquals(
            "do inválido",
            invalid("""{"id":"phc-1","type":"devices","args":""" +
                """{"action":"do","id":"lan-tv","do":"power_off"}}""").error,
        )
        assertEquals(
            "do: falta la acción",
            invalid("""{"id":"phc-1","type":"devices","args":""" +
                """{"action":"do","id":"lan-tv","do":{}}}""").error,
        )
        assertEquals(
            "do: argumento desconocido: valor",
            invalid("""{"id":"phc-1","type":"devices","args":""" +
                """{"action":"do","id":"lan-tv","do":{"action":"x","valor":"y"}}}""").error,
        )
        assertEquals(
            "do: valor inválido",
            invalid("""{"id":"phc-1","type":"devices","args":""" +
                """{"action":"do","id":"lan-tv","do":{"action":"x","value":true}}}""").error,
        )
        assertEquals(
            "falta el id",
            invalid("""{"id":"phc-1","type":"devices","args":""" +
                """{"action":"do","do":{"action":"x"}}}""").error,
        )
    }

    @Test
    fun `rejects unknown actions keys and pins on do`() {
        assertEquals(
            "acción inválida",
            invalid("""{"id":"phc-1","type":"devices","args":{"action":"pause"}}""").error,
        )
        assertEquals(
            "argumento desconocido: extra",
            invalid("""{"id":"phc-1","type":"devices","args":""" +
                """{"action":"list","extra":1}}""").error,
        )
        assertEquals(
            "argumento no permitido",
            invalid("""{"id":"phc-1","type":"devices","args":""" +
                """{"action":"do","id":"lan-tv","pin":"123456",""" +
                """"do":{"action":"power_off"}}}""").error,
        )
    }

    @Test
    fun `set labels a device by room nickname or both`() {
        val room = devices(""""action":"set","id":"lan-tv","room":"Living"""")
        assertEquals("set", room.action)
        assertEquals("Living", room.room)
        assertNull(room.nickname)

        val nickname = devices(""""action":"set","id":"lan-tv","nickname":"Tele grande"""")
        assertEquals("Tele grande", nickname.nickname)
        assertNull(nickname.room)

        val both = devices(
            """"action":"set","id":"lan-tv","room":"Cuarto","nickname":"La del cuarto""""
        )
        assertEquals("Cuarto", both.room)
        assertEquals("La del cuarto", both.nickname)
    }

    @Test
    fun `set rejects missing and invalid labels`() {
        assertEquals(
            "falta la habitación o el apodo",
            invalid("""{"id":"phc-1","type":"devices","args":{"action":"set","id":"lan-tv"}}""")
                .error,
        )
        assertEquals(
            "habitación inválida",
            invalid(
                """{"id":"phc-1","type":"devices","args":{""" +
                    """"action":"set","id":"lan-tv","room":"${"x".repeat(41)}"}}"""
            ).error,
        )
        assertEquals(
            "apodo inválido",
            invalid(
                """{"id":"phc-1","type":"devices","args":{""" +
                    """"action":"set","id":"lan-tv","nickname":"${"y".repeat(41)}"}}"""
            ).error,
        )
        assertEquals(
            "argumento no permitido",
            invalid(
                """{"id":"phc-1","type":"devices","args":{""" +
                    """"action":"set","id":"lan-tv","room":"Living","pin":"123456"}}"""
            ).error,
        )
    }

    @Test
    fun `room and nickname are only allowed with set`() {
        assertEquals(
            "argumento no permitido",
            invalid(
                """{"id":"phc-1","type":"devices","args":{""" +
                    """"action":"pair","id":"lan-tv","room":"Living"}}"""
            ).error,
        )
        assertEquals(
            "argumento no permitido",
            invalid(
                """{"id":"phc-1","type":"devices","args":{""" +
                    """"action":"do","id":"lan-tv","nickname":"x","do":{"action":"power_off"}}}"""
            ).error,
        )
    }

    @Test
    fun `set carries no approval because it only labels`() {
        val command = devices(""""action":"set","id":"lan-tv","room":"Living"""")
        assertNull(command.approval)
    }

    @Test
    fun `do carries the owner-turn approval hints`() {
        val command = devices(
            """"action":"do","id":"lan-tv","do":{"action":"power_off"},""" +
                """"approvalId":"apr-1","approvalCategory":"device""""
        )
        assertEquals("apr-1", command.approval?.approvalId)
        assertEquals("device", command.approval?.category)
    }
}
