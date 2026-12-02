package com.idupi.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.idupi.app.domain.model.ThemeColors
import com.idupi.app.domain.model.ThemeMode
import com.idupi.app.domain.model.ThemePreset
import com.idupi.app.domain.model.ThemeSettings
import com.idupi.app.domain.model.relativeLuminance

/**
 * Builds the [AppColors] the app renders with from the persisted
 * [ThemeSettings] (T9 + Block 2 visual system upgrade).
 *
 * Five curated presets pair a distinct accent with a harmonic secondary tone
 * over layered obsidian dark or editorial alabaster light surfaces. CUSTOM
 * derives its elevated surface, border and secondary ink from the four chosen
 * colours so readability stays intact across arbitrary combinations.
 */
object ThemePalettes {

    data class PresetOption(
        val preset: ThemePreset,
        val label: String,
        val accent: Color,
        val secondary: Color,
    )

    val presets: List<PresetOption> = listOf(
        PresetOption(ThemePreset.INDIGO, "Índigo", Color(0xFF6366F1), Color(0xFF8B5CF6)),
        PresetOption(ThemePreset.COBALT, "Cobalto", Color(0xFF2563EB), Color(0xFF0EA5E9)),
        PresetOption(ThemePreset.EMERALD, "Esmeralda", Color(0xFF10B981), Color(0xFF059669)),
        PresetOption(ThemePreset.AMBER, "Ámbar", Color(0xFFF59E0B), Color(0xFFD97706)),
        PresetOption(ThemePreset.CORAL, "Coral", Color(0xFFF43F5E), Color(0xFFFB7185)),
    )

    /**
     * Curated swatches for the custom editor: obsidian darks, editorial lights
     * and the five signature accent tones (12 distinct swatches in two 6-wide rows).
     */
    val customSwatchArgb: List<Int> = listOf(
        0xFF090D16.toInt(),
        0xFF121A2B.toInt(),
        0xFF1E293B.toInt(),
        0xFF334155.toInt(),
        0xFFF5F7FB.toInt(),
        0xFFFFFFFF.toInt(),
        0xFFE2E8F0.toInt(),
        0xFF6366F1.toInt(),
        0xFF2563EB.toInt(),
        0xFF10B981.toInt(),
        0xFFF59E0B.toInt(),
        0xFFF43F5E.toInt(),
    )

    fun resolve(settings: ThemeSettings): AppColors = when (settings.mode) {
        ThemeMode.DARK -> darkColors(settings.preset)
        ThemeMode.LIGHT -> lightColors(settings.preset)
        ThemeMode.CUSTOM -> customColors(settings.custom)
    }

    fun darkColors(preset: ThemePreset): AppColors {
        val family = familyFor(preset)
        return DarkAppColors.copy(
            primary = family.accent,
            secondary = family.secondary,
            isLight = false,
        )
    }

    fun lightColors(preset: ThemePreset): AppColors {
        val family = familyFor(preset)
        return LightAppColors.copy(
            primary = family.accent,
            secondary = family.secondary,
            isLight = true,
        )
    }

    fun customColors(colors: ThemeColors): AppColors {
        val background = Color(colors.backgroundArgb)
        val card = Color(colors.cardArgb)
        val text = Color(colors.textArgb)
        val accent = Color(colors.accentArgb)
        val isLight = relativeLuminance(colors.backgroundArgb) > 0.5
        return AppColors(
            bg = background,
            card = card,
            // A faint blend of card and text reads as a border in both a dark
            // and a light custom palette.
            border = lerp(card, text, 0.18f),
            textPrimary = text,
            textSecondary = lerp(text, background, 0.35f),
            primary = accent,
            secondary = accent,
            surfaceElevated = lerp(card, text, if (isLight) 0.04f else 0.07f),
            statusConnected = if (isLight) LightAppColors.statusConnected else DarkAppColors.statusConnected,
            statusWorking = if (isLight) LightAppColors.statusWorking else DarkAppColors.statusWorking,
            statusError = if (isLight) LightAppColors.statusError else DarkAppColors.statusError,
            statusTerminal = if (isLight) LightAppColors.statusTerminal else DarkAppColors.statusTerminal,
            isLight = isLight,
        )
    }

    private fun familyFor(preset: ThemePreset): PresetOption =
        presets.first { it.preset == preset }

    /** Human label used by the preset chips and the summary row. */
    fun labelFor(preset: ThemePreset): String = familyFor(preset).label
}
