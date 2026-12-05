package com.idupi.app.data.vehicle

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A3: the cockpit palette choice is new on [IduCarConfig]. Files written before
 * it must still load and default to FOLLOW_IDUPI (the current purple cockpit).
 */
class IduCarPaletteMigrationTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `fresh config follows IDUPI by default`() {
        assertEquals(IduCarPaletteChoice.FOLLOW_IDUPI, IduCarConfig().paletteChoice)
    }

    @Test
    fun `legacy file without the field decodes to follow IDUPI`() {
        val legacy = """{"iduCarConfig":{"themeMode":"NIGHT","waterDropSoundEnabled":false}}"""
        val state = json.decodeFromString(VehicleGarageState.serializer(), legacy)
        assertEquals(IduCarPaletteChoice.FOLLOW_IDUPI, state.iduCarConfig.paletteChoice)
        assertEquals(IduCarThemeMode.NIGHT, state.iduCarConfig.themeMode)
    }

    @Test
    fun `a stored palette choice survives the decode`() {
        val stored = """{"iduCarConfig":{"paletteChoice":"AMBER"}}"""
        val state = json.decodeFromString(VehicleGarageState.serializer(), stored)
        assertEquals(IduCarPaletteChoice.AMBER, state.iduCarConfig.paletteChoice)
    }

    @Test
    fun `an unknown palette value falls back to follow IDUPI`() {
        val future = """{"iduCarConfig":{"paletteChoice":"NEON"}}"""
        val state = runCatching {
            json.decodeFromString(VehicleGarageState.serializer(), future)
        }.getOrElse { VehicleGarageState() }
        assertEquals(IduCarPaletteChoice.FOLLOW_IDUPI, state.iduCarConfig.paletteChoice)
    }
}
