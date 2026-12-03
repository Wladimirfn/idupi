package com.idupi.app.data.vehicle

import org.junit.Assert.assertEquals
import org.junit.Test

class IduCarThemeMigrationTest {

    @Test
    fun `fresh config defaults to auto`() {
        assertEquals(IduCarThemeMode.AUTO, IduCarConfig().themeMode)
    }

    @Test
    fun `stored theme wins over the legacy flag`() {
        assertEquals(
            IduCarThemeMode.NIGHT,
            migratedThemeMode(IduCarThemeMode.NIGHT, legacyNightMode = false),
        )
        assertEquals(
            IduCarThemeMode.AUTO,
            migratedThemeMode(IduCarThemeMode.AUTO, legacyNightMode = true),
        )
    }

    @Test
    fun `legacy night true maps to night`() {
        assertEquals(IduCarThemeMode.NIGHT, migratedThemeMode(null, legacyNightMode = true))
    }

    @Test
    fun `legacy night false maps to day`() {
        assertEquals(IduCarThemeMode.DAY, migratedThemeMode(null, legacyNightMode = false))
    }

    @Test
    fun `missing legacy flag maps to auto`() {
        assertEquals(IduCarThemeMode.AUTO, migratedThemeMode(null, legacyNightMode = null))
    }
}
