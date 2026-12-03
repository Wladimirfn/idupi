package com.idupi.app.data.vehicle

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class IduCarObdConfigMigrationTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `an old config without OBD fields gets safe defaults`() {
        val config = json.decodeFromString<IduCarConfig>(
            """{"immersiveWeb":true,"themeMode":"NIGHT"}""",
        )

        assertNull(config.obdDeviceAddress)
        assertFalse(config.obdEnabled)
        assertEquals("", config.carModelCreditAuthor)
        assertEquals("", config.carModelCreditLicense)
    }

    @Test
    fun `OBD fields survive an encode and decode round trip`() {
        val original = IduCarConfig(
            obdEnabled = true,
            obdDeviceAddress = "AA:BB:CC:DD:EE:FF",
        )

        val decoded = json.decodeFromString<IduCarConfig>(
            json.encodeToString(IduCarConfig.serializer(), original),
        )

        assertEquals(original, decoded)
    }
}
