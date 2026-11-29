package com.idupi.app.ui.screens

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.idupi.app.data.health.HealthConnectPermissions
import com.idupi.app.data.health.scale.ScaleFrameLog
import com.idupi.app.data.health.scale.ScaleFrameRecord
import com.idupi.app.data.health.scale.ScaleHealth
import com.idupi.app.data.health.scale.ScalePermissions
import com.idupi.app.data.health.scale.XiaomiScaleScanner
import com.idupi.app.ui.theme.AppShapes
import com.idupi.app.ui.theme.AppSpacing
import com.idupi.app.ui.theme.AppTypography
import com.idupi.app.ui.theme.PrimaryIndigo
import com.idupi.app.ui.theme.SlateBg
import com.idupi.app.ui.theme.SlateBorder
import com.idupi.app.ui.theme.SlateCard
import com.idupi.app.ui.theme.TextPrimary
import com.idupi.app.ui.theme.TextSecondary
import com.idupi.app.viewmodel.XiaomiScaleViewModel
import java.util.Locale

/**
 * "Pesa Xiaomi" (T3): one passive listen flow for every supported family
 * (Mi Smart Scale, Body Composition, S200, S400/S400 Pro) with a redacted
 * capture sheet, the per-MAC imported keys and a confirm-then-save weight.
 *
 * The card never shows a full MAC and never shows a key.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun XiaomiScaleCard(viewModel: XiaomiScaleViewModel) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    // The bindkey is a secret: remember (never saveable) and clear after save.
    var bindkeyInput by remember { mutableStateOf("") }
    var framesOpen by rememberSaveable { mutableStateOf(false) }

    val bluetoothPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (ScalePermissions.granted(context)) {
            viewModel.startScan()
        } else {
            viewModel.onBluetoothPermissionDenied()
        }
    }
    val healthPermission = rememberLauncherForActivityResult(
        HealthConnectPermissions.requestContract()
    ) { granted ->
        if (ScaleHealth.WEIGHT_WRITE_PERMISSION in granted) {
            viewModel.saveMeasurement()
        } else {
            viewModel.onWeightPermissionDenied()
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AppSpacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
        ) {
            Text("Pesa Xiaomi", style = AppTypography.titleMedium, color = TextPrimary)
            Text(
                text = "Escucha los anuncios de tu pesa Xiaomi mientras te pesas. " +
                    "IDUPI no se conecta a ella: solo lee lo que transmite.",
                style = AppTypography.bodySmall,
                color = TextSecondary,
            )

            if (state.hasDefaultKey) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
                ) {
                    Text(
                        text = "Bindkey guardado",
                        style = AppTypography.bodySmall,
                        color = TextPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = viewModel::clearBindkey) {
                        Text("Quitar", style = AppTypography.labelSmall, color = PrimaryIndigo)
                    }
                }
            } else {
                OutlinedTextField(
                    value = bindkeyInput,
                    onValueChange = { bindkeyInput = it },
                    label = {
                        Text("Bindkey (32 hex, opcional)", style = AppTypography.bodySmall)
                    },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        focusedBorderColor = PrimaryIndigo,
                        unfocusedBorderColor = SlateBorder,
                        focusedContainerColor = SlateBg,
                        unfocusedContainerColor = SlateBg,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(
                    onClick = {
                        viewModel.saveBindkey(bindkeyInput)
                        bindkeyInput = ""
                    },
                    contentPadding = PaddingValues(horizontal = AppSpacing.xs),
                ) {
                    Text(
                        text = "Guardar bindkey",
                        style = AppTypography.labelSmall,
                        color = PrimaryIndigo,
                    )
                }
            }
            if (state.macKeys > 0) {
                Text(
                    text = "Claves importadas por MAC: ${state.macKeys}. Se usan antes que " +
                        "el bindkey guardado.",
                    style = AppTypography.labelSmall,
                    color = TextSecondary,
                )
            }
            state.bindkeyMessage?.let { message ->
                Text(message, style = AppTypography.labelSmall, color = TextSecondary)
            }

            state.detectedModel?.let { model ->
                Text(
                    text = "Modelo detectado: $model",
                    style = AppTypography.bodySmall,
                    color = PrimaryIndigo,
                )
            }
            state.detectedNote?.let { note ->
                Text(note, style = AppTypography.labelSmall, color = TextSecondary)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
            ) {
                Button(
                    onClick = {
                        when {
                            state.isScanning -> viewModel.stopScan()
                            ScalePermissions.granted(context) -> viewModel.startScan()
                            else -> bluetoothPermission.launch(
                                ScalePermissions.required().toTypedArray()
                            )
                        }
                    },
                    shape = AppShapes.button,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PrimaryIndigo,
                        contentColor = Color.White,
                    ),
                ) {
                    Text(
                        text = if (state.isScanning) "Detener" else "Escuchar la pesa",
                        style = AppTypography.bodySmall,
                    )
                }
                if (state.frames.isNotEmpty()) {
                    TextButton(onClick = { framesOpen = true }) {
                        Text(
                            text = "Ver capturas (${state.frames.size})",
                            style = AppTypography.labelSmall,
                            color = PrimaryIndigo,
                        )
                    }
                }
            }

            if (state.isScanning) {
                Text(
                    text = "Escuchando… ${state.secondsLeft} s",
                    style = AppTypography.bodySmall,
                    color = TextSecondary,
                )
                LinearProgressIndicator(
                    progress = {
                        state.secondsLeft.toFloat() /
                            (XiaomiScaleScanner.DURATION_MS / 1000f)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    color = PrimaryIndigo,
                    trackColor = SlateBorder,
                )
            }

            state.measurement?.let { measurement ->
                Text(
                    text = "Peso detectado: ${formatScaleWeight(measurement.weightKg)} kg",
                    style = AppTypography.metricHeadline,
                    color = TextPrimary,
                )
                measurement.unitNote?.let { unit ->
                    Text(
                        text = "La pesa lo mostró en libras: $unit",
                        style = AppTypography.bodySmall,
                        color = TextSecondary,
                    )
                }
                Text(
                    text = buildString {
                        append(measurement.family.displayName)
                        measurement.profile?.let { append(" · perfil $it") }
                        append(" · confirma contra la pantalla de la pesa")
                    },
                    style = AppTypography.bodySmall,
                    color = TextSecondary,
                )
                measurement.impedanceOhms?.let { ohms ->
                    Text(
                        text = "Impedancia: ${formatOhms(ohms)} Ω" + if (
                            ScaleHealth.IMPEDANCE_RECORD_SUPPORTED
                        ) {
                            ""
                        } else {
                            " · solo en esta tarjeta (Health Connect no la guarda)"
                        },
                        style = AppTypography.bodySmall,
                        color = TextSecondary,
                    )
                }
                measurement.heartRateBpm?.let { bpm ->
                    Text(
                        text = "Pulso: $bpm lpm",
                        style = AppTypography.bodySmall,
                        color = TextSecondary,
                    )
                }
                Text(
                    text = "Grasa corporal: próximamente",
                    style = AppTypography.labelSmall,
                    color = TextSecondary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
                ) {
                    Button(
                        onClick = {
                            healthPermission.launch(viewModel.requiredHealthPermissions())
                        },
                        enabled = state.healthConnectAvailable && !state.isSaving,
                        shape = AppShapes.button,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PrimaryIndigo,
                            contentColor = Color.White,
                        ),
                    ) {
                        Text(
                            text = if (state.isSaving) "Guardando…" else "Guardar en Salud",
                            style = AppTypography.bodySmall,
                        )
                    }
                    OutlinedButton(
                        onClick = viewModel::discardMeasurement,
                        shape = AppShapes.button,
                    ) {
                        Text(
                            text = "No coincide",
                            style = AppTypography.bodySmall,
                            color = TextPrimary,
                        )
                    }
                }
                if (!state.healthConnectAvailable) {
                    Text(
                        text = "Health Connect no está disponible en este teléfono.",
                        style = AppTypography.labelSmall,
                        color = TextSecondary,
                    )
                }
            }

            state.message?.let { message ->
                Text(message, style = AppTypography.bodySmall, color = TextSecondary)
            }
        }
    }

    if (framesOpen) {
        ScaleFramesSheet(
            frames = state.frames,
            onCopy = {
                clipboard.setText(AnnotatedString(ScaleFrameLog.copyText(state.frames)))
                Toast.makeText(context, "Capturas copiadas", Toast.LENGTH_SHORT).show()
            },
            onDismiss = { framesOpen = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScaleFramesSheet(
    frames: List<ScaleFrameRecord>,
    onCopy: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = SlateCard,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.85f)
                .padding(AppSpacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.xs),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Anuncios capturados",
                        style = AppTypography.titleMedium,
                        color = TextPrimary,
                    )
                    Text(
                        text = "El MAC se muestra solo en sus dos últimos bytes.",
                        style = AppTypography.labelSmall,
                        color = TextSecondary,
                    )
                }
                TextButton(onClick = onCopy) {
                    Text("Copiar", style = AppTypography.labelSmall, color = PrimaryIndigo)
                }
            }
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.xs),
            ) {
                itemsIndexed(frames) { index, frame ->
                    ScaleFrameRow(index = index, frame = frame)
                }
            }
        }
    }
}

@Composable
private fun ScaleFrameRow(index: Int, frame: ScaleFrameRecord) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "#${index + 1} · ${frame.source} · " +
                (if (frame.source == "FE95") {
                    "0x${"%04X".format(frame.productId)} · " +
                        "fc 0x${"%04X".format(frame.frameControl)} · c=${frame.counter} · "
                } else {
                    ""
                }) +
                "${frame.length} B",
            style = AppTypography.labelSmall,
            color = TextPrimary,
        )
        Text(
            text = (if (frame.encrypted) "cifrado" else "claro") +
                " · obj ${frame.objectId?.let { "0x%04X".format(it) } ?: "—"}" +
                " · MAC …:${frame.macSuffix ?: "—"}",
            style = AppTypography.labelSmall,
            color = TextSecondary,
        )
        Text(
            text = frame.rawHex,
            style = AppTypography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = TextSecondary,
        )
    }
}

private fun formatScaleWeight(weightKg: Double): String =
    String.format(Locale.getDefault(), "%.2f", weightKg)

private fun formatOhms(ohms: Double): String =
    String.format(Locale.getDefault(), "%.1f", ohms)
