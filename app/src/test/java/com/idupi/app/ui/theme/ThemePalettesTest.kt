package com.idupi.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.idupi.app.domain.model.ThemeColors
import com.idupi.app.domain.model.ThemeMode
import com.idupi.app.domain.model.ThemePreset
import com.idupi.app.domain.model.ThemeSettings
import com.idupi.app.domain.model.isLowContrast
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Palette resolution for the three theme modes: five curated presets apply
 * harmonic accents over the layered obsidian dark and editorial light bases;
 * custom mode uses the four ARGB colours and derives readable elevation,
 * border and secondary ink.
 */
class ThemePalettesTest {

    @Test
    fun `dark mode keeps the dark base and applies the preset accent`() {
        val colors = ThemePalettes.resolve(
            ThemeSettings(mode = ThemeMode.DARK, preset = ThemePreset.EMERALD)
        )

        assertEquals(DarkAppColors.bg, colors.bg)
        assertEquals(DarkAppColors.card, colors.card)
        assertEquals(DarkAppColors.surfaceElevated, colors.surfaceElevated)
        assertEquals(Color(0xFF10B981), colors.primary)
        assertEquals(Color(0xFF059669), colors.secondary)
        assertFalse(colors.isLight)
    }

    @Test
    fun `light mode keeps the light base and applies the preset accent`() {
        val colors = ThemePalettes.resolve(
            ThemeSettings(mode = ThemeMode.LIGHT, preset = ThemePreset.AMBER)
        )

        assertEquals(LightAppColors.bg, colors.bg)
        assertEquals(LightAppColors.card, colors.card)
        assertEquals(LightAppColors.surfaceElevated, colors.surfaceElevated)
        assertEquals(Color(0xFFF59E0B), colors.primary)
        assertTrue(colors.isLight)
    }

    @Test
    fun `cobalt and coral presets resolve with distinct harmonic secondary accents`() {
        val cobalt = ThemePalettes.resolve(
            ThemeSettings(mode = ThemeMode.LIGHT, preset = ThemePreset.COBALT)
        )
        val coral = ThemePalettes.resolve(
            ThemeSettings(mode = ThemeMode.DARK, preset = ThemePreset.CORAL)
        )

        assertEquals(Color(0xFF2563EB), cobalt.primary)
        assertEquals(Color(0xFF0EA5E9), cobalt.secondary)
        assertEquals(Color(0xFFF43F5E), coral.primary)
        assertEquals(Color(0xFFFB7185), coral.secondary)
    }

    @Test
    fun `base dark and light palettes pass WCAG AA text readability`() {
        assertFalse(isLowContrast(DarkAppColors.textPrimary.toArgb(), DarkAppColors.bg.toArgb()))
        assertFalse(isLowContrast(DarkAppColors.textPrimary.toArgb(), DarkAppColors.card.toArgb()))
        assertFalse(isLowContrast(DarkAppColors.textSecondary.toArgb(), DarkAppColors.card.toArgb()))

        assertFalse(isLowContrast(LightAppColors.textPrimary.toArgb(), LightAppColors.bg.toArgb()))
        assertFalse(isLowContrast(LightAppColors.textPrimary.toArgb(), LightAppColors.card.toArgb()))
        assertFalse(isLowContrast(LightAppColors.textSecondary.toArgb(), LightAppColors.card.toArgb()))
    }

    @Test
    fun `custom mode uses the chosen background, card, text and accent`() {
        val custom = ThemeColors(
            accentArgb = 0xFF10B981.toInt(),
            backgroundArgb = 0xFFF5F7FB.toInt(),
            cardArgb = 0xFFFFFFFF.toInt(),
            textArgb = 0xFF0F172A.toInt(),
        )

        val colors = ThemePalettes.resolve(
            ThemeSettings(mode = ThemeMode.CUSTOM, custom = custom)
        )

        assertEquals(Color(0xFFF5F7FB), colors.bg)
        assertEquals(Color(0xFFFFFFFF), colors.card)
        assertEquals(Color(0xFF0F172A), colors.textPrimary)
        assertEquals(Color(0xFF10B981), colors.primary)
        assertEquals(Color(0xFF10B981), colors.secondary)
        assertTrue("a near-white background must pick the light M3 scheme", colors.isLight)
    }

    @Test
    fun `custom dark background selects the dark M3 scheme and derived surfaces`() {
        val colors = ThemePalettes.resolve(
            ThemeSettings(
                mode = ThemeMode.CUSTOM,
                custom = ThemeColors(
                    backgroundArgb = 0xFF090D16.toInt(),
                    cardArgb = 0xFF121A2B.toInt(),
                    textArgb = 0xFFF8FAFC.toInt(),
                ),
            )
        )

        assertFalse(colors.isLight)
        assertEquals(Color(0xFF090D16), colors.bg)
        // Border, elevated surface and secondary text are derived, never identical to card/text.
        assertTrue(colors.border != colors.card)
        assertTrue(colors.surfaceElevated != colors.card)
        assertTrue(colors.textSecondary != colors.textPrimary)
    }

    @Test
    fun `every preset has a label and a distinct accent`() {
        assertEquals(ThemePreset.entries.size, ThemePalettes.presets.size)
        assertEquals(5, ThemePalettes.presets.size)
        assertEquals(5, ThemePalettes.presets.map { it.accent }.toSet().size)
        assertEquals("Índigo", ThemePalettes.labelFor(ThemePreset.INDIGO))
        assertEquals("Cobalto", ThemePalettes.labelFor(ThemePreset.COBALT))
        assertEquals("Esmeralda", ThemePalettes.labelFor(ThemePreset.EMERALD))
        assertEquals("Ámbar", ThemePalettes.labelFor(ThemePreset.AMBER))
        assertEquals("Coral", ThemePalettes.labelFor(ThemePreset.CORAL))
    }

    @Test
    fun `the custom editor offers twelve distinct swatches`() {
        assertEquals(12, ThemePalettes.customSwatchArgb.size)
        assertEquals(12, ThemePalettes.customSwatchArgb.toSet().size)
    }
}
