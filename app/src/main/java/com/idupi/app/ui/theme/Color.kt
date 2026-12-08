package com.idupi.app.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Palette the app renders with. Built per [com.idupi.app.domain.model.ThemeSettings]
 * by [ThemePalettes]; the public colour names below resolve through
 * [LocalAppColors], so screens never hold a static palette (theme changes apply
 * immediately, without recreating the screens).
 *
 * [isLight] is the M3 scheme branch. [terminalBg] stays dark on purpose: the
 * PTY/xterm surface keeps the terminal's own colours regardless of the app
 * theme (see PtyTerminalScreen), because light-on-dark ANSI output is what the
 * shells on the PC produce.
 */
data class AppColors(
    val bg: Color,
    val card: Color,
    val border: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val primary: Color = Color(0xFF6366F1),
    val secondary: Color = Color(0xFF8B5CF6),
    val statusConnected: Color = Color(0xFF22C55E),
    val statusWorking: Color = Color(0xFFF59E0B),
    val statusError: Color = Color(0xFFF43F5E),
    val statusTerminal: Color = Color(0xFF38BDF8),
    val isLight: Boolean = false,
    val surfaceElevated: Color = Color(0xFF1B253A),
    // Terminal chrome (xterm background), NOT a chat wallpaper: it must stay
    // dark even when the app theme is light.
    val terminalBg: Color = Color(0xFF020617)
)

/** Layered obsidian-slate dark palette calibrated for OLED legibility and low night glare. */
val DarkAppColors = AppColors(
    bg = Color(0xFF090D16),
    card = Color(0xFF121A2B),
    border = Color(0xFF24324A),
    textPrimary = Color(0xFFF8FAFC),
    textSecondary = Color(0xFF9BAAC0),
    statusConnected = Color(0xFF22C55E),
    statusWorking = Color(0xFFF59E0B),
    statusError = Color(0xFFF43F5E),
    statusTerminal = Color(0xFF38BDF8),
    surfaceElevated = Color(0xFF1B253A),
    isLight = false
)

/** Editorial alabaster light palette with crisp card elevation and WCAG-AA status ink. */
val LightAppColors = AppColors(
    bg = Color(0xFFF5F7FB),
    card = Color(0xFFFFFFFF),
    border = Color(0xFFD8E1EE),
    textPrimary = Color(0xFF0F172A),
    textSecondary = Color(0xFF475569),
    statusConnected = Color(0xFF059669),
    statusWorking = Color(0xFFD97706),
    statusError = Color(0xFFDC2626),
    statusTerminal = Color(0xFF0284C7),
    surfaceElevated = Color(0xFFEDF2FA),
    isLight = true
)

val LocalAppColors = staticCompositionLocalOf { DarkAppColors }

object IDUPITheme {
    val colors: AppColors
        @Composable
        @ReadOnlyComposable
        get() = LocalAppColors.current
}

// Dynamic color properties resolving based on current Theme
val SlateBg: Color @Composable @ReadOnlyComposable get() = IDUPITheme.colors.bg
val SlateCard: Color @Composable @ReadOnlyComposable get() = IDUPITheme.colors.card
val SlateSurfaceElevated: Color @Composable @ReadOnlyComposable get() = IDUPITheme.colors.surfaceElevated
val SlateBorder: Color @Composable @ReadOnlyComposable get() = IDUPITheme.colors.border
val PrimaryIndigo: Color @Composable @ReadOnlyComposable get() = IDUPITheme.colors.primary
val AccentPurple: Color @Composable @ReadOnlyComposable get() = IDUPITheme.colors.secondary
val AccentSoft: Color
    @Composable
    @ReadOnlyComposable
    get() = IDUPITheme.colors.primary.copy(alpha = if (IDUPITheme.colors.isLight) 0.12f else 0.18f)
val TextPrimary: Color @Composable @ReadOnlyComposable get() = IDUPITheme.colors.textPrimary
val TextSecondary: Color @Composable @ReadOnlyComposable get() = IDUPITheme.colors.textSecondary

val StatusConnected: Color @Composable @ReadOnlyComposable get() = IDUPITheme.colors.statusConnected
val StatusWorking: Color @Composable @ReadOnlyComposable get() = IDUPITheme.colors.statusWorking
val StatusError: Color @Composable @ReadOnlyComposable get() = IDUPITheme.colors.statusError
val StatusTerminal: Color @Composable @ReadOnlyComposable get() = IDUPITheme.colors.statusTerminal
