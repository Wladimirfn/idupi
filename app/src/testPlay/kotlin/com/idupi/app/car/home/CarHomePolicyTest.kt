package com.idupi.app.car.home

import com.idupi.app.data.lan.HomeDevice
import com.idupi.app.data.lan.LanDevice
import com.idupi.app.data.lan.LanKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarHomePolicyTest {

    private fun device(
        id: String,
        kind: LanKind = LanKind.LIGHT,
        capabilities: List<String> = listOf("power_on", "power_off"),
        paired: Boolean = true,
        room: String? = null,
        nickname: String? = null,
    ) = HomeDevice(
        LanDevice(id = id, name = "Device $id", ip = "10.0.0.2", kind = kind, capabilities = capabilities, paired = paired),
        room = room,
        nickname = nickname,
    )

    @Test
    fun `only devices that switch on or off are shown`() {
        val tiles = CarHomePolicy.tiles(
            listOf(
                device("router", LanKind.ROUTER, capabilities = emptyList()),
                device("volume-only", LanKind.SPEAKER, capabilities = listOf("volume_up", "volume_set")),
                device("lamp"),
            ),
        )
        assertEquals(listOf("lamp"), tiles.map { it.id })
    }

    @Test
    fun `a device that still needs pairing is setup and stays on the phone`() {
        assertTrue(CarHomePolicy.tiles(listOf(device("tv", LanKind.TV, paired = false))).isEmpty())
    }

    @Test
    fun `each action is offered only when the device supports it`() {
        val tile = CarHomePolicy.tiles(
            listOf(device("tv", LanKind.TV, capabilities = listOf("power_off"))),
        ).single()
        assertFalse(tile.canTurnOn)
        assertTrue(tile.canTurnOff)
    }

    @Test
    fun `xiaomi power does not depend on the driver capability list`() {
        val tile = CarHomePolicy.tiles(
            listOf(device("xiaomi:1", LanKind.XIAOMI, capabilities = emptyList())),
        ).single()
        assertTrue(tile.canTurnOn && tile.canTurnOff)
    }

    @Test
    fun `labelled devices come first and the host limit is respected`() {
        val tiles = CarHomePolicy.tiles(
            listOf(
                device("a"),
                device("b", LanKind.TV, room = "Living"),
                device("c", LanKind.LIGHT, room = "Cocina", nickname = "Luz cocina"),
            ),
            limit = 2,
        )
        assertEquals(listOf("c", "b"), tiles.map { it.id })
        assertEquals("Luz cocina", tiles.first().title)
        assertEquals("Cocina", tiles.first().room)
    }

    @Test
    fun `the state is one short line`() {
        assertEquals("Encendido · 12 W", CarHomePolicy.stateLine(" Encendido \n\n12 W"))
        assertNull(CarHomePolicy.stateLine("  \n"))
        assertNull(CarHomePolicy.stateLine(null))
        val long = CarHomePolicy.stateLine("x".repeat(500))!!
        assertEquals(CarHomePolicy.MAX_STATE_CHARS, long.length)
        assertTrue(long.endsWith("…"))
    }
}
