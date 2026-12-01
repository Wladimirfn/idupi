package com.idupi.app.data.inbox.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnDeviceHardwarePolicyTest {

    @Test
    fun `flagship 64-bit phones like Galaxy S24 Ultra pass the LiteRT capability gate`() {
        val s24Ultra = DeviceAiHardware(
            sdkInt = 36,
            is64BitArm = true,
            totalRamBytes = 11_900_000_000L,
            socModel = "SM8650",
        )
        assertTrue(OnDeviceHardwarePolicy.isLiteRtCapable(s24Ultra))
        assertEquals("SM8650 · 12 GB RAM", OnDeviceHardwarePolicy.formatHardwareSummary(s24Ultra))
    }

    @Test
    fun `6 GB arm64 phones pass while 4 GB, 32-bit, or Android 10 phones are excluded`() {
        val mid6Gb = DeviceAiHardware(sdkInt = 31, is64BitArm = true, totalRamBytes = 5_600_000_000L)
        assertTrue(OnDeviceHardwarePolicy.isLiteRtCapable(mid6Gb))

        val budget4Gb = DeviceAiHardware(sdkInt = 34, is64BitArm = true, totalRamBytes = 3_900_000_000L)
        assertFalse(OnDeviceHardwarePolicy.isLiteRtCapable(budget4Gb))

        val old32Bit = DeviceAiHardware(sdkInt = 34, is64BitArm = false, totalRamBytes = 8_000_000_000L)
        assertFalse(OnDeviceHardwarePolicy.isLiteRtCapable(old32Bit))

        val oldAndroid10 = DeviceAiHardware(sdkInt = 29, is64BitArm = true, totalRamBytes = 8_000_000_000L)
        assertFalse(OnDeviceHardwarePolicy.isLiteRtCapable(oldAndroid10))
    }

    @Test
    fun `storage check requires model size plus LiteRT cache headroom`() {
        val quality = OnDeviceAiModelPreset.QUALITY_QWEN25_15B
        val fast = OnDeviceAiModelPreset.FAST_QWEN3_06B

        assertTrue(OnDeviceHardwarePolicy.hasEnoughStorage(2_500_000_000L, quality))
        assertFalse(OnDeviceHardwarePolicy.hasEnoughStorage(1_700_000_000L, quality))
        assertTrue(OnDeviceHardwarePolicy.hasEnoughStorage(1_000_000_000L, fast))
        assertFalse(OnDeviceHardwarePolicy.hasEnoughStorage(700_000_000L, fast))
    }

    @Test
    fun `model preset lookup supports 4B Pro models and RAM-gates them cleanly`() {
        assertEquals(OnDeviceAiModelPreset.QUALITY_QWEN25_15B, OnDeviceAiModelPreset.fromId(null))
        assertEquals(OnDeviceAiModelPreset.QUALITY_QWEN25_15B, OnDeviceAiModelPreset.fromId("unknown"))
        assertEquals(OnDeviceAiModelPreset.FAST_QWEN3_06B, OnDeviceAiModelPreset.fromId("qwen3_06b"))
        assertEquals(OnDeviceAiModelPreset.QUALITY_QWEN25_15B, OnDeviceAiModelPreset.fromId("qwen25_15b"))
        assertEquals(OnDeviceAiModelPreset.PRO_QWEN3_4B, OnDeviceAiModelPreset.fromId("qwen3_4b"))
        assertEquals(OnDeviceAiModelPreset.PRO_GEMMA4_E4B, OnDeviceAiModelPreset.fromId("gemma4_e4b"))
        assertEquals(OnDevicePromptFamily.QWEN_CHATML, OnDeviceAiModelPreset.PRO_QWEN3_4B.promptFamily)
        assertEquals(OnDevicePromptFamily.GEMMA4_TURN, OnDeviceAiModelPreset.PRO_GEMMA4_E4B.promptFamily)

        val s24Ultra = DeviceAiHardware(sdkInt = 36, is64BitArm = true, totalRamBytes = 11_900_000_000L)
        val mid6Gb = DeviceAiHardware(sdkInt = 34, is64BitArm = true, totalRamBytes = 5_600_000_000L)
        val mid8Gb = DeviceAiHardware(sdkInt = 34, is64BitArm = true, totalRamBytes = 7_600_000_000L)

        assertTrue(OnDeviceHardwarePolicy.hasEnoughRamForPreset(s24Ultra, OnDeviceAiModelPreset.PRO_QWEN3_4B))
        assertTrue(OnDeviceHardwarePolicy.hasEnoughRamForPreset(s24Ultra, OnDeviceAiModelPreset.PRO_GEMMA4_E4B))
        assertTrue(OnDeviceHardwarePolicy.hasEnoughRamForPreset(mid8Gb, OnDeviceAiModelPreset.PRO_QWEN3_4B))
        assertFalse(OnDeviceHardwarePolicy.hasEnoughRamForPreset(mid8Gb, OnDeviceAiModelPreset.PRO_GEMMA4_E4B))
        assertFalse(OnDeviceHardwarePolicy.hasEnoughRamForPreset(mid6Gb, OnDeviceAiModelPreset.PRO_QWEN3_4B))
        assertTrue(OnDeviceHardwarePolicy.hasEnoughRamForPreset(mid6Gb, OnDeviceAiModelPreset.QUALITY_QWEN25_15B))
    }
}
