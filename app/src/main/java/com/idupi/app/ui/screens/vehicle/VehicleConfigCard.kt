package com.idupi.app.ui.screens.vehicle

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.KeyboardVoice
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.idupi.app.data.vehicle.IduCarCarHealth
import com.idupi.app.data.vehicle.IduCarConfig
import com.idupi.app.data.vehicle.IduCarPaint
import com.idupi.app.data.vehicle.IduCarPaletteChoice
import com.idupi.app.data.vehicle.VehicleMaintenancePolicy
import com.idupi.app.data.vehicle.obd.ObdBondedDevice
import com.idupi.app.data.vehicle.obd.ObdErrorKind
import com.idupi.app.data.vehicle.obd.ObdState
import com.idupi.app.ui.theme.AppShapes
import com.idupi.app.ui.theme.AppSpacing
import com.idupi.app.ui.theme.AppTypography
import com.idupi.app.ui.theme.PrimaryIndigo
import com.idupi.app.ui.theme.SlateBorder
import com.idupi.app.ui.theme.SlateCard
import com.idupi.app.ui.iducar.cockpitPalette
import com.idupi.app.ui.iducar.IduCarPalettePolicy
import com.idupi.app.ui.iducar.model.IduCarModelView
import com.idupi.app.ui.theme.TextPrimary
import com.idupi.app.ui.theme.TextSecondary
import com.idupi.app.ui.theme.ThemePalettes
import java.util.Locale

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
    onToggleWaterDropSound: (Boolean) -> Unit,
    webAccountConnected: Boolean,
    onConnectWebAccount: () -> Unit,
    onSignOutWebAccount: () -> Unit,
    obdEnabled: Boolean,
    obdDeviceAddress: String?,
    obdBondedDevices: List<ObdBondedDevice>,
    obdBluetoothPermissionGranted: Boolean,
    obdState: ObdState,
    onToggleObd: (Boolean) -> Unit,
    onSelectObdDevice: (String) -> Unit,
    onRequestBluetoothPermission: () -> Unit,
    carModelPresent: Boolean,
    carModelSizeBytes: Long,
    carModelVersion: Long,
    carModelPath: String?,
    carModelAuthor: String,
    carModelLicense: String,
    carModelFeedback: String?,
    carModelBusy: Boolean,
    onImportCarModel: () -> Unit,
    onRemoveCarModel: () -> Unit,
    onCarModelCreditChange: (String, String) -> Unit,
    carPaint: IduCarPaint = IduCarPaint.SILVER,
    onCarPaintChange: (IduCarPaint) -> Unit = {},
    paletteChoice: IduCarPaletteChoice = IduCarPaletteChoice.FOLLOW_IDUPI,
    onPaletteChoiceChange: (IduCarPaletteChoice) -> Unit = {},
    placesKeyConfigured: Boolean = false,
    onSavePlacesKey: (String) -> Unit = {},
    onClearPlacesKey: () -> Unit = {},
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
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
        ) {
            Text("Configuración de IDUCar", style = AppTypography.titleMedium, color = TextPrimary)
            Text(
                "Todo empieza cerrado; abre solo el grupo que quieras cambiar.",
                style = AppTypography.bodySmall,
                color = TextSecondary,
            )

            // 1) Screen and 3D model.
            CollapsibleSettingSection(title = "Pantalla y modelo 3D") {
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

                // A3: the cockpit's colours follow IDUPI or a palette picked here.
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)) {
                    Text(
                        "Colores de IDUCar",
                        style = AppTypography.bodyLarge,
                        color = TextPrimary,
                    )
                    Text(
                        if (paletteChoice == IduCarPaletteChoice.FOLLOW_IDUPI) {
                            "El auto usa los mismos colores que IDUPI y cambia contigo."
                        } else {
                            "El auto usa ${paletteChoice.label} solo en su pantalla."
                        },
                        style = AppTypography.bodySmall,
                        color = TextSecondary,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        IduCarPaletteChoice.entries.forEach { choice ->
                            PaletteChoiceChip(
                                choice = choice,
                                selected = choice == paletteChoice,
                                onClick = { onPaletteChoiceChange(choice) },
                            )
                        }
                    }
                }

                HorizontalDivider(color = SlateBorder)

                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)) {
                    Text(
                        "Modelo 3D de mi auto",
                        style = AppTypography.bodyLarge,
                        color = TextPrimary,
                    )
                    Text(
                        if (carModelPresent) {
                            "Importado · " + String.format(
                                Locale.getDefault(),
                                "%.1f MB",
                                carModelSizeBytes / (1024.0 * 1024.0),
                            )
                        } else {
                            "Sin modelo importado."
                        },
                        style = AppTypography.bodySmall,
                        color = if (carModelPresent) PrimaryIndigo else TextSecondary,
                    )
                    Text(
                        "Se guarda solo en este teléfono y no se sube.",
                        style = AppTypography.bodySmall,
                        color = TextSecondary,
                    )
                    if (carModelPresent && carModelPath != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(170.dp),
                        ) {
                            IduCarModelView(
                                modelPath = carModelPath,
                                modelVersion = carModelVersion,
                                projectedCarDisplay = false,
                                nightMode = false,
                                speedKmh = 0f,
                                health = IduCarCarHealth(),
                                palette = cockpitPalette(nightMode = false).copy(surface = SlateCard),
                                modifier = Modifier.fillMaxSize(),
                                paint = carPaint,
                                loadingText = "Cargando modelo…",
                                failedText = "No se pudo mostrar el modelo",
                            )
                            val credit = listOfNotNull(
                                carModelAuthor.takeIf { it.isNotBlank() },
                                carModelLicense.takeIf { it.isNotBlank() },
                            ).joinToString(" · ")
                            if (credit.isNotBlank()) {
                                Text(
                                    "Modelo: $credit",
                                    style = AppTypography.bodySmall,
                                    color = TextSecondary,
                                    maxLines = 1,
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .padding(6.dp)
                                        .background(SlateCard.copy(alpha = 0.85f))
                                        .padding(horizontal = 4.dp, vertical = 1.dp),
                                )
                            }
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(170.dp)
                                .background(SlateCard),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "Importa el modelo 3D de tu auto en Vehículo → Configuración de IDUCar",
                                style = AppTypography.bodySmall,
                                color = TextSecondary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 24.dp),
                            )
                        }
                    }
                    if (carModelPresent) {
                        CarPaintPicker(selected = carPaint, onSelect = onCarPaintChange)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
                        OutlinedButton(
                            onClick = onImportCarModel,
                            enabled = !carModelBusy,
                            shape = AppShapes.button,
                        ) {
                            Text(
                                if (carModelBusy) "Importando…" else "Importar modelo (.glb)",
                                style = AppTypography.bodySmall,
                            )
                        }
                        if (carModelPresent) {
                            TextButton(onClick = onRemoveCarModel) {
                                Text(
                                    "Quitar modelo",
                                    style = AppTypography.bodySmall,
                                    color = TextSecondary,
                                )
                            }
                        }
                    }
                    if (carModelFeedback != null) {
                        Text(
                            carModelFeedback,
                            style = AppTypography.bodySmall,
                            color = PrimaryIndigo,
                        )
                    }
                    OutlinedTextField(
                        value = carModelAuthor,
                        onValueChange = { onCarModelCreditChange(it, carModelLicense) },
                        label = { Text("Autor") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = carModelLicense,
                        onValueChange = { onCarModelCreditChange(carModelAuthor, it) },
                        label = { Text("Licencia") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            HorizontalDivider(color = SlateBorder)

            // 2) Voice and wheel controls.
            CollapsibleSettingSection(title = "Voz y controles") {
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
                ConfigToggleRow(
                    title = "Sonido de gota en IDUCar",
                    subtitle = "Suena una gota breve antes de anunciar una alerta en el auto.",
                    checked = config.waterDropSoundEnabled,
                    onCheckedChange = onToggleWaterDropSound,
                )
            }

            HorizontalDivider(color = SlateBorder)

            // 3) Navigation and Google Places.
            CollapsibleSettingSection(title = "Navegación y Google Places") {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)) {
                    Text(
                        "Google Places (destinos)",
                        style = AppTypography.bodyLarge,
                        color = TextPrimary,
                    )
                    Text(
                        if (placesKeyConfigured) {
                            "Clave guardada. Busca destinos en Google antes de OpenStreetMap."
                        } else {
                            "Opcional. Sin clave, los destinos se buscan en OpenStreetMap."
                        },
                        style = AppTypography.bodySmall,
                        color = if (placesKeyConfigured) PrimaryIndigo else TextSecondary,
                    )
                    var placesKey by remember { mutableStateOf("") }
                    OutlinedTextField(
                        value = placesKey,
                        onValueChange = { placesKey = it },
                        label = { Text("Clave de Google Places (opcional)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
                        OutlinedButton(
                            onClick = {
                                onSavePlacesKey(placesKey)
                                placesKey = ""
                            },
                            enabled = placesKey.isNotBlank(),
                            shape = AppShapes.button,
                        ) {
                            Text("Guardar clave", style = AppTypography.bodySmall)
                        }
                        if (placesKeyConfigured) {
                            TextButton(onClick = onClearPlacesKey) {
                                Text("Quitar", style = AppTypography.bodySmall, color = TextSecondary)
                            }
                        }
                    }
                    Text(
                        "Se guarda cifrada con la llave del teléfono y nunca se muestra completa. " +
                            "IDUCar la usa hasta 4.500 veces al mes y luego vuelve a OpenStreetMap.",
                        style = AppTypography.bodySmall,
                        color = TextSecondary,
                    )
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
            }

            HorizontalDivider(color = SlateBorder)

            // 4) Web account.
            CollapsibleSettingSection(title = "Cuenta web") {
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
            }

            HorizontalDivider(color = SlateBorder)

            // 5) OBD2 adapter.
            CollapsibleSettingSection(title = "Sensores y adaptador OBD2") {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)) {
                    Text(
                        "Adaptador OBD2 (ELM327)",
                        style = AppTypography.bodyLarge,
                        color = TextPrimary,
                    )
                    Text(
                        obdStateText(obdState),
                        style = AppTypography.bodySmall,
                        color = if (obdState is ObdState.On) PrimaryIndigo else TextSecondary,
                    )
                    Text(
                        "Enciende el auto y empareja el adaptador en Ajustes de Bluetooth (PIN 1234 o 0000).",
                        style = AppTypography.bodySmall,
                        color = TextSecondary,
                    )
                    if (!obdBluetoothPermissionGranted) {
                        OutlinedButton(
                            onClick = onRequestBluetoothPermission,
                            shape = AppShapes.button,
                        ) {
                            Text("Conceder permiso de Bluetooth", style = AppTypography.bodySmall)
                        }
                    } else {
                        if (obdBondedDevices.isEmpty()) {
                            Text(
                                "Sin dispositivos emparejados.",
                                style = AppTypography.bodySmall,
                                color = TextSecondary,
                            )
                        } else {
                            obdBondedDevices.forEach { device ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(AppShapes.button)
                                        .clickable { onSelectObdDevice(device.address) }
                                        .padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.xs),
                                ) {
                                    RadioButton(
                                        selected = device.address == obdDeviceAddress,
                                        onClick = { onSelectObdDevice(device.address) },
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            device.name,
                                            style = AppTypography.bodyLarge,
                                            color = TextPrimary,
                                        )
                                        Text(
                                            device.address,
                                            style = AppTypography.bodySmall,
                                            color = TextSecondary,
                                        )
                                    }
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Usar adaptador OBD2",
                                    style = AppTypography.bodyLarge,
                                    color = TextPrimary,
                                )
                                Text(
                                    "Solo se conecta mientras IDUCar está abierto.",
                                    style = AppTypography.bodySmall,
                                    color = TextSecondary,
                                )
                            }
                            Switch(
                                checked = obdEnabled,
                                onCheckedChange = onToggleObd,
                                enabled = obdDeviceAddress != null,
                            )
                        }
                    }
                }
            }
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

private fun obdStateText(state: ObdState): String = when (state) {
    ObdState.Off -> "Desconectado"
    ObdState.Connecting -> "Conectando…"
    is ObdState.On -> {
        // ATDPN answers "A6" (auto, protocol 6); show the protocol number.
        val protocol = state.protocol.removePrefix("A").ifBlank { "?" }
        "Conectado · ${state.adapterVersion} · protocolo $protocol"
    }
    is ObdState.Error -> when (state.kind) {
        ObdErrorKind.BLUETOOTH_OFF -> "Bluetooth apagado. Actívalo en el teléfono."
        ObdErrorKind.NO_PERMISSION ->
            "Falta el permiso de Bluetooth. Concédelo para usar el adaptador."
        ObdErrorKind.NOT_PAIRED ->
            "El adaptador no está emparejado. Empareja el ELM327 en Ajustes de Bluetooth."
        ObdErrorKind.ADAPTER_UNREACHABLE ->
            "No se pudo conectar. Revisa que el adaptador esté encendido y cerca."
        ObdErrorKind.ADAPTER_SILENT ->
            "El adaptador no responde. Desconéctalo y vuelve a probar."
        ObdErrorKind.CAR_SILENT ->
            "El adaptador responde, pero el auto no. Enciende el contacto."
        ObdErrorKind.CONNECTION_LOST ->
            "Se perdió la conexión. Se reintentará solo."
    }
}

/** A3: one palette choice pill with its accent dot; "Igual que IDUPI" first. */
@Composable
private fun PaletteChoiceChip(
    choice: IduCarPaletteChoice,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val preset = IduCarPalettePolicy.presetFor(choice)
    val dot = preset
        ?.let { target -> ThemePalettes.presets.first { it.preset == target }.accent }
        ?: PrimaryIndigo
    Row(
        modifier = Modifier
            .clip(AppShapes.pill)
            .background(if (selected) PrimaryIndigo.copy(alpha = 0.16f) else SlateCard)
            .border(1.dp, if (selected) PrimaryIndigo else SlateBorder, AppShapes.pill)
            .clickable(role = Role.RadioButton, onClickLabel = choice.label) { onClick() }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(12.dp)
                .clip(CircleShape)
                .background(dot),
        )
        Text(
            text = choice.label,
            style = AppTypography.labelSmall,
            color = if (selected) PrimaryIndigo else TextPrimary,
        )
    }
}

/** The six Celerio factory colours; the chosen one paints the 3D car. */
@Composable
private fun CarPaintPicker(selected: IduCarPaint, onSelect: (IduCarPaint) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)) {
        Text(
            "Color: ${selected.label}",
            style = AppTypography.bodySmall,
            color = TextPrimary,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
            IduCarPaint.entries.forEach { paint ->
                val isSelected = paint == selected
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .border(
                            width = if (isSelected) 3.dp else 1.dp,
                            color = if (isSelected) PrimaryIndigo else SlateBorder,
                            shape = CircleShape,
                        )
                        .padding(if (isSelected) 5.dp else 3.dp)
                        .clip(CircleShape)
                        .background(Color(paint.swatch))
                        .clickable(role = Role.RadioButton, onClickLabel = paint.label) {
                            onSelect(paint)
                        },
                )
            }
        }
    }
}
