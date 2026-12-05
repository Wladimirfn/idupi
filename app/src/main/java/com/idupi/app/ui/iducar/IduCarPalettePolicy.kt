package com.idupi.app.ui.iducar

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.idupi.app.data.vehicle.IduCarPaletteChoice
import com.idupi.app.domain.model.ThemeMode
import com.idupi.app.domain.model.ThemePreset
import com.idupi.app.domain.model.ThemeSettings
import com.idupi.app.ui.theme.AppColors
import com.idupi.app.ui.theme.ThemePalettes

/**
 * A3: maps IDUPI's palette (primary/accent/surface roles) onto the cockpit
 * [CockpitPalette] so IDUCar follows the owner's colours.
 *
 * The day/night choice of the cockpit picks the light or dark variant of a
 * preset, independently of IDUPI's own light/dark mode: driving at night always
 * needs dark surfaces. A CUSTOM IDUPI palette is used exactly as the owner
 * chose it (there is no second variant to derive).
 *
 * [FOLLOW_IDUPI] with IDUPI's shipped default (dark + Índigo) yields the same
 * indigo accent and obsidian surfaces the cockpit already had, so the current
 * purple look stays the default. Text ink is clamped with
 * [IduCarTokens.readableText]-style fallback so every mapping keeps WCAG AA
 * contrast for driving, even with a low-contrast custom palette.
 */
internal object IduCarPalettePolicy {

    /** The IDUPI preset a [choice] refers to; null when following IDUPI. */
    fun presetFor(choice: IduCarPaletteChoice): ThemePreset? = when (choice) {
        IduCarPaletteChoice.FOLLOW_IDUPI -> null
        IduCarPaletteChoice.INDIGO -> ThemePreset.INDIGO
        IduCarPaletteChoice.COBALT -> ThemePreset.COBALT
        IduCarPaletteChoice.EMERALD -> ThemePreset.EMERALD
        IduCarPaletteChoice.AMBER -> ThemePreset.AMBER
        IduCarPaletteChoice.CORAL -> ThemePreset.CORAL
    }

    fun resolve(
        choice: IduCarPaletteChoice,
        idupiTheme: ThemeSettings,
        nightMode: Boolean,
    ): CockpitPalette {
        val preset = presetFor(choice)
        val colors = if (preset == null) {
            idupiColors(idupiTheme, nightMode)
        } else if (nightMode) {
            ThemePalettes.darkColors(preset)
        } else {
            ThemePalettes.lightColors(preset)
        }
        return fromAppColors(colors)
    }

    /**
     * IDUPI's palette for the cockpit variant: a CUSTOM palette is used as-is,
     * a preset keeps its accent but takes the dark base at night and the light
     * base by day.
     */
    fun idupiColors(theme: ThemeSettings, nightMode: Boolean): AppColors = when {
        theme.mode == ThemeMode.CUSTOM -> ThemePalettes.customColors(theme.custom)
        nightMode -> ThemePalettes.darkColors(theme.preset)
        else -> ThemePalettes.lightColors(theme.preset)
    }

    /** The cockpit token set for an IDUPI [AppColors], with AA-safe ink. */
    fun fromAppColors(colors: AppColors): CockpitPalette {
        val surface = colors.card
        val elevated = colors.surfaceElevated
        return CockpitPalette(
            bg = colors.bg,
            surface = surface,
            surfaceElevated = elevated,
            border = colors.border,
            textPrimary = readableOn(colors.textPrimary, listOf(colors.bg, surface, elevated)),
            textSecondary = readableOn(colors.textSecondary, listOf(colors.bg, surface, elevated)),
            glassHighlight = if (colors.isLight) {
                Color.White
            } else {
                lerp(colors.border, colors.textPrimary, 0.34f)
            },
            stageFloor = if (colors.isLight) {
                lerp(colors.bg, colors.textSecondary, 0.12f)
            } else {
                lerp(surface, colors.border, 0.55f)
            },
            accent = colors.primary,
            accentSecondary = colors.secondary,
            success = colors.statusConnected,
            warning = colors.statusWorking,
            danger = colors.statusError,
        )
    }

    /**
     * Keeps [preferred] when it clears AA on every background, otherwise picks
     * white or black by the best worst-case ratio. For any background at least
     * one of white/black clears AA, so the result is always readable.
     */
    private fun readableOn(preferred: Color, backgrounds: List<Color>): Color {
        if (backgrounds.all { IduCarTokens.contrast(preferred, it) >= IduCarTokens.MIN_TEXT_CONTRAST }) {
            return preferred
        }
        val whiteMin = backgrounds.minOf { IduCarTokens.contrast(Color.White, it) }
        val blackMin = backgrounds.minOf { IduCarTokens.contrast(Color.Black, it) }
        return if (whiteMin >= blackMin) Color.White else Color.Black
    }
}
