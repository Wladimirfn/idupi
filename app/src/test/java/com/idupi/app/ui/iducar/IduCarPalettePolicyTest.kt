package com.idupi.app.ui.iducar

import androidx.compose.ui.graphics.Color
import com.idupi.app.data.vehicle.IduCarPaletteChoice
import com.idupi.app.domain.model.ThemeColors
import com.idupi.app.domain.model.ThemeMode
import com.idupi.app.domain.model.ThemePreset
import com.idupi.app.domain.model.ThemeSettings
import com.idupi.app.ui.theme.DarkAppColors
import com.idupi.app.ui.theme.LightAppColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A3: IDUCar follows IDUPI's palette (or a preset picked for the car only).
 * Every mapping must keep WCAG AA for text on the cockpit surfaces, day and
 * night, because it is read while driving.
 */
class IduCarPalettePolicyTest {

    private fun assertReadable(palette: CockpitPalette, label: String) {
        listOf(
            "bg" to palette.bg,
            "surface" to palette.surface,
            "surfaceElevated" to palette.surfaceElevated,
        ).forEach { (name, background) ->
            listOf("textPrimary" to palette.textPrimary, "textSecondary" to palette.textSecondary)
                .forEach { (ink, color) ->
                    val ratio = IduCarTokens.contrast(color, background)
                    assertTrue(
                        "$label: $ink on $name is $ratio (< ${IduCarTokens.MIN_TEXT_CONTRAST})",
                        ratio >= IduCarTokens.MIN_TEXT_CONTRAST,
                    )
                }
        }
    }

    @Test
    fun `every palette mapping keeps AA text contrast in day and night`() {
        IduCarPaletteChoice.entries.forEach { choice ->
            ThemePreset.entries.forEach { preset ->
                ThemeMode.entries.forEach { mode ->
                    listOf(false, true).forEach { night ->
                        val palette = IduCarPalettePolicy.resolve(
                            choice = choice,
                            idupiTheme = ThemeSettings(mode = mode, preset = preset),
                            nightMode = night,
                        )
                        assertReadable(palette, "$choice/$preset/$mode/night=$night")
                    }
                }
            }
        }
    }

    @Test
    fun `following IDUPI applies the selected preset accent`() {
        ThemePreset.entries.forEach { preset ->
            val expected = Color(
                when (preset) {
                    ThemePreset.INDIGO -> 0xFF6366F1
                    ThemePreset.COBALT -> 0xFF2563EB
                    ThemePreset.EMERALD -> 0xFF10B981
                    ThemePreset.AMBER -> 0xFFF59E0B
                    ThemePreset.CORAL -> 0xFFF43F5E
                },
            )
            val night = IduCarPalettePolicy.resolve(
                IduCarPaletteChoice.FOLLOW_IDUPI,
                ThemeSettings(mode = ThemeMode.DARK, preset = preset),
                nightMode = true,
            )
            val day = IduCarPalettePolicy.resolve(
                IduCarPaletteChoice.FOLLOW_IDUPI,
                ThemeSettings(mode = ThemeMode.LIGHT, preset = preset),
                nightMode = false,
            )
            assertEquals(preset.name, expected, night.accent)
            assertEquals(preset.name, expected, day.accent)
        }
    }

    @Test
    fun `following IDUPI keeps dark surfaces at night even when IDUPI is light`() {
        val palette = IduCarPalettePolicy.resolve(
            choice = IduCarPaletteChoice.FOLLOW_IDUPI,
            idupiTheme = ThemeSettings(mode = ThemeMode.LIGHT, preset = ThemePreset.INDIGO),
            nightMode = true,
        )
        assertEquals(DarkAppColors.bg, palette.bg)
        assertEquals(DarkAppColors.card, palette.surface)
    }

    @Test
    fun `by day the cockpit takes the light base`() {
        val palette = IduCarPalettePolicy.resolve(
            choice = IduCarPaletteChoice.FOLLOW_IDUPI,
            idupiTheme = ThemeSettings(mode = ThemeMode.DARK, preset = ThemePreset.INDIGO),
            nightMode = false,
        )
        assertEquals(LightAppColors.bg, palette.bg)
        assertEquals(LightAppColors.card, palette.surface)
    }

    @Test
    fun `a preset picked for IDUCar maps that palette day and night`() {
        val night = IduCarPalettePolicy.resolve(
            IduCarPaletteChoice.AMBER,
            ThemeSettings(mode = ThemeMode.LIGHT, preset = ThemePreset.CORAL),
            nightMode = true,
        )
        assertEquals(DarkAppColors.bg, night.bg)
        assertEquals(Color(0xFFF59E0B), night.accent)

        val day = IduCarPalettePolicy.resolve(
            IduCarPaletteChoice.AMBER,
            ThemeSettings(mode = ThemeMode.DARK, preset = ThemePreset.CORAL),
            nightMode = false,
        )
        assertEquals(LightAppColors.bg, day.bg)
        assertEquals(Color(0xFFF59E0B), day.accent)
    }

    @Test
    fun `a custom IDUPI palette is used exactly as chosen`() {
        val custom = ThemeColors(
            accentArgb = 0xFF10B981.toInt(),
            backgroundArgb = 0xFF090D16.toInt(),
            cardArgb = 0xFF121A2B.toInt(),
            textArgb = 0xFFF8FAFC.toInt(),
        )
        val palette = IduCarPalettePolicy.resolve(
            IduCarPaletteChoice.FOLLOW_IDUPI,
            ThemeSettings(mode = ThemeMode.CUSTOM, custom = custom),
            nightMode = true,
        )
        assertEquals(Color(0xFF090D16), palette.bg)
        assertEquals(Color(0xFF121A2B), palette.surface)
        assertEquals(Color(0xFF10B981), palette.accent)
    }

    @Test
    fun `a low contrast custom palette is clamped to readable ink`() {
        // White ink on a white palette: the editor warns, and the car clamps.
        val custom = ThemeColors(
            accentArgb = 0xFF6366F1.toInt(),
            backgroundArgb = 0xFFFFFFFF.toInt(),
            cardArgb = 0xFFFFFFFF.toInt(),
            textArgb = 0xFFFFFFFF.toInt(),
        )
        val palette = IduCarPalettePolicy.resolve(
            IduCarPaletteChoice.FOLLOW_IDUPI,
            ThemeSettings(mode = ThemeMode.CUSTOM, custom = custom),
            nightMode = false,
        )
        assertReadable(palette, "low-contrast custom")
    }

    @Test
    fun `choice maps to its preset and follow IDUPI has none`() {
        assertEquals(null, IduCarPalettePolicy.presetFor(IduCarPaletteChoice.FOLLOW_IDUPI))
        assertEquals(ThemePreset.INDIGO, IduCarPalettePolicy.presetFor(IduCarPaletteChoice.INDIGO))
        assertEquals(ThemePreset.COBALT, IduCarPalettePolicy.presetFor(IduCarPaletteChoice.COBALT))
        assertEquals(ThemePreset.EMERALD, IduCarPalettePolicy.presetFor(IduCarPaletteChoice.EMERALD))
        assertEquals(ThemePreset.AMBER, IduCarPalettePolicy.presetFor(IduCarPaletteChoice.AMBER))
        assertEquals(ThemePreset.CORAL, IduCarPalettePolicy.presetFor(IduCarPaletteChoice.CORAL))
    }

    @Test
    fun `the default IDUPI theme keeps the current indigo family`() {
        val night = IduCarPalettePolicy.resolve(
            IduCarPaletteChoice.FOLLOW_IDUPI,
            ThemeSettings(),
            nightMode = true,
        )
        // Same primary accent as the cockpit's fixed palette (#6366F1).
        assertEquals(Color(0xFF6366F1), night.accent)
        assertEquals(DarkAppColors.bg, night.bg)
    }
}
