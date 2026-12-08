package com.idupi.app.ui.iducar.model

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class IduCarLampPolicyTest {

    @Test
    fun `tail lamps inside the head group glow red`() {
        assertEquals(IduCarLampGlow.TAIL, IduCarLampPolicy.glow("head", "Red_Glass"))
        assertEquals(IduCarLampGlow.TAIL, IduCarLampPolicy.glow("brake", "YNC_ZXIP_REAR_BREAKLIGHT_BOOT_GLOW_MAT"))
    }

    @Test
    fun `parts that cover both ends of the car stay dark`() {
        // These materials span the front and the rear lamps; lit white they
        // turned the tail lamps into white blobs.
        assertEquals(IduCarLampGlow.OFF, IduCarLampPolicy.glow("head", "Froasted_glass"))
        assertEquals(IduCarLampGlow.OFF, IduCarLampPolicy.glow("head", "Glass_light"))
        assertEquals(IduCarLampGlow.OFF, IduCarLampPolicy.glow("fog", "Glass_light"))
        assertEquals(IduCarLampGlow.OFF, IduCarLampPolicy.glow("head", "Glass_Reflector"))
        assertEquals(IduCarLampGlow.OFF, IduCarLampPolicy.glow("head", "YNC_ZXIP_EX_ORANGE_BULB_MAT"))
    }

    @Test
    fun `bulbs light the headlights and fog lamps`() {
        assertEquals(IduCarLampGlow.HEADLIGHT, IduCarLampPolicy.glow("head", "Bulb"))
        assertEquals(IduCarLampGlow.FOG, IduCarLampPolicy.glow("fog", "Bulb"))
    }

    @Test
    fun `unknown head parts stay dark and lights off means black`() {
        assertEquals(IduCarLampGlow.OFF, IduCarLampPolicy.glow("head", "EXT_Chrome"))
        assertArrayEquals(floatArrayOf(0f, 0f, 0f), IduCarLampPolicy.emissive(IduCarLampGlow.TAIL, lightsOn = false), 0f)
        val tail = IduCarLampPolicy.emissive(IduCarLampGlow.TAIL, lightsOn = true)
        assert(tail[0] > tail[1] * 5f && tail[0] > tail[2] * 5f) { "tail lamps are red" }
    }
}
