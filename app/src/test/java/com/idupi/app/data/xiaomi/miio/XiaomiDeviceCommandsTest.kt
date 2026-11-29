package com.idupi.app.data.xiaomi.miio

import com.idupi.app.data.xiaomi.home.XiaomiLanIds
import com.idupi.app.data.xiaomi.store.XiaomiStoredDevice
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * `devices` surfaces for Xiaomi devices, driven through a fake miIO client and
 * the real spec fixtures: list rows with the values the agent may send, and
 * every do/get the server can issue today.
 */
class XiaomiDeviceCommandsTest {

    private val dir: File = tempCacheDir("xiao-cmd")
    private val purifierUrn = "urn:miot-spec-v2:device:air-purifier:0000A007:zhimi-mb5:1"
    private val lampUrn = "urn:miot-spec-v2:device:light:0000A001:yeelink-lamp4:1"
    private val acUrn = "urn:miot-spec-v2:device:air-conditioner:0000A004:zhimi-za2:1"
    private val http = FakeMiotHttp(
        urnByModel = mapOf(
            "zhimi.airp.mb5" to purifierUrn,
            "yeelink.light.lamp4" to lampUrn,
            "zhimi.aircondition.za2" to acUrn,
        ),
        fixturesByUrn = mapOf(
            purifierUrn to "zhimi-airp-mb5",
            lampUrn to "yeelink-lamp4",
            acUrn to "zhimi-aircondition-za2",
        ),
    )
    private val specs = MiotSpecRepository(cacheDir = dir, http = http, clock = System::currentTimeMillis)

    private fun device(
        did: String = "305419896",
        model: String = "zhimi.airp.mb5",
        token: String = "00112233445566778899aabbccddeeff",
        name: String = "Purificador",
        ip: String = "192.168.1.20",
    ) = XiaomiStoredDevice(
        did = did,
        name = name,
        model = model,
        mac = "AA:BB:CC:DD:EE:02",
        ip = ip,
        token = token,
        home = "Casa",
    )

    private fun purifierValues() = mutableMapOf(
        "2.1" to bool(true),
        "2.4" to number(0),
        "2.5" to number(2),
        "3.1" to number(48),
        "3.4" to number(12),
        "3.7" to number(21.4),
        "4.1" to number(80),
        "13.2" to number(1),
    )

    private fun commands(
        devices: List<XiaomiStoredDevice>,
        client: FakeMiioControl,
    ): XiaomiDeviceCommands {
        val controller = XiaomiDeviceController(specs) { client }
        return XiaomiDeviceCommands({ devices }, controller, specs)
    }

    @Test
    fun `the list row carries the model and every controllable value`() = runTest {
        val rows = commands(listOf(device()), FakeMiioControl()).rows()
        assertEquals(1, rows.size)
        val row = rows.single()
        assertEquals(XiaomiLanIds.of("305419896"), row.lanId)
        assertEquals("zhimi.airp.mb5", row.model)
        assertEquals("192.168.1.20", row.ip)
        assertFalse(row.cloudOnly)
        assertTrue(row.controls.contains("power=on|off"))
        assertTrue(row.controls.contains("mode=0:Automático,1:Dormir,2:Favorito,3:Manual"))
        assertTrue(row.controls.contains("fan_level=1:Nivel 1,2:Nivel 2,3:Nivel 3"))
        assertTrue(row.controls.contains("sensors="))
        assertTrue(row.controls.contains("relative-humidity"))
        assertTrue(row.controls.contains("actions=toggle,reset-filter-life"))
    }

    @Test
    fun `ble devices never appear in the list`() = runTest {
        val ble = device(did = "blt.3.1abc", model = "xiaomi.scales.ms113", token = "")
        val rows = commands(listOf(ble), FakeMiioControl()).rows()
        assertTrue(rows.isEmpty())
    }

    @Test
    fun `cloud only devices are marked and have no controls`() = runTest {
        val rows = commands(
            listOf(device(token = "0".repeat(32))),
            FakeMiioControl(helloResult = MiioResult.Unreachable()),
        ).rows()
        assertTrue(rows.single().cloudOnly)
        assertEquals("-", rows.single().controls)
    }

    @Test
    fun `power on writes the on property and reports it`() = runTest {
        val client = FakeMiioControl(values = purifierValues())
        val result = commands(listOf(device()), client)
            .doAction(XiaomiLanIds.of("305419896"), "power", "on")
        assertTrue(result.text, result.ok)
        assertEquals(1, client.writes.size)
        assertEquals(2, client.writes.single().siid)
        assertEquals(1, client.writes.single().piid)
        assertEquals(JsonPrimitive(true), client.writes.single().value)
        assertTrue(result.text.contains("encendido"))

        commands(listOf(device()), client).doAction(XiaomiLanIds.of("305419896"), "power", "off")
        assertEquals(JsonPrimitive(false), client.writes.last().value)
    }

    @Test
    fun `power accepts the on off aliases the TV vocabulary uses`() = runTest {
        val client = FakeMiioControl(values = purifierValues())
        val commands = commands(listOf(device()), client)
        assertTrue(commands.doAction(XiaomiLanIds.of("305419896"), "power_off", null).ok)
        assertEquals(JsonPrimitive(false), client.writes.single().value)
    }

    @Test
    fun `mode accepts the value or the label`() = runTest {
        val client = FakeMiioControl(values = purifierValues())
        val commands = commands(listOf(device()), client)
        val id = XiaomiLanIds.of("305419896")

        assertTrue(commands.doAction(id, "mode", "2").ok)
        assertEquals(JsonPrimitive(2), client.writes.last().value)
        assertTrue(commands.doAction(id, "mode", "dormir").ok)
        assertEquals(JsonPrimitive(1), client.writes.last().value)
    }

    @Test
    fun `an invalid mode fails without writing`() = runTest {
        val client = FakeMiioControl(values = purifierValues())
        val result = commands(listOf(device()), client)
            .doAction(XiaomiLanIds.of("305419896"), "mode", "turbo")
        assertFalse(result.ok)
        assertTrue(result.text.contains("Usa:"))
        assertTrue(client.writes.isEmpty())
    }

    @Test
    fun `fan level and brightness write their properties`() = runTest {
        val purifier = FakeMiioControl(values = purifierValues())
        commands(listOf(device()), purifier)
            .doAction(XiaomiLanIds.of("305419896"), "fan_level", "3")
        assertEquals(2, purifier.writes.single().siid)
        assertEquals(5, purifier.writes.single().piid)
        assertEquals(JsonPrimitive(3), purifier.writes.single().value)

        val lamp = FakeMiioControl(
            values = mutableMapOf("2.1" to bool(false), "2.2" to number(10), "2.3" to number(3000)),
        )
        val lampDevice = device(
            did = "123456",
            model = "yeelink.light.lamp4",
            name = "Lámpara",
        )
        val result = commands(listOf(lampDevice), lamp).doAction(
            XiaomiLanIds.of("123456"),
            "brightness",
            "60",
        )
        assertTrue(result.text, result.ok)
        assertEquals(2, lamp.writes.single().siid)
        assertEquals(2, lamp.writes.single().piid)
        assertEquals(JsonPrimitive(60), lamp.writes.single().value)
    }

    @Test
    fun `target temperature writes the range value`() = runTest {
        val client = FakeMiioControl(
            values = mutableMapOf("2.1" to bool(true), "2.3" to number(20), "4.1" to number(22)),
        )
        val ac = device(did = "777", model = "zhimi.aircondition.za2", name = "Aire")
        val result = commands(listOf(ac), client).doAction(
            XiaomiLanIds.of("777"),
            "target_temperature",
            "24",
        )
        assertTrue(result.text, result.ok)
        assertEquals(3, client.writes.single().piid)
        assertEquals(JsonPrimitive(24), client.writes.single().value)
    }

    @Test
    fun `a value outside the range is refused`() = runTest {
        val client = FakeMiioControl(values = mutableMapOf("2.1" to bool(true), "2.3" to number(20)))
        val ac = device(did = "777", model = "zhimi.aircondition.za2", name = "Aire")
        val result = commands(listOf(ac), client).doAction(
            XiaomiLanIds.of("777"),
            "target_temperature",
            "40",
        )
        assertFalse(result.ok)
        assertTrue(result.text.contains("16 a 32"))
        assertTrue(client.writes.isEmpty())
    }

    @Test
    fun `a spec action goes to the device action method`() = runTest {
        val client = FakeMiioControl(values = purifierValues())
        val result = commands(listOf(device()), client).doAction(
            XiaomiLanIds.of("305419896"),
            "action",
            "reset-filter-life",
        )
        assertTrue(result.text, result.ok)
        assertEquals(4, client.actions.single().siid)
        assertEquals(1, client.actions.single().aiid)
    }

    @Test
    fun `get returns every sensor with its unit`() = runTest {
        val result = commands(listOf(device()), FakeMiioControl(values = purifierValues()))
            .sensors(XiaomiLanIds.of("305419896"), null)
        assertTrue(result.text, result.ok)
        assertTrue(result.text.contains("temperature=21.4 °C"))
        assertTrue(result.text.contains("humidity=48 %"))
        assertTrue(result.text.contains("pm25=12 µg/m³"))
        assertTrue(result.text.contains("filter_life=80 %"))
    }

    @Test
    fun `get with one sensor returns one line and accepts aliases`() = runTest {
        val commands = commands(listOf(device()), FakeMiioControl(values = purifierValues()))
        val id = XiaomiLanIds.of("305419896")
        assertEquals("humidity=48 %", commands.sensors(id, "humidity").text)
        assertEquals("temperature=21.4 °C", commands.sensors(id, "temperatura").text)
        val unknown = commands.sensors(id, "presión")
        assertFalse(unknown.ok)
        assertTrue(unknown.text.contains("temperature"))
    }

    @Test
    fun `info prints power mode and sensors`() = runTest {
        val result = commands(listOf(device()), FakeMiioControl(values = purifierValues()))
            .doAction(XiaomiLanIds.of("305419896"), "info", null)
        assertTrue(result.ok)
        assertTrue(result.text.contains("power=Encendido"))
        assertTrue(result.text.contains("mode=Automático"))
        assertTrue(result.text.contains("temperature=21.4 °C"))
    }

    @Test
    fun `an unreachable device answers the cloud-only sentence`() = runTest {
        val client = FakeMiioControl(
            helloResult = MiioResult.Unreachable(),
            values = purifierValues(),
        )
        val result = commands(listOf(device()), client)
            .doAction(XiaomiLanIds.of("305419896"), "power", "on")
        assertFalse(result.ok)
        assertTrue(result.text.contains("Solo por la nube (próximamente)"))
        assertTrue(client.writes.isEmpty())
    }

    @Test
    fun `a rejected token asks to import the account again`() = runTest {
        val client = FakeMiioControl(helloResult = MiioResult.TokenRejected)
        val result = commands(listOf(device()), client)
            .doAction(XiaomiLanIds.of("305419896"), "power", "on")
        assertFalse(result.ok)
        assertTrue(result.text.contains("importar"))
    }

    @Test
    fun `non MiOT firmware is reported`() = runTest {
        val client = FakeMiioControl(readError = MiioResult.MethodNotFound)
        val result = commands(listOf(device()), client)
            .doAction(XiaomiLanIds.of("305419896"), "power", "on")
        assertFalse(result.ok)
        assertTrue(result.text.contains("MiOT"))
    }

    @Test
    fun `an unknown device id is refused`() = runTest {
        val result = commands(listOf(device()), FakeMiioControl())
            .doAction("xiaomi:nope", "power", "on")
        assertFalse(result.ok)
        assertTrue(result.text.contains("No conozco"))
        assertNull(
            commands(listOf(device()), FakeMiioControl()).deviceFor("lan-tv"),
        )
    }

    @Test
    fun `a write that the device rejects explains the code`() = runTest {
        val client = FakeMiioControl(
            values = purifierValues(),
            writeError = MiioResult.DeviceError(-4004),
        )
        val result = commands(listOf(device()), client)
            .doAction(XiaomiLanIds.of("305419896"), "power", "on")
        assertFalse(result.ok)
        assertTrue(result.text.contains("-4004"))
    }

    @Test
    fun `the token never reaches the log sink`() = runTest {
        val lines = mutableListOf<String>()
        val previous = com.idupi.app.data.xiaomi.cloud.XiaomiLog.sink
        com.idupi.app.data.xiaomi.cloud.XiaomiLog.sink = { tag, message -> lines += "$tag $message" }
        try {
            val client = FakeMiioControl(values = purifierValues())
            val commands = commands(listOf(device()), client)
            commands.rows()
            commands.doAction(XiaomiLanIds.of("305419896"), "power", "on")
            commands.sensors(XiaomiLanIds.of("305419896"), null)
        } finally {
            com.idupi.app.data.xiaomi.cloud.XiaomiLog.sink = previous
        }
        assertFalse(lines.any { it.contains("00112233445566778899aabbccddeeff") })
        assertFalse(lines.any { it.contains("AA:BB:CC", ignoreCase = true) })
    }
}
