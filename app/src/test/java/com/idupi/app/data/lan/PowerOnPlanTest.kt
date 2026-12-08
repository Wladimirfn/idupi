package com.idupi.app.data.lan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Wake-on-LAN driver set, probe ports and on-TV hints (Hogar C2). */
class PowerOnPlanTest {

    private fun device(driver: String?, ports: List<Int> = emptyList()) = LanDevice(
        id = "lan-tv",
        name = "TV",
        ip = "192.168.1.9",
        kind = LanKind.TV,
        driver = driver,
        ports = ports,
    )

    @Test
    fun `tv drivers wake over the network`() {
        assertTrue(PowerOnPlan.usesWakeOnLan("lg-webos"))
        assertTrue(PowerOnPlan.usesWakeOnLan("android-tv"))
        assertTrue(PowerOnPlan.usesWakeOnLan("samsung-tizen"))
        assertFalse(PowerOnPlan.usesWakeOnLan("roku"))
        assertFalse(PowerOnPlan.usesWakeOnLan(null))
    }

    @Test
    fun `probe ports include the driver port and the discovered ones`() {
        assertEquals(listOf(3000, 3001), PowerOnPlan.probePorts(device("lg-webos")))
        assertEquals(listOf(6466), PowerOnPlan.probePorts(device("android-tv")))
        assertEquals(
            listOf(8001, 8002, 9100),
            PowerOnPlan.probePorts(device("samsung-tizen", ports = listOf(9100))),
        )
    }

    @Test
    fun `each driver has a specific on-TV hint`() {
        assertTrue(PowerOnPlan.hint("lg-webos").contains("Encendido con Wi-Fi"))
        assertTrue(PowerOnPlan.hint("android-tv").contains("Encendido por red"))
        assertTrue(PowerOnPlan.hint("samsung-tizen").contains("Encendido por Wi-Fi"))
        assertTrue(PowerOnPlan.hint(null).isNotBlank())
    }

    @Test
    fun `missing mac asks the owner to turn it on once`() {
        assertTrue(PowerOnPlan.NEEDS_MAC.contains("MAC"))
        assertTrue(PowerOnPlan.NEEDS_MAC.contains("Buscar"))
    }
}
