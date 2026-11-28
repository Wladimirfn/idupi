package com.idupi.app.ui.screens

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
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
 * Ajustes > Cuenta Xiaomi: link an account once (QR recommended, password with
 * captcha/email as alternatives), scan every region, import the selected
 * devices, paste the extractor's text, or store one BLE key by hand.
 *
 * Imported keys are encrypted on this phone; "Quitar" deletes them.
 */
@Composable
fun XiaomiAccountSection(viewModel: XiaomiAccountViewModel) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    var showPassword by rememberSaveable { mutableStateOf(false) }
    var pastedText by rememberSaveable { mutableStateOf("") }
    var manualMac by rememberSaveable { mutableStateOf("") }
    var manualKey by remember { mutableStateOf("") }

    SettingsSection {
        SettingsCard {
            Text("Cómo funciona", style = AppTypography.titleSmall, color = TextPrimary)
            Text(
                text = "La conexión usa la API no oficial de Xiaomi. IDUPI guarda solo las " +
                    "llaves de tus dispositivos, cifradas en este teléfono; nunca tu contraseña. " +
                    "«Quitar» borra las llaves importadas.",
                style = AppTypography.bodySmall,
                color = TextSecondary,
            )
            Text(
                text = "Basado en Xiaomi Cloud Tokens Extractor (MIT).",
                style = AppTypography.labelSmall,
                color = TextSecondary,
            )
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

    SettingsSection("CONECTAR") {
        SettingsCard {
            Text(
                text = "Conectar con QR (recomendado)",
                style = AppTypography.bodyLarge,
                color = TextPrimary,
            )
            Text(
                text = "Escanea el código con la app Mi Home y confirma el inicio de sesión " +
                    "en el teléfono.",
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

            if (showPassword || state.stage == XiaomiAccountStage.CAPTCHA ||
                state.stage == XiaomiAccountStage.EMAIL_CODE
            ) {
                PasswordLoginForm(
                    stage = state.stage,
                    busy = state.busy,
                    captchaImage = state.captchaImage,
                    captchaWrongCode = state.captchaWrongCode,
                    onSubmit = viewModel::startPasswordLogin,
                    onSubmitCaptcha = viewModel::submitCaptcha,
                    onSubmitEmailCode = viewModel::submitEmailCode,
                )
            }
        }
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

    SettingsSection("PEGAR RESULTADO DEL EXTRACTOR") {
        SettingsCard {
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
                onClick = { viewModel.parseExtractor(pastedText) },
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
    }

    SettingsSection("LLAVE MANUAL") {
        SettingsCard {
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
}

@Composable
private fun PasswordLoginForm(
    stage: XiaomiAccountStage,
    busy: Boolean,
    captchaImage: ByteArray?,
    captchaWrongCode: Boolean,
    onSubmit: (String, String) -> Unit,
    onSubmitCaptcha: (String) -> Unit,
    onSubmitEmailCode: (String) -> Unit,
) {
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var captchaCode by remember { mutableStateOf("") }
    var emailCode by remember { mutableStateOf("") }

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
            text = "Tu contraseña se usa solo para pedir la sesión; no se guarda.",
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

        if (stage == XiaomiAccountStage.EMAIL_CODE) {
            Divider(color = SlateBorder)
            Text(
                text = "Escribe el código que Xiaomi envió al correo de la cuenta.",
                style = AppTypography.bodySmall,
                color = TextPrimary,
            )
            OutlinedTextField(
                value = emailCode,
                onValueChange = { emailCode = it },
                label = { Text("Código del correo", style = AppTypography.bodySmall) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = {
                    onSubmitEmailCode(emailCode)
                    emailCode = ""
                },
                enabled = !busy && emailCode.isNotBlank(),
                shape = AppShapes.button,
                colors = ButtonDefaults.buttonColors(
                    containerColor = PrimaryIndigo,
                    contentColor = Color.White,
                ),
            ) {
                Text("Verificar código", style = AppTypography.bodySmall)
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

private fun openBrowser(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
}
