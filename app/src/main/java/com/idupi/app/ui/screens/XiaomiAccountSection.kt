package com.idupi.app.ui.screens

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Divider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.idupi.app.data.xiaomi.cloud.XiaomiDeviceCandidate
import com.idupi.app.data.xiaomi.cloud.XiaomiWebNavigationPolicy
import com.idupi.app.data.xiaomi.pclink.XiaomiPcLinkPhase
import com.idupi.app.data.xiaomi.store.XiaomiStoredDevice
import com.idupi.app.ui.screens.settings.SettingsCard
import com.idupi.app.ui.theme.AppShapes
import com.idupi.app.ui.theme.AppSpacing
import com.idupi.app.ui.theme.AppTypography
import com.idupi.app.ui.theme.PrimaryIndigo
import com.idupi.app.ui.theme.SlateBorder
import com.idupi.app.ui.theme.StatusConnected
import com.idupi.app.ui.theme.StatusError
import com.idupi.app.ui.theme.TextPrimary
import com.idupi.app.ui.theme.TextSecondary
import com.idupi.app.viewmodel.XiaomiAccountStage
import com.idupi.app.viewmodel.XiaomiAccountViewModel

/**
 * Ajustes > Cuentas > Xiaomi.
 *
 * The primary route is the PC-assisted link (T9): the PC runs the extractor's
 * QR flow, the phone opens its `loginUrl` in the browser (Google and Xiaomi
 * Home work there) and claims the prepared device list once. Xiaomi's own login
 * page in an in-app WebView (T8) moved under "Otras formas de vincular" as
 * experimental: on some phones it renders black and needs a real device to
 * verify a fix. QR, password, extractor text and a manual key stay available.
 *
 * Imported keys are encrypted on this phone; "Quitar" deletes them.
 */
@Composable
fun XiaomiAccountSection(
    viewModel: XiaomiAccountViewModel,
    autoStartSignIn: Boolean = false,
    onAutoStartConsumed: () -> Unit = {},
) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    var showPassword by rememberSaveable { mutableStateOf(false) }
    // Extractor text and challenge URLs carry tokens: remember, never saveable.
    var pastedText by remember { mutableStateOf("") }
    var manualMac by rememberSaveable { mutableStateOf("") }
    var manualKey by remember { mutableStateOf("") }
    var webLoginOpen by rememberSaveable { mutableStateOf(false) }
    var webLoginUrl by remember { mutableStateOf(XiaomiWebNavigationPolicy.LOGIN_URL) }
    var webLoginSeedCookies by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    // PC link credentials and codes: `remember`, never `rememberSaveable`, so
    // they cannot survive process death or a backup.
    var pcFormOpen by rememberSaveable { mutableStateOf(false) }
    var pcUsername by remember { mutableStateOf("") }
    var pcPassword by remember { mutableStateOf("") }
    var pcCode by remember { mutableStateOf("") }

    // A new PC step asks for a fresh secret; never carry the previous one.
    LaunchedEffect(state.pcLink?.phase) {
        pcPassword = ""
        pcCode = ""
    }

    fun openWebLogin(url: String, seed: Map<String, String> = emptyMap()) {
        webLoginUrl = url
        webLoginSeedCookies = seed
        webLoginOpen = true
    }

    // "Conectar" from the hub starts or resumes the PC route; opening the
    // screen normally only resumes an agent-started link (T9).
    LaunchedEffect(autoStartSignIn) {
        if (autoStartSignIn) {
            viewModel.startOrResumePcLink()
            onAutoStartConsumed()
        } else {
            viewModel.refreshActiveLink()
        }
    }

    // The link was started from this phone: open its login page once. A
    // resumed, agent-started link waits for the card's button instead.
    LaunchedEffect(state.pcLink?.openLoginRequested) {
        val link = state.pcLink ?: return@LaunchedEffect
        if (!link.openLoginRequested) return@LaunchedEffect
        openXiaomiLogin(context, link.loginUrl)
        viewModel.pcLinkLoginOpened()
    }

    LaunchedEffect(state.webLoginRequest) {
        val request = state.webLoginRequest ?: return@LaunchedEffect
        openWebLogin(
            url = request.url,
            seed = request.ickCookie?.let { mapOf("ick" to it) }.orEmpty(),
        )
        viewModel.consumeWebLoginRequest()
    }

    LaunchedEffect(state.browserLoginUrl) {
        val url = state.browserLoginUrl ?: return@LaunchedEffect
        openBrowser(context, url)
        viewModel.browserLoginOpened()
    }

    if (state.pcLinkAvailable) {
        SettingsSection("VINCULAR CON AYUDA DE LA PC") {
            SettingsCard {
                Text(
                    text = "Vincular con ayuda del PC",
                    style = AppTypography.bodyLarge,
                    color = TextPrimary,
                )
                Text(
                    text = "La PC inicia sesión y busca tus equipos. Te pedirá tu usuario " +
                        "y clave aquí mismo; la clave va solo a la PC para ese inicio de " +
                        "sesión. Las cuentas de Google funcionan igual.",
                    style = AppTypography.bodySmall,
                    color = TextSecondary,
                )
                if (state.pcLink == null) {
                    if (!pcFormOpen) {
                        Button(
                            onClick = { pcFormOpen = true },
                            enabled = !state.busy,
                            shape = AppShapes.button,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = PrimaryIndigo,
                                contentColor = Color.White,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Vincular con ayuda del PC", style = AppTypography.bodySmall)
                        }
                    } else {
                        PcAccountForm(
                            username = pcUsername,
                            password = pcPassword,
                            busy = state.busy,
                            onUsernameChange = { pcUsername = it },
                            onPasswordChange = { pcPassword = it },
                        )
                        Text(
                            text = "Tu clave no se guarda en el teléfono ni se escribe en " +
                                "los registros.",
                            style = AppTypography.labelSmall,
                            color = TextSecondary,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
                            Button(
                                onClick = {
                                    viewModel.startPcLink(pcUsername, pcPassword)
                                    pcPassword = ""
                                    pcFormOpen = false
                                },
                                enabled = pcUsername.isNotBlank() &&
                                    pcPassword.isNotBlank() &&
                                    !state.busy,
                                shape = AppShapes.button,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = PrimaryIndigo,
                                    contentColor = Color.White,
                                ),
                            ) {
                                Text("Vincular", style = AppTypography.bodySmall)
                            }
                            TextButton(
                                onClick = {
                                    pcFormOpen = false
                                    pcPassword = ""
                                },
                            ) {
                                Text("Cancelar", style = AppTypography.labelSmall, color = PrimaryIndigo)
                            }
                        }
                    }
                }
            }

            state.pcLink?.let { link ->
                SettingsCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (link.resumed) {
                                "Enlace iniciado en la PC"
                            } else {
                                "Vinculación con la PC"
                            },
                            style = AppTypography.bodyLarge,
                            color = TextPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = link.statusLabel(),
                            style = AppTypography.labelSmall,
                            color = if (link.phase == XiaomiPcLinkPhase.FAILED ||
                                link.phase == XiaomiPcLinkPhase.EXPIRED
                            ) {
                                StatusError
                            } else {
                                StatusConnected
                            },
                        )
                    }
                    Text(
                        text = link.statusLine(),
                        style = AppTypography.bodySmall,
                        color = if (link.phase == XiaomiPcLinkPhase.FAILED) {
                            StatusError
                        } else {
                            TextSecondary
                        },
                    )
                    if (link.phase == XiaomiPcLinkPhase.WAITING ||
                        link.phase == XiaomiPcLinkPhase.SCANNING ||
                        link.phase == XiaomiPcLinkPhase.READY
                    ) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = PrimaryIndigo,
                            trackColor = SlateBorder,
                        )
                    }
                    if (link.canOpenLogin) {
                        Text(
                            text = "Completa el inicio de sesión en el navegador; IDUPI " +
                                "sigue esperando para traer tus equipos.",
                            style = AppTypography.labelSmall,
                            color = TextSecondary,
                        )
                        OutlinedButton(
                            onClick = { openXiaomiLogin(context, link.loginUrl) },
                            shape = AppShapes.button,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Abrir inicio de sesión", style = AppTypography.bodySmall)
                        }
                    }
                    when {
                        link.needsCredentials -> {
                            PcAccountForm(
                                username = pcUsername,
                                password = pcPassword,
                                busy = state.busy,
                                onUsernameChange = { pcUsername = it },
                                onPasswordChange = { pcPassword = it },
                            )
                            Text(
                                text = "Es la cuenta que la PC va a usar; el agente no ve " +
                                    "estos datos.",
                                style = AppTypography.labelSmall,
                                color = TextSecondary,
                            )
                            Button(
                                onClick = {
                                    viewModel.submitPcCredentials(pcUsername, pcPassword)
                                    pcPassword = ""
                                },
                                enabled = pcUsername.isNotBlank() &&
                                    pcPassword.isNotBlank() &&
                                    !state.busy,
                                shape = AppShapes.button,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = PrimaryIndigo,
                                    contentColor = Color.White,
                                ),
                            ) {
                                Text("Enviar a la PC", style = AppTypography.bodySmall)
                            }
                        }
                        link.needsCode -> {
                            OutlinedTextField(
                                value = pcCode,
                                onValueChange = { pcCode = it },
                                label = {
                                    Text(
                                        "Código que envió Xiaomi",
                                        style = AppTypography.bodySmall,
                                    )
                                },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Button(
                                onClick = {
                                    viewModel.submitPcCode(pcCode)
                                    pcCode = ""
                                },
                                enabled = pcCode.isNotBlank() && !state.busy,
                                shape = AppShapes.button,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = PrimaryIndigo,
                                    contentColor = Color.White,
                                ),
                            ) {
                                Text("Enviar código", style = AppTypography.bodySmall)
                            }
                        }
                        link.needsCaptcha -> {
                            link.captchaBytes()?.let { bytes ->
                                XiaomiImage(
                                    bytes = bytes,
                                    description = "Captcha de Xiaomi",
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(80.dp),
                                )
                            }
                            OutlinedTextField(
                                value = pcCode,
                                onValueChange = { pcCode = it },
                                label = {
                                    Text(
                                        "Código de la imagen",
                                        style = AppTypography.bodySmall,
                                    )
                                },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Button(
                                onClick = {
                                    viewModel.submitPcCaptcha(pcCode)
                                    pcCode = ""
                                },
                                enabled = pcCode.isNotBlank() && !state.busy,
                                shape = AppShapes.button,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = PrimaryIndigo,
                                    contentColor = Color.White,
                                ),
                            ) {
                                Text("Enviar captcha", style = AppTypography.bodySmall)
                            }
                        }
                        link.phase == XiaomiPcLinkPhase.CLAIMED -> Text(
                            text = "Elige abajo los equipos que quieras importar.",
                            style = AppTypography.labelSmall,
                            color = TextSecondary,
                        )
                        link.terminal -> Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
                            Button(
                                onClick = {
                                    viewModel.dismissPcLink()
                                    pcFormOpen = true
                                },
                                enabled = !state.busy,
                                shape = AppShapes.button,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = PrimaryIndigo,
                                    contentColor = Color.White,
                                ),
                            ) {
                                Text("Empezar de nuevo", style = AppTypography.bodySmall)
                            }
                            TextButton(onClick = viewModel::dismissPcLink) {
                                Text("Cerrar", style = AppTypography.labelSmall, color = PrimaryIndigo)
                            }
                        }
                        else -> TextButton(onClick = viewModel::cancelPcLink) {
                            Text("Cancelar", style = AppTypography.labelSmall, color = PrimaryIndigo)
                        }
                    }
                    if (link.needsCredentials || link.needsCode || link.needsCaptcha) {
                        TextButton(onClick = viewModel::cancelPcLink) {
                            Text("Cancelar", style = AppTypography.labelSmall, color = PrimaryIndigo)
                        }
                    }
                }
            }
        }
    }

    state.message?.let { message ->
        Text(
            text = message,
            style = AppTypography.bodySmall,
            color = if (state.error) StatusError else TextSecondary,
            modifier = Modifier.fillMaxWidth(),
        )
    }

    if (state.stage == XiaomiAccountStage.SCANNING) {
        SettingsSection("BUSCANDO DISPOSITIVOS") {
            SettingsCard {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = PrimaryIndigo,
                    trackColor = SlateBorder,
                )
                Text(
                    text = "Consultando las ocho regiones de Xiaomi… " +
                        (state.scanProgress ?: ""),
                    style = AppTypography.bodySmall,
                    color = TextSecondary,
                )
            }
        }
    }

    if (state.candidates.isNotEmpty()) {
        SettingsSection("DISPOSITIVOS ENCONTRADOS") {
            SettingsCard {
                Text(
                    text = "Elige los que quieras importar.",
                    style = AppTypography.bodySmall,
                    color = TextSecondary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
                    TextButton(onClick = { viewModel.setAllCandidatesSelected(true) }) {
                        Text("Todos", style = AppTypography.labelSmall, color = PrimaryIndigo)
                    }
                    TextButton(onClick = { viewModel.setAllCandidatesSelected(false) }) {
                        Text("Ninguno", style = AppTypography.labelSmall, color = PrimaryIndigo)
                    }
                }
                for (candidate in state.candidates) {
                    CandidateRow(
                        candidate = candidate,
                        selected = candidate.did in state.selectedDids,
                        onSelectedChange = { selected ->
                            viewModel.toggleCandidate(candidate.did, selected)
                        },
                    )
                }
                Button(
                    onClick = viewModel::importSelected,
                    enabled = state.selectedDids.isNotEmpty() && !state.busy,
                    shape = AppShapes.button,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PrimaryIndigo,
                        contentColor = Color.White,
                    ),
                ) {
                    Text(
                        text = "Importar seleccionados (${state.selectedDids.size})",
                        style = AppTypography.bodySmall,
                    )
                }
            }
        }
    }

    SettingsSection("OTRAS FORMAS DE VINCULAR") {
        SettingsCard {
            Text(
                text = "Iniciar sesión en Xiaomi (dentro de IDUPI)",
                style = AppTypography.bodyLarge,
                color = TextPrimary,
            )
            Text(
                text = "Experimental: en algunos teléfonos la página de Xiaomi se ve en " +
                    "negro. Si te pasa, usa la vinculación con la PC o el código QR.",
                style = AppTypography.bodySmall,
                color = TextSecondary,
            )
            Button(
                onClick = { openWebLogin(XiaomiWebNavigationPolicy.LOGIN_URL) },
                enabled = !state.busy,
                shape = AppShapes.button,
                colors = ButtonDefaults.buttonColors(
                    containerColor = PrimaryIndigo,
                    contentColor = Color.White,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Iniciar sesión en Xiaomi", style = AppTypography.bodySmall)
            }
            Text(
                text = "Basado en Xiaomi Cloud Tokens Extractor (MIT).",
                style = AppTypography.labelSmall,
                color = TextSecondary,
            )
        }

        SettingsCard {
            Text(
                text = "Conectar con QR",
                style = AppTypography.bodyLarge,
                color = TextPrimary,
            )
            Text(
                text = "Escanea el código con la app Mi Home y confirma el inicio de sesión " +
                    "en el teléfono. También puedes abrirlo en el navegador.",
                style = AppTypography.bodySmall,
                color = TextSecondary,
            )

            if (state.stage == XiaomiAccountStage.QR) {
                state.qrImage?.let { bytes ->
                    XiaomiImage(
                        bytes = bytes,
                        description = "Código QR de Xiaomi",
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp),
                    )
                }
                state.loginUrl?.let { url ->
                    OutlinedButton(
                        onClick = { openBrowser(context, url) },
                        shape = AppShapes.button,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Abrir en el navegador", style = AppTypography.bodySmall, color = TextPrimary)
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = PrimaryIndigo,
                    )
                    Text(
                        text = "Esperando el escaneo…",
                        style = AppTypography.bodySmall,
                        color = TextSecondary,
                    )
                }
                TextButton(onClick = viewModel::cancelLogin) {
                    Text("Cancelar", style = AppTypography.labelSmall, color = PrimaryIndigo)
                }
            } else {
                Button(
                    onClick = { viewModel.startQrLogin() },
                    enabled = !state.busy,
                    shape = AppShapes.button,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PrimaryIndigo,
                        contentColor = Color.White,
                    ),
                ) {
                    Text("Conectar con QR", style = AppTypography.bodySmall)
                }
            }

            Divider(color = SlateBorder)

            TextButton(onClick = { showPassword = !showPassword }) {
                Text(
                    text = if (showPassword) {
                        "Ocultar correo y clave"
                    } else {
                        "Iniciar sesión con correo y clave"
                    },
                    style = AppTypography.labelSmall,
                    color = PrimaryIndigo,
                )
            }

            if (showPassword || state.stage == XiaomiAccountStage.CAPTCHA) {
                PasswordLoginForm(
                    stage = state.stage,
                    busy = state.busy,
                    captchaImage = state.captchaImage,
                    captchaWrongCode = state.captchaWrongCode,
                    onSubmit = viewModel::startPasswordLogin,
                    onSubmitCaptcha = viewModel::submitCaptcha,
                )
            }
        }

        SettingsCard {
            Text(
                text = "Pegar resultado del extractor",
                style = AppTypography.bodyLarge,
                color = TextPrimary,
            )
            Text(
                text = "Copia el texto completo que imprime el extractor en la PC y pégalo aquí.",
                style = AppTypography.bodySmall,
                color = TextSecondary,
            )
            OutlinedTextField(
                value = pastedText,
                onValueChange = { pastedText = it },
                label = { Text("Texto del extractor", style = AppTypography.bodySmall) },
                minLines = 5,
                textStyle = AppTypography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = {
                    viewModel.parseExtractor(pastedText)
                    pastedText = ""
                },
                enabled = pastedText.isNotBlank() && !state.busy,
                shape = AppShapes.button,
                colors = ButtonDefaults.buttonColors(
                    containerColor = PrimaryIndigo,
                    contentColor = Color.White,
                ),
            ) {
                Text("Leer texto", style = AppTypography.bodySmall)
            }
        }

        SettingsCard {
            Text(
                text = "Llave manual",
                style = AppTypography.bodyLarge,
                color = TextPrimary,
            )
            OutlinedTextField(
                value = manualMac,
                onValueChange = { manualMac = it },
                label = { Text("MAC del dispositivo (opcional)", style = AppTypography.bodySmall) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = manualKey,
                onValueChange = { manualKey = it },
                label = { Text("Llave BLE (32 hex)", style = AppTypography.bodySmall) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = "Si dejas la MAC vacía, la llave se usa para la pesa S200.",
                style = AppTypography.labelSmall,
                color = TextSecondary,
            )
            Button(
                onClick = {
                    viewModel.addManualKey(manualMac, manualKey)
                    manualKey = ""
                },
                enabled = !state.busy,
                shape = AppShapes.button,
                colors = ButtonDefaults.buttonColors(
                    containerColor = PrimaryIndigo,
                    contentColor = Color.White,
                ),
            ) {
                Text("Guardar llave", style = AppTypography.bodySmall)
            }
        }
    }

    SettingsSection("IMPORTADO") {
        SettingsCard {
            if (state.importedDevices.isEmpty() && state.storedKeys.defaultKey == null &&
                state.storedKeys.byMac.isEmpty()
            ) {
                Text(
                    text = "Todavía no hay dispositivos ni llaves importadas.",
                    style = AppTypography.bodySmall,
                    color = TextSecondary,
                )
            }
            for (device in state.importedDevices) {
                ImportedDeviceRow(device = device, onRemove = { viewModel.removeDevice(device.did) })
            }
            state.storedKeys.defaultKey?.let {
                ImportedKeyRow(
                    label = "Llave por defecto (pesa S200)",
                    onRemove = { viewModel.removeKey(null) },
                )
            }
            for (mac in state.storedKeys.byMac.keys) {
                ImportedKeyRow(
                    label = "Llave …:${mac.takeLast(5)}",
                    onRemove = { viewModel.removeKey(mac) },
                )
            }
        }
    }

    if (webLoginOpen) {
        XiaomiWebLoginSheet(
            initialUrl = webLoginUrl,
            seedCookies = webLoginSeedCookies,
            onCookies = { cookies ->
                webLoginOpen = false
                viewModel.startPassTokenLogin(
                    passToken = cookies.passToken,
                    userId = cookies.userId,
                    deviceId = cookies.deviceId,
                )
            },
            onBrowserLogin = {
                webLoginOpen = false
                viewModel.startQrLoginInBrowser()
            },
            onExternalUrl = { url -> openBrowser(context, url) },
            onDismiss = { webLoginOpen = false },
        )
    }
}

@Composable
private fun PcAccountForm(
    username: String,
    password: String,
    busy: Boolean,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = username,
        onValueChange = onUsernameChange,
        label = {
            Text(
                "Usuario de Xiaomi (correo, teléfono o ID)",
                style = AppTypography.bodySmall,
            )
        },
        singleLine = true,
        enabled = !busy,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = password,
        onValueChange = onPasswordChange,
        label = { Text("Clave de Xiaomi", style = AppTypography.bodySmall) },
        singleLine = true,
        enabled = !busy,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun PasswordLoginForm(
    stage: XiaomiAccountStage,
    busy: Boolean,
    captchaImage: ByteArray?,
    captchaWrongCode: Boolean,
    onSubmit: (String, String) -> Unit,
    onSubmitCaptcha: (String) -> Unit,
) {
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var captchaCode by remember { mutableStateOf("") }

    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
        OutlinedTextField(
            value = email,
            onValueChange = { email = it },
            label = { Text("Correo o teléfono", style = AppTypography.bodySmall) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("Contraseña", style = AppTypography.bodySmall) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = "Tu contraseña se usa solo para pedir la sesión; no se guarda. " +
                "Si Xiaomi pide otra verificación, se abre su página aquí mismo.",
            style = AppTypography.labelSmall,
            color = TextSecondary,
        )
        Button(
            onClick = {
                onSubmit(email, password)
                password = ""
            },
            enabled = !busy,
            shape = AppShapes.button,
            colors = ButtonDefaults.buttonColors(
                containerColor = PrimaryIndigo,
                contentColor = Color.White,
            ),
        ) {
            Text("Entrar", style = AppTypography.bodySmall)
        }

        if (stage == XiaomiAccountStage.CAPTCHA) {
            Divider(color = SlateBorder)
            Text(
                text = "Xiaomi pidió un captcha.",
                style = AppTypography.bodySmall,
                color = TextPrimary,
            )
            captchaImage?.let { bytes ->
                XiaomiImage(
                    bytes = bytes,
                    description = "Captcha de Xiaomi",
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(80.dp),
                )
            }
            OutlinedTextField(
                value = captchaCode,
                onValueChange = { captchaCode = it },
                label = { Text("Código de la imagen", style = AppTypography.bodySmall) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                modifier = Modifier.fillMaxWidth(),
            )
            if (captchaWrongCode) {
                Text(
                    text = "El código no coincide. Escribe el nuevo.",
                    style = AppTypography.labelSmall,
                    color = StatusError,
                )
            }
            Button(
                onClick = {
                    onSubmitCaptcha(captchaCode)
                    captchaCode = ""
                },
                enabled = !busy && captchaCode.isNotBlank(),
                shape = AppShapes.button,
                colors = ButtonDefaults.buttonColors(
                    containerColor = PrimaryIndigo,
                    contentColor = Color.White,
                ),
            ) {
                Text("Verificar captcha", style = AppTypography.bodySmall)
            }
        }
    }
}

@Composable
private fun CandidateRow(
    candidate: XiaomiDeviceCandidate,
    selected: Boolean,
    onSelectedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = AppSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = selected, onCheckedChange = onSelectedChange)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = candidate.name.ifBlank { candidate.did },
                style = AppTypography.bodyLarge,
                color = TextPrimary,
            )
            Text(
                text = "${candidate.model.ifBlank { "Modelo desconocido" }} · " +
                    candidate.typeLabel,
                style = AppTypography.labelSmall,
                color = TextSecondary,
            )
            Text(
                text = keyTokenLabel(candidate),
                style = AppTypography.labelSmall,
                color = if (candidate.hasKey || candidate.hasToken) StatusConnected else TextSecondary,
            )
        }
    }
}

@Composable
private fun ImportedDeviceRow(device: XiaomiStoredDevice, onRemove: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = device.name.ifBlank { device.did },
                style = AppTypography.bodyLarge,
                color = TextPrimary,
            )
            Text(
                text = "${device.model.ifBlank { "Modelo desconocido" }} · " +
                    if (device.did.startsWith("blt.")) "Bluetooth" else "Wi-Fi",
                style = AppTypography.labelSmall,
                color = TextSecondary,
            )
        }
        TextButton(onClick = onRemove) {
            Text("Quitar", style = AppTypography.labelSmall, color = PrimaryIndigo)
        }
    }
}

@Composable
private fun ImportedKeyRow(label: String, onRemove: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = AppTypography.bodySmall,
            color = TextPrimary,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onRemove) {
            Text("Quitar", style = AppTypography.labelSmall, color = PrimaryIndigo)
        }
    }
}

@Composable
private fun XiaomiImage(bytes: ByteArray, description: String, modifier: Modifier) {
    val bitmap = remember(bytes) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
    if (bitmap != null) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = description,
            modifier = modifier,
            contentScale = ContentScale.Fit,
        )
    }
}

private fun keyTokenLabel(candidate: XiaomiDeviceCandidate): String = when {
    candidate.isBluetooth && candidate.hasKey -> "Con llave BLE"
    candidate.isBluetooth -> "Sin llave BLE"
    candidate.hasToken -> "Con token"
    else -> "Sin token"
}

/** The QR long poll is server-side, so a browser or Custom Tab completes it. */
private fun openBrowser(context: Context, url: String) {
    runCatching {
        CustomTabsIntent.Builder().build().launchUrl(context, Uri.parse(url))
    }.onFailure {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
    }
}

/**
 * Opens the PC link's `loginUrl` on the phone (T9). ACTION_VIEW first: Google's
 * sign-in works in a real browser, and Xiaomi Home can handle the link when it
 * is installed. A Custom Tab is the fallback. The URL's query string is the
 * long-poll credential and is never logged.
 */
private fun openXiaomiLogin(context: Context, url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
        .onFailure { openBrowser(context, url) }
}
