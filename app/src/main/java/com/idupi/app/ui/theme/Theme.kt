package com.idupi.app.ui.theme

import android.app.Activity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

/**
 * Applies the resolved palette to IDUPI's own colours ([LocalAppColors]),
 * Material 3, and the Android system status/navigation bars so Light, Dark and
 * Custom themes integrate seamlessly with the device chrome.
 */
@Composable
fun IDUPITheme(
    colors: AppColors = DarkAppColors,
    content: @Composable () -> Unit
) {
    val surfaceVariant = lerp(colors.card, colors.bg, 0.45f)
    // A light accent (amber, emerald in light mode) needs dark ink on top of
    // filled buttons; a dark accent needs white. Hard-coding textPrimary used
    // to make amber buttons unreadable.
    val onAccent = if (colors.primary.luminance() > 0.45f) Color(0xFF0F172A) else Color.White
    val onError = if (colors.statusError.luminance() > 0.45f) Color(0xFF0F172A) else Color.White

    val m3ColorScheme = if (colors.isLight) {
        lightColorScheme(
            primary = colors.primary,
            secondary = colors.secondary,
            background = colors.bg,
            surface = colors.card,
            surfaceVariant = surfaceVariant,
            onPrimary = onAccent,
            onSecondary = onAccent,
            onBackground = colors.textPrimary,
            onSurface = colors.textPrimary,
            onSurfaceVariant = colors.textSecondary,
            outline = colors.border,
            outlineVariant = colors.border.copy(alpha = 0.6f),
            error = colors.statusError,
            onError = onError
        )
    } else {
        darkColorScheme(
            primary = colors.primary,
            secondary = colors.secondary,
            background = colors.bg,
            surface = colors.card,
            surfaceVariant = surfaceVariant,
            onPrimary = onAccent,
            onSecondary = onAccent,
            onBackground = colors.textPrimary,
            onSurface = colors.textPrimary,
            onSurfaceVariant = colors.textSecondary,
            outline = colors.border,
            outlineVariant = colors.border.copy(alpha = 0.6f),
            error = colors.statusError,
            onError = onError
        )
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            @Suppress("DEPRECATION")
            window.statusBarColor = colors.bg.toArgb()
            @Suppress("DEPRECATION")
            window.navigationBarColor = colors.bg.toArgb()
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = colors.isLight
                isAppearanceLightNavigationBars = colors.isLight
            }
        }
    }

    CompositionLocalProvider(
        LocalAppColors provides colors
    ) {
        MaterialTheme(
            colorScheme = m3ColorScheme,
            content = content
        )
    }
}
