package com.idupi.app.ui.screens.vehicle

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.KeyboardVoice
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.idupi.app.data.vehicle.IduCarConfig
import com.idupi.app.data.vehicle.VehicleMaintenancePolicy
import com.idupi.app.ui.theme.AppShapes
import com.idupi.app.ui.theme.AppSpacing
import com.idupi.app.ui.theme.AppTypography
import com.idupi.app.ui.theme.PrimaryIndigo
import com.idupi.app.ui.theme.SlateBorder
import com.idupi.app.ui.theme.SlateCard
import com.idupi.app.ui.theme.TextPrimary
import com.idupi.app.ui.theme.TextSecondary

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun IduCarConfigCard(
    config: IduCarConfig,
    gpsSpeedPermissionGranted: Boolean,
    onRequestGpsSpeedPermission: () -> Unit,
    onPickApps: () -> Unit,
    onLearnSteeringKey: () -> Unit,
    onClearSteeringKey: () -> Unit,
    onToggleAutoBluetooth: (Boolean) -> Unit,
    onToggleSpeakHigh: (Boolean) -> Unit,
    onToggleDoubleTap: (Boolean) -> Unit,
    webAccountConnected: Boolean,
    onConnectWebAccount: () -> Unit,
    onSignOutWebAccount: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AppSpacing.md),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.md),
        ) {
            Text("Configuración de IDUCar", style = AppTypography.titleMedium, color = TextPrimary)

            Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Accesos rápidos en el dock (${config.quickApps.size}/${VehicleMaintenancePolicy.MAX_QUICK_APPS})",
                            style = AppTypography.bodyLarge,
                            color = TextPrimary,
                        )
                        Text(
                            "Apps disponibles con 1 toque mientras conduces (ej. Waze, Maps, Spotify).",
                            style = AppTypography.bodySmall,
                            color = TextSecondary,
                        )
                    }
                    TextButton(onClick = onPickApps) {
                        Icon(Icons.Default.Apps, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Elegir", color = PrimaryIndigo)
                    }
                }
                if (config.quickApps.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        config.quickApps.forEach { app ->
                            Box(
                                modifier = Modifier
                                    .clip(AppShapes.pill)
                                    .background(PrimaryIndigo.copy(alpha = 0.14f))
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text(app.label, style = AppTypography.labelSmall, color = PrimaryIndigo)
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = SlateBorder)

            Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)) {
                Text(
                    "Cuenta para apps web (YouTube, Google)",
                    style = AppTypography.bodyLarge,
                    color = TextPrimary,
                )
                Text(
                    if (webAccountConnected) {
                        "Conectada. El auto usa la misma sesión, sin volver a pedirla."
                    } else {
                        "Sin conectar. Inicia sesión una vez en el teléfono y el auto la comparte."
                    },
                    style = AppTypography.bodySmall,
                    color = if (webAccountConnected) PrimaryIndigo else TextSecondary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
                    OutlinedButton(onClick = onConnectWebAccount, shape = AppShapes.button) {
                        Text("Conectar cuenta", style = AppTypography.bodySmall)
                    }
                    TextButton(onClick = onSignOutWebAccount, enabled = webAccountConnected) {
                        Text("Cerrar sesión", style = AppTypography.bodySmall, color = TextSecondary)
                    }
                }
            }

            HorizontalDivider(color = SlateBorder)

            Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)) {
                Text("Botón de voz del volante", style = AppTypography.bodyLarge, color = TextPrimary)
                val keyDesc = config.steeringVoiceKeyLabel?.let {
                    "Aprendido: $it (código ${config.steeringVoiceKeyCode})"
                } ?: "Estándar (Voz / Asistente / Auricular)"
                Text(keyDesc, style = AppTypography.bodySmall, color = TextSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
                    OutlinedButton(onClick = onLearnSteeringKey, shape = AppShapes.button) {
                        Icon(Icons.Default.KeyboardVoice, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Aprender botón en IDUCar", style = AppTypography.bodySmall)
                    }
                    if (config.steeringVoiceKeyCode != null) {
                        TextButton(onClick = onClearSteeringKey) {
                            Text("Restablecer", style = AppTypography.bodySmall, color = TextSecondary)
                        }
                    }
                }
            }

            HorizontalDivider(color = SlateBorder)

            Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)) {
                Text(
                    "Velocidad por GPS (respaldo cuando el auto no entrega velocidad)",
                    style = AppTypography.bodyLarge,
                    color = TextPrimary,
                )
                Text(
                    if (gpsSpeedPermissionGranted) {
                        "Permiso concedido. Solo se usa mientras IDUCar está abierto."
                    } else {
                        "Sin permiso. IDUCar usa la velocidad del auto cuando está disponible."
                    },
                    style = AppTypography.bodySmall,
                    color = TextSecondary,
                )
                if (!gpsSpeedPermissionGranted) {
                    OutlinedButton(onClick = onRequestGpsSpeedPermission, shape = AppShapes.button) {
                        Text("Conceder permiso de ubicación", style = AppTypography.bodySmall)
                    }
                }
            }

            HorizontalDivider(color = SlateBorder)

            ConfigToggleRow(
                title = "Aviso automático al conectar Bluetooth del auto",
                subtitle = "Muestra acceso directo a IDUCar al detectar el Bluetooth de tu vehículo.",
                checked = config.autoNotifyOnCarBluetooth,
                onCheckedChange = onToggleAutoBluetooth,
            )
            ConfigToggleRow(
                title = "Leer alertas urgentes en voz alta",
                subtitle = "Narra automáticamente mensajes de alta prioridad mientras IDUCar está abierto.",
                checked = config.speakHighAlertsAutomatically,
                onCheckedChange = onToggleSpeakHigh,
            )
            ConfigToggleRow(
                title = "Doble toque de Siguiente/Play en el volante",
                subtitle = "Alternativa rápida para activar el micrófono de IDUPI sin tocar la pantalla.",
                checked = config.enableSteeringDoubleTap,
                onCheckedChange = onToggleDoubleTap,
            )
        }
    }
}

@Composable
private fun ConfigToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = AppTypography.bodyLarge, color = TextPrimary)
            Text(subtitle, style = AppTypography.bodySmall, color = TextSecondary)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
