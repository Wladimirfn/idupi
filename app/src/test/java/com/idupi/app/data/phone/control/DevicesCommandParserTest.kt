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
    fun `care parses the four operations`() {
        listOf("options", "info", "updates", "optimize").forEach { op ->
            val command = devices(""""action":"care","id":"lan-tv","op":"$op"""")
            assertEquals("care", command.action)
            assertEquals(op, command.op)
        }
        assertEquals(
            "falta la operación",
            invalid("""{"id":"phc-1","type":"devices","args":{"action":"care","id":"lan-tv"}}""")
                .error,
        )
        assertEquals(
            "operación inválida",
            invalid("""{"id":"phc-1","type":"devices","args":""" +
                """{"action":"care","id":"lan-tv","op":"magia"}}""").error,
        )
    }

    @Test
    fun `explain apply and revert carry one care key`() {
        listOf("explain", "apply", "revert").forEach { action ->
            val command = devices(""""action":"$action","id":"lan-tv","key":"lg.promotion.ssap"""")
            assertEquals(action, command.action)
            assertEquals("lg.promotion.ssap", command.careKey)
        }
        assertEquals(
            "falta la clave",
            invalid("""{"id":"phc-1","type":"devices","args":{"action":"apply","id":"lan-tv"}}""")
                .error,
        )
        assertEquals(
            "clave inválida",
            invalid("""{"id":"phc-1","type":"devices","args":""" +
                """{"action":"apply","id":"lan-tv","key":"clave con espacios"}}""").error,
        )
    }

    @Test
    fun `adb pair takes host port and six digit code`() {
        val pair = devices(
            """"action":"adb-pair","id":"lan-gtv","host":"192.168.1.40","port":37123,"code":"123456""""
        )
        assertEquals("adb-pair", pair.action)
        assertEquals("192.168.1.40", pair.host)
        assertEquals(37123, pair.port)
        assertEquals("123456", pair.code)

        val noHost = devices(""""action":"adb-pair","id":"lan-gtv","port":37123,"code":"123456"""")
        assertNull(noHost.host)
        assertEquals(
            "falta el puerto",
            invalid("""{"id":"phc-1","type":"devices","args":""" +
                """{"action":"adb-pair","id":"lan-gtv","code":"123456"}}""").error,
        )
        assertEquals(
            "código inválido",
            invalid("""{"id":"phc-1","type":"devices","args":""" +
                """{"action":"adb-pair","id":"lan-gtv","port":37123,"code":"12AB56"}}""").error,
        )
        assertEquals(
            "puerto inválido",
            invalid("""{"id":"phc-1","type":"devices","args":""" +
                """{"action":"adb-pair","id":"lan-gtv","port":70000,"code":"123456"}}""").error,
        )
    }

    @Test
    fun `adb connect takes an optional port and adb shell one command`() {
        val connect = devices(""""action":"adb-connect","id":"lan-gtv"""")
        assertNull(connect.port)
        assertEquals(
            4444,
            devices(""""action":"adb-connect","id":"lan-gtv","port":4444""").port,
        )
        assertEquals(
            "puerto inválido",
            invalid("""{"id":"phc-1","type":"devices","args":""" +
                """{"action":"adb-connect","id":"lan-gtv","port":0}}""").error,
        )
        val shell = devices(""""action":"adb-shell","id":"lan-gtv","cmd":"getprop ro.product.model"""")
        assertEquals("getprop ro.product.model", shell.cmd)
        assertEquals(
            "falta el comando",
            invalid("""{"id":"phc-1","type":"devices","args":""" +
                """{"action":"adb-shell","id":"lan-gtv"}}""").error,
        )
        assertEquals(
            "comando demasiado largo",
            invalid(
                """{"id":"phc-1","type":"devices","args":{""" +
                    """"action":"adb-shell","id":"lan-gtv","cmd":"${"x".repeat(2001)}"}}"""
            ).error,
        )
    }

    @Test
    fun `care keys are only accepted by care actions`() {
        assertEquals(
            "argumento no permitido",
            invalid("""{"id":"phc-1","type":"devices","args":""" +
                """{"action":"list","op":"info"}}""").error,
        )
        assertEquals(
            "argumento no permitido",
            invalid("""{"id":"phc-1","type":"devices","args":""" +
                """{"action":"set","id":"lan-tv","key":"x"}}""").error,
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

    @Test
    fun `get takes an id and an optional sensor key`() {
        val all = devices(""""action":"get","id":"xiaomi:305419896"""")
        assertEquals("get", all.action)
        assertEquals("xiaomi:305419896", all.deviceId)
        assertNull(all.sensor)

        val one = devices(""""action":"get","id":"xiaomi:1","sensor":"humidity"""")
        assertEquals("humidity", one.sensor)

        assertEquals(
            "falta el id",
            invalid("""{"id":"phc-1","type":"devices","args":{"action":"get"}}""").error,
        )
        assertEquals(
            "sensor inválido",
            invalid("""{"id":"phc-1","type":"devices","args":""" +
                """{"action":"get","id":"xiaomi:1","sensor":"a"}}""").error,
        )
        assertEquals(
            "sensor inválido",
            invalid("""{"id":"phc-1","type":"devices","args":""" +
                """{"action":"get","id":"xiaomi:1","sensor":"temperatura del aire"}}""").error,
        )
        assertEquals(
            "argumento no permitido",
            invalid("""{"id":"phc-1","type":"devices","args":""" +
                """{"action":"get","id":"xiaomi:1","room":"Living"}}""").error,
        )
    }

    @Test
    fun `a sensor is only accepted by get`() {
        assertEquals(
            "argumento no permitido",
            invalid("""{"id":"phc-1","type":"devices","args":""" +
                """{"action":"list","sensor":"humidity"}}""").error,
        )
        assertEquals(
            "argumento no permitido",
            invalid("""{"id":"phc-1","type":"devices","args":""" +
                """{"action":"do","id":"x","do":{"action":"power"},"sensor":"humidity"}}""").error,
        )
    }

    @Test
    fun `the Xiaomi actions ride the existing do shape`() {
        for (action in listOf(
            "power",
            "mode",
            "fan_level",
            "brightness",
            "target_temperature",
            "action",
        )) {
            val command = devices(
                """"action":"do","id":"xiaomi:1","do":{"action":"$action","value":"2"}"""
            )
            assertEquals("do", command.action)
            assertEquals(action, command.doAction)
            assertEquals("2", command.doValue)
        }
    }
}
