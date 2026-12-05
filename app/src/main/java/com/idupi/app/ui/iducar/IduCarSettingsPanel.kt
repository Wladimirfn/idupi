package com.idupi.app.ui.iducar

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrightnessAuto
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.KeyboardVoice
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.idupi.app.data.vehicle.IduCarConfig
import com.idupi.app.data.vehicle.IduCarThemeMode

/**
 * Cockpit "Ajustes" tab. It owns the controls that used to live in the top
 * bar: the day/night preference and the steering-wheel voice button. Every
 * tappable control keeps a 48 dp minimum so it stays reachable while parked.
 */
@Composable
internal fun IduCarSettingsPanel(
    modifier: Modifier = Modifier,
    palette: CockpitPalette,
    config: IduCarConfig,
    learningSteeringKey: Boolean,
    onDeviceAiEnabled: Boolean,
    compact: Boolean,
    onSelectThemeMode: (IduCarThemeMode) -> Unit,
    onToggleLearnKey: () -> Unit,
    onClearSteeringKey: () -> Unit,
    onToggleSteeringDoubleTap: (Boolean) -> Unit,
    onToggleOnDeviceAi: (Boolean) -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(if (compact) 8.dp else 16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 16.dp),
    ) {
        Text(
            text = "Ajustes",
            color = palette.textPrimary,
            fontSize = if (compact) 20.sp else 24.sp,
            fontWeight = FontWeight.Medium,
        )

        SettingsSection(palette = palette, title = "Apariencia") {
            Text(
                text = "Tema",
                color = palette.textPrimary,
                fontSize = if (compact) 13.sp else 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IduCarThemeMode.entries.forEach { mode ->
                    ThemeChoice(
                        modifier = Modifier.weight(1f),
                        palette = palette,
                        mode = mode,
                        selected = config.themeMode == mode,
                        onClick = { onSelectThemeMode(mode) },
                    )
                }
            }
            Text(
                text = "Auto es de noche si el auto lo indica o si ya anocheció en tu última ubicación.",
                color = palette.textSecondary,
                fontSize = 11.sp,
            )
        }

        SettingsSection(palette = palette, title = "Volante") {
            Text(
                text = "Botón de voz",
                color = palette.textPrimary,
                fontSize = if (compact) 13.sp else 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = config.steeringVoiceKeyLabel
                    ?.removePrefix("KEYCODE_")
                    ?.let { "Aprendido: $it" }
                    ?: "Sin botón aprendido. Aprende el botón de voz de tu volante o control Bluetooth.",
                color = palette.textSecondary,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onToggleLearnKey,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(IduCarTokens.chipRadius),
                ) {
                    Icon(
                        Icons.Default.KeyboardVoice,
                        contentDescription = null,
                        tint = if (learningSteeringKey) palette.warning else palette.accent,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (learningSteeringKey) "Cancelar" else "Aprender",
                        color = palette.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
                if (config.steeringVoiceKeyCode != null) {
                    OutlinedButton(
                        onClick = onClearSteeringKey,
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(IduCarTokens.chipRadius),
                    ) {
                        Text(
                            text = "Borrar",
                            color = palette.textPrimary,
                            fontSize = 13.sp,
                            maxLines = 1,
                        )
                    }
                }
            }
            if (learningSteeringKey) {
                Text(
                    text = "Presiona ahora el botón de voz del volante (Atrás cancela).",
                    color = palette.warning,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Doble toque",
                        color = palette.textPrimary,
                        fontSize = if (compact) 13.sp else 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Un toque controla la reproducción web; el doble abre el asistente de voz.",
                        color = palette.textSecondary,
                        fontSize = 11.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Switch(
                    checked = config.enableSteeringDoubleTap,
                    onCheckedChange = onToggleSteeringDoubleTap,
                )
            }
        }

        SettingsSection(palette = palette, title = "Asistente") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "IA local sin conexión",
                        color = palette.textPrimary,
                        fontSize = if (compact) 13.sp else 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Responde en el teléfono si el PC no está disponible. Usa mucha memoria.",
                        color = palette.textSecondary,
                        fontSize = 11.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Switch(
                    checked = onDeviceAiEnabled,
                    onCheckedChange = onToggleOnDeviceAi,
                )
            }
        }
    }
}

@Composable
private fun SettingsSection(
    palette: CockpitPalette,
    title: String,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(IduCarTokens.cardRadius))
            .background(palette.surface)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = title,
            color = palette.textSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
        )
        content()
    }
}

@Composable
private fun ThemeChoice(
    modifier: Modifier,
    palette: CockpitPalette,
    mode: IduCarThemeMode,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val icon: ImageVector = when (mode) {
        IduCarThemeMode.AUTO -> Icons.Default.BrightnessAuto
        IduCarThemeMode.DAY -> Icons.Default.LightMode
        IduCarThemeMode.NIGHT -> Icons.Default.DarkMode
    }
    val background = if (selected) palette.accent else palette.surfaceElevated
    val foreground = if (selected) Color.White else palette.textPrimary
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(50))
            .background(background)
            .border(
                width = 1.dp,
                color = if (selected) palette.accent else palette.border,
                shape = RoundedCornerShape(50),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, tint = foreground, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = mode.label,
            color = foreground,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Preview(name = "Settings night 800x480", widthDp = 800, heightDp = 480, showBackground = true)
@Composable
private fun IduCarSettingsPanelPreviewWide() {
    SettingsPanelPreview(nightMode = true, compact = false)
}

@Preview(name = "Settings day 533x320", widthDp = 533, heightDp = 320, showBackground = true)
@Composable
private fun IduCarSettingsPanelPreviewCompact() {
    SettingsPanelPreview(nightMode = false, compact = true)
}

@Preview(name = "Settings day 800x480", widthDp = 800, heightDp = 480, showBackground = true)
@Composable
private fun IduCarSettingsPanelPreviewDayWide() {
    SettingsPanelPreview(nightMode = false, compact = false)
}

@Preview(name = "Settings night 533x320", widthDp = 533, heightDp = 320, showBackground = true)
@Composable
private fun IduCarSettingsPanelPreviewNightCompact() {
    SettingsPanelPreview(nightMode = true, compact = true)
}

@Composable
private fun SettingsPanelPreview(nightMode: Boolean, compact: Boolean) {
    val palette = cockpitPalette(nightMode = nightMode)
    Box(
        modifier = Modifier.fillMaxSize().background(palette.bg),
    ) {
        IduCarSettingsPanel(
            modifier = Modifier.fillMaxSize(),
            palette = palette,
            config = IduCarConfig(
                themeMode = IduCarThemeMode.AUTO,
                steeringVoiceKeyCode = 79,
                steeringVoiceKeyLabel = "KEYCODE_HEADSETHOOK",
            ),
            learningSteeringKey = false,
            onDeviceAiEnabled = true,
            compact = compact,
            onSelectThemeMode = {},
            onToggleLearnKey = {},
            onClearSteeringKey = {},
            onToggleSteeringDoubleTap = {},
            onToggleOnDeviceAi = {},
        )
    }
}

@Preview(name = "Settings day original compact", widthDp = 533, heightDp = 320, showBackground = true)
@Composable
private fun IduCarSettingsPanelPreviewCompactOriginal() {
    val palette = cockpitPalette(nightMode = false)
    Box(
        modifier = Modifier.fillMaxSize().background(palette.bg),
    ) {
        IduCarSettingsPanel(
            modifier = Modifier.fillMaxSize(),
            palette = palette,
            config = IduCarConfig(),
            learningSteeringKey = true,
            onDeviceAiEnabled = true,
            compact = true,
            onSelectThemeMode = {},
            onToggleLearnKey = {},
            onClearSteeringKey = {},
            onToggleSteeringDoubleTap = {},
            onToggleOnDeviceAi = {},
        )
    }
}

