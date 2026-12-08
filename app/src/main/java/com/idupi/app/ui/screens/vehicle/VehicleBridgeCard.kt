package com.idupi.app.ui.screens.vehicle

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.idupi.app.data.vehicle.IduCarBridgeRole
import com.idupi.app.data.vehicle.IduCarConfig
import com.idupi.app.data.vehicle.bridge.IduCarBridgeProtocol
import com.idupi.app.data.vehicle.bridge.IduCarBridgeServerStatus
import com.idupi.app.ui.theme.AppShapes
import com.idupi.app.ui.theme.AppSpacing
import com.idupi.app.ui.theme.AppTypography
import com.idupi.app.ui.theme.PrimaryIndigo
import com.idupi.app.ui.theme.SlateBorder
import com.idupi.app.ui.theme.SlateCard
import com.idupi.app.ui.theme.StatusConnected
import com.idupi.app.ui.theme.StatusError
import com.idupi.app.ui.theme.TextPrimary
import com.idupi.app.ui.theme.TextSecondary

/**
 * Modular settings card for IDUCar Phase 2:
 *  - Optional Home / Car-Dock Launcher mode (off by default on normal phones)
 *  - Explicit local-only Phone Host service & one-time HMAC pairing controls
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VehicleBridgeCard(
    config: IduCarConfig,
    launcherEnabled: Boolean,
    serverStatus: IduCarBridgeServerStatus,
    discoveredHostIp: String?,
    bridgeFeedback: String?,
    bridgeBusy: Boolean,
    onToggleLauncherMode: (Boolean) -> Unit,
    onOpenHomeSettings: () -> Unit,
    onSelectRole: (IduCarBridgeRole) -> Unit,
    onStartHostBridge: () -> Unit,
    onStopHostBridge: () -> Unit,
    onRotatePin: () -> Unit,
    onRefreshIps: () -> Unit,
    onDiscoverPhone: () -> Unit,
    onPairAndTestClient: (hostIp: String, pin: String) -> Unit,
    onTestPairedClient: () -> Unit,
) {
    var hostIpInput by remember(config.bridgeHostIp) { mutableStateOf(config.bridgeHostIp) }
    var pinInput by remember { mutableStateOf("") }

    LaunchedEffect(discoveredHostIp) {
        if (!discoveredHostIp.isNullOrBlank()) {
            hostIpInput = discoveredHostIp
        }
    }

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
            Text(
                "IDUCar en el auto",
                style = AppTypography.titleMedium,
                color = TextPrimary,
            )

            CollapsibleSettingSection(title = "Puente y launcher") {
                // Section 1: Optional Car Launcher Mode
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Modo Launcher del auto (AI Box / Radio Android)",
                                style = AppTypography.bodyLarge,
                                color = TextPrimary,
                            )
                            Text(
                                "Actívalo solo en una AI Box o pantalla Android del auto. Conserva todas tus apps de fábrica y YouTube/Waze desde IDUCar.",
                                style = AppTypography.bodySmall,
                                color = TextSecondary,
                            )
                        }
                        Switch(
                            checked = launcherEnabled,
                            onCheckedChange = onToggleLauncherMode,
                        )
                    }
                    if (launcherEnabled) {
                        OutlinedButton(onClick = onOpenHomeSettings, shape = AppShapes.button) {
                            Icon(Icons.Default.Home, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Elegir IDUCar como pantalla de inicio", style = AppTypography.bodySmall)
                        }
                    }
                }

                HorizontalDivider(color = SlateBorder)

                // Section 2: Local Bridge Role Selector
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
                    Text(
                        "Puente local Teléfono ↔ Pantalla del auto",
                        style = AppTypography.bodyLarge,
                        color = TextPrimary,
                    )
                    Text(
                        "Enlaza tu teléfono con una AI Box por Hotspot o Wi-Fi local (sin nube, con emparejamiento HMAC de un solo uso).",
                        style = AppTypography.bodySmall,
                        color = TextSecondary,
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        IduCarBridgeRole.entries.forEach { role ->
                            val selected = config.bridgeRole == role
                            Box(
                                modifier = Modifier
                                    .clip(AppShapes.pill)
                                    .background(
                                        if (selected) PrimaryIndigo else PrimaryIndigo.copy(alpha = 0.08f)
                                    )
                                    .border(
                                        width = 1.dp,
                                        color = if (selected) PrimaryIndigo else SlateBorder,
                                        shape = AppShapes.pill,
                                    )
                                    .clickable { onSelectRole(role) }
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                            ) {
                                Text(
                                    text = role.label,
                                    style = AppTypography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (selected) MaterialTheme.colorScheme.onPrimary else TextPrimary,
                                )
                            }
                        }
                    }

                    when (config.bridgeRole) {
                        IduCarBridgeRole.STANDALONE -> {
                            Text(
                                "Modo autónomo: IDUCar usa solo las notificaciones y la IA de este dispositivo.",
                                style = AppTypography.bodySmall,
                                color = TextSecondary,
                            )
                        }

                        IduCarBridgeRole.PHONE_HOST -> {
                            PhoneHostSection(
                                config = config,
                                serverStatus = serverStatus,
                                onStartBridge = onStartHostBridge,
                                onStopBridge = onStopHostBridge,
                                onRotatePin = onRotatePin,
                                onRefreshIps = onRefreshIps,
                            )
                        }

                        IduCarBridgeRole.CAR_CLIENT -> {
                            CarClientSection(
                                hostIp = hostIpInput,
                                pin = pinInput,
                                isPaired = IduCarBridgeProtocol.isValidSessionToken(config.bridgeToken),
                                feedback = bridgeFeedback,
                                busy = bridgeBusy,
                                onHostIpChange = { hostIpInput = it },
                                onPinChange = { pinInput = it.filter { c -> c in '0'..'9' }.take(6) },
                                onDiscoverPhone = onDiscoverPhone,
                                onPairAndTest = { onPairAndTestClient(hostIpInput, pinInput) },
                                onTestPaired = onTestPairedClient,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PhoneHostSection(
    config: IduCarConfig,
    serverStatus: IduCarBridgeServerStatus,
    onStartBridge: () -> Unit,
    onStopBridge: () -> Unit,
    onRotatePin: () -> Unit,
    onRefreshIps: () -> Unit,
) {
    val hasToken = IduCarBridgeProtocol.isValidSessionToken(config.bridgeToken)
    val hasPin = IduCarBridgeProtocol.isValidPinFormat(config.bridgePin)
    val hostServiceActive = serverStatus.running || serverStatus.waitingForNetwork

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AppShapes.card)
            .background(PrimaryIndigo.copy(alpha = 0.08f))
            .border(1.dp, SlateBorder, AppShapes.card)
            .padding(AppSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(
                Icons.Default.Wifi,
                contentDescription = null,
                tint = if (serverStatus.running) StatusConnected else TextSecondary,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = when {
                    serverStatus.running -> {
                        val endpoint = serverStatus.boundIp?.let { "$it:${serverStatus.port}" } ?: ":${serverStatus.port}"
                        val ifaceTag = serverStatus.boundInterface?.let { " ($it)" }.orEmpty()
                        "Activo en $endpoint$ifaceTag"
                    }
                    serverStatus.waitingForNetwork -> {
                        serverStatus.lastError ?: "Esperando Hotspot o Wi-Fi local…"
                    }
                    else -> {
                        serverStatus.lastError ?: "Detenido (enciéndelo al subir al auto con Hotspot/Wi-Fi)"
                    }
                },
                style = AppTypography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = when {
                    serverStatus.running -> StatusConnected
                    serverStatus.waitingForNetwork -> PrimaryIndigo
                    !serverStatus.lastError.isNullOrBlank() -> StatusError
                    else -> TextSecondary
                },
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (hasPin) "PIN de un solo uso para emparejar" else if (hasToken) "Dispositivo del auto emparejado" else "Emparejamiento cerrado",
                    style = AppTypography.labelSmall,
                    color = TextSecondary,
                )
                Text(
                    text = when {
                        hasPin -> config.bridgePin
                        hasToken -> "Sesión HMAC activa"
                        else -> "Genera un PIN"
                    },
                    fontSize = if (hasPin) 24.sp else 16.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = if (hasPin) 3.sp else 0.sp,
                    color = if (hasToken && !hasPin) StatusConnected else TextPrimary,
                )
            }
            TextButton(onClick = onRotatePin) {
                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Nuevo PIN", color = PrimaryIndigo)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
        ) {
            Button(
                onClick = if (hostServiceActive) onStopBridge else onStartBridge,
                shape = AppShapes.button,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (hostServiceActive) StatusError else PrimaryIndigo,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    if (hostServiceActive) Icons.Default.Stop else Icons.Default.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (hostServiceActive) "Detener puente" else "Iniciar puente local")
            }
            OutlinedButton(onClick = onRefreshIps, shape = AppShapes.button) {
                Text("IP", style = AppTypography.bodySmall)
            }
        }

        if (!serverStatus.running && serverStatus.localIps.isNotEmpty()) {
            Text(
                text = "IPs locales detectadas: ${serverStatus.localIps.take(2).joinToString(" · ")}",
                style = AppTypography.labelSmall,
                color = TextSecondary,
            )
        }
    }
}

@Composable
private fun CarClientSection(
    hostIp: String,
    pin: String,
    isPaired: Boolean,
    feedback: String?,
    busy: Boolean,
    onHostIpChange: (String) -> Unit,
    onPinChange: (String) -> Unit,
    onDiscoverPhone: () -> Unit,
    onPairAndTest: () -> Unit,
    onTestPaired: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
        if (isPaired) {
            OutlinedButton(
                onClick = onTestPaired,
                enabled = !busy,
                shape = AppShapes.button,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Default.Wifi, contentDescription = null, tint = StatusConnected, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Probar enlace emparejado ($hostIp)")
            }
        }

        OutlinedButton(
            onClick = onDiscoverPhone,
            enabled = !busy,
            shape = AppShapes.button,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(if (busy) "Buscando teléfono en la red…" else "Buscar teléfono (mDNS)")
        }

        OutlinedTextField(
            value = hostIp,
            onValueChange = onHostIpChange,
            label = { Text("IP local del teléfono (ej. 192.168.43.1)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
            value = pin,
            onValueChange = onPinChange,
            label = { Text("PIN de un solo uso (6 dígitos)") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
        )

        Button(
            onClick = onPairAndTest,
            enabled = !busy,
            shape = AppShapes.button,
            colors = ButtonDefaults.buttonColors(
                containerColor = PrimaryIndigo,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (busy) "Emparejando…" else "Emparejar y probar enlace")
        }

        if (!feedback.isNullOrBlank()) {
            Text(
                text = feedback,
                style = AppTypography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = if (feedback.startsWith("Conectado")) StatusConnected else TextSecondary,
            )
        }
    }
}
