package com.idupi.app.data.lan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Devices waiting to pair (Hogar C1): selection and label. */
class LanPendingTest {

    private fun device(
        id: String = "lan-tv",
        name: String = "LG webOS TV",
        kind: LanKind = LanKind.TV,
        driver: String? = "lg-webos",
        paired: Boolean = false,
    ) = LanDevice(
        id = id,
        name = name,
        ip = "192.168.1.11",
        kind = kind,
        driver = driver,
        paired = paired,
    )

    @Test
    fun `only driven and unpaired devices are awaiting`() {
        val awaitingTv = device(id = "a", driver = "android-tv", paired = false)
        val linkedTv = device(id = "b", driver = "lg-webos", paired = true)
        val noDriver = device(id = "c", driver = null, paired = false, kind = LanKind.OTHER)
        val pending = LanPending.awaiting(listOf(awaitingTv, linkedTv, noDriver))
        assertEquals(listOf("a"), pending.map { it.id })
    }

    @Test
    fun `xiaomi appliances never count as waiting`() {
        val xiaomi = device(id = "z", kind = LanKind.XIAOMI, driver = "xiaomi-miio", paired = false)
        assertTrue(LanPending.awaiting(listOf(xiaomi)).isEmpty())
    }

    @Test
    fun `label matches the count and is empty at zero`() {
        assertEquals("", LanPending.label(0))
        assertEquals("1 dispositivo para vincular", LanPending.label(1))
        assertEquals("3 dispositivos para vincular", LanPending.label(3))
    }

    @Test
    fun `tvs come before the rest`() {
        val speaker = device(id = "s", kind = LanKind.SPEAKER, driver = "android-tv")
        val tv = device(id = "t", kind = LanKind.TV, driver = "android-tv")
        val light = device(id = "l", kind = LanKind.LIGHT, driver = "wled")
        val pending = LanPending.awaiting(listOf(speaker, light, tv))
        assertEquals(listOf("t", "s", "l"), pending.map { it.id })
    }
}
