package com.idupi.app.ui.screens.vehicle

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.idupi.app.data.car.CarAssistantCoordinator
import com.idupi.app.data.vehicle.PermitCirculationPolicy
import com.idupi.app.data.vehicle.VehicleDataOrigin
import com.idupi.app.data.vehicle.VehicleDocumentsFormat
import com.idupi.app.data.vehicle.VehicleMaintenancePlan
import com.idupi.app.data.vehicle.VehicleMaintenancePlanItem
import com.idupi.app.data.vehicle.VehicleMaintenancePolicy
import com.idupi.app.data.vehicle.VehicleMarketValue
import com.idupi.app.data.vehicle.VehiclePermitInfo
import com.idupi.app.data.vehicle.VehicleProfile
import com.idupi.app.data.vehicle.VehicleReportApplyPlan
import com.idupi.app.data.vehicle.VehicleReportApplyPolicy
import com.idupi.app.data.vehicle.VehicleReportExtraction
import com.idupi.app.data.vehicle.VehicleResearchKind
import com.idupi.app.data.vehicle.VehicleResearchOutcome
import com.idupi.app.data.vehicle.VehicleResearchPolicy
import com.idupi.app.data.vehicle.VehicleResearchResult
import com.idupi.app.data.vehicle.VehicleSpecSheet
import com.idupi.app.ui.theme.AppShapes
import com.idupi.app.ui.theme.AppSpacing
import com.idupi.app.ui.theme.AppTypography
import com.idupi.app.ui.theme.PrimaryIndigo
import com.idupi.app.ui.theme.SlateCard
import com.idupi.app.ui.theme.StatusError
import com.idupi.app.ui.theme.TextPrimary
import com.idupi.app.ui.theme.TextSecondary
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val SII_URL = "https://www4.sii.cl/vehiculospubui/#/searchtasacion"
private const val AUTOFACT_URL = "https://www.autofact.cl"
private const val ALERTA_VEHICULO_PACKAGE = "cl.dsu.alertavehiculo"
private const val ALERTA_VEHICULO_STORE_URL =
    "https://play.google.com/store/apps/details?id=cl.dsu.alertavehiculo"

private const val PC_UNREACHABLE_MESSAGE =
    "Necesitas tu PC conectado para que el agente busque en internet."
private const val AGENT_INVALID_MESSAGE =
    "El agente no encontró datos confiables. Inténtalo de nuevo."
private const val REPORT_INVALID_MESSAGE =
    "El agente no pudo extraer datos del informe. Inténtalo de nuevo."

/**
 * R10f: the owner's "Documentos y valores" card. It shows and edits the
 * permiso de circulación, asks the PC agent for a referential market range and
 * maintenance plan, and extracts values from a plate report the owner bought
 * and pasted. It never scrapes a site and never touches the SII captcha: the
 * owner solves it in a browser, and paid reports stay on the provider's app.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VehicleDocumentsCard(
    vehicle: VehicleProfile,
    onSetPermit: (VehiclePermitInfo?) -> Unit,
    onSetMarketValue: (VehicleMarketValue?) -> Unit,
    onSetMaintenancePlan: (VehicleMaintenancePlan?) -> Unit,
    onSetSheet: (VehicleSpecSheet?) -> Unit,
    onUpdateOdometer: (Int) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentYear = remember { LocalDate.now().year }
    val todayIso = remember { LocalDate.now().toString() }

    var showPermitDialog by remember { mutableStateOf(false) }
    var showReportDialog by remember { mutableStateOf(false) }
    var researchRunning by remember { mutableStateOf(false) }
    var researchPreview by remember { mutableStateOf<VehicleResearchResult?>(null) }
    var researchMessage by remember { mutableStateOf<String?>(null) }

    Card(
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AppSpacing.md),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
        ) {
            Text(
                "Documentos y valores",
                style = AppTypography.titleMedium,
                color = TextPrimary,
            )

            PermitBlock(
                permit = vehicle.documents.permit,
                currentYear = currentYear,
                onOpenSii = { openUrl(context, SII_URL) },
                onEdit = { showPermitDialog = true },
            )

            MarketBlock(
                marketValue = vehicle.documents.marketValue,
                maintenancePlan = vehicle.documents.maintenancePlan,
                researchRunning = researchRunning,
                message = researchMessage,
                onResearch = {
                    if (!researchRunning) {
                        researchMessage = null
                        scope.launch {
                            researchRunning = true
                            val prompt = VehicleResearchPolicy.buildPrompt(
                                vehicle = vehicle,
                                spec = vehicle.specs,
                                kind = VehicleResearchKind.MARKET_VALUE_AND_PLAN,
                            )
                            val turn = withContext(Dispatchers.IO) {
                                CarAssistantCoordinator.askResearchTurn(
                                    context = context,
                                    prompt = prompt,
                                    budgetMs = VehicleResearchPolicy.BUDGET_MS,
                                )
                            }
                            when (turn.outcome) {
                                VehicleResearchOutcome.OK -> {
                                    val parsed = VehicleResearchPolicy.parse(turn.text, todayIso)
                                    if (parsed == null) {
                                        researchMessage = AGENT_INVALID_MESSAGE
                                    } else {
                                        researchPreview = parsed
                                    }
                                }

                                VehicleResearchOutcome.UNREACHABLE ->
                                    researchMessage = PC_UNREACHABLE_MESSAGE

                                VehicleResearchOutcome.TIMEOUT,
                                VehicleResearchOutcome.INVALID,
                                -> researchMessage = AGENT_INVALID_MESSAGE
                            }
                            researchRunning = false
                        }
                    }
                },
            )

            ReportBlock(
                onOpenAutofact = { openUrl(context, AUTOFACT_URL) },
                onOpenAlertaVehiculo = { openAlertaVehiculo(context) },
                onPasteReport = { showReportDialog = true },
            )
        }
    }

    if (showPermitDialog) {
        VehiclePermitDialog(
            initial = vehicle.documents.permit,
            currentYear = currentYear,
            onSave = { permit ->
                onSetPermit(permit)
                showPermitDialog = false
            },
            onDismiss = { showPermitDialog = false },
        )
    }

    if (showReportDialog) {
        VehicleReportDialog(
            vehicle = vehicle,
            currentYear = currentYear,
            onApply = { plan ->
                plan.permit?.let(onSetPermit)
                plan.odometerKm?.let(onUpdateOdometer)
                plan.specSheet?.let(onSetSheet)
                showReportDialog = false
            },
            onDismiss = { showReportDialog = false },
        )
    }

    researchPreview?.let { preview ->
        VehicleResearchPreviewDialog(
            result = preview,
            onSave = {
                preview.marketValue?.let(onSetMarketValue)
                preview.maintenancePlan?.let(onSetMaintenancePlan)
                researchPreview = null
            },
            onDismiss = { researchPreview = null },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PermitBlock(
    permit: VehiclePermitInfo?,
    currentYear: Int,
    onOpenSii: () -> Unit,
    onEdit: () -> Unit,
) {
    Text(
        "Permiso de circulación",
        style = AppTypography.labelSmall.copy(fontWeight = FontWeight.Bold),
        color = PrimaryIndigo,
    )
    if (permit == null) {
        Text(
            "Aún no tienes el permiso de circulación de este auto.",
            style = AppTypography.bodySmall,
            color = TextSecondary,
        )
    } else {
        DocumentRow("Año", permit.year.toString())
        DocumentRow("Tasación fiscal", VehicleDocumentsFormat.clp(permit.tasacionFiscalClp))
        DocumentRow("Permiso", VehicleDocumentsFormat.clp(permit.permisoClp))
        if (permit.permisoComputed) {
            PermitCirculationPolicy.utmJanuary(permit.year)?.let { utm ->
                Text(
                    "Calculado con la UTM de enero ${permit.year}: " +
                        VehicleDocumentsFormat.clp(utm),
                    style = AppTypography.labelSmall,
                    color = TextSecondary,
                )
            }
        }
        if (permit.siiCode.isNotBlank()) {
            DocumentRow("Código SII", permit.siiCode)
        }
        if (permit.year < currentYear) {
            Text(
                "Actualiza la tasación $currentYear",
                style = AppTypography.labelSmall.copy(fontWeight = FontWeight.Medium),
                color = PrimaryIndigo,
            )
        }
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
    ) {
        OutlinedButton(
            onClick = onOpenSii,
            shape = AppShapes.button,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text("Consultar en el SII", style = AppTypography.bodySmall)
        }
        OutlinedButton(
            onClick = onEdit,
            shape = AppShapes.button,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text("Ingresar valores", style = AppTypography.bodySmall)
        }
    }
    Text(
        "El SII pide un código de verificación; lo ingresas tú.",
        style = AppTypography.labelSmall,
        color = TextSecondary,
    )
}

@Composable
private fun MarketBlock(
    marketValue: VehicleMarketValue?,
    maintenancePlan: VehicleMaintenancePlan?,
    researchRunning: Boolean,
    message: String?,
    onResearch: () -> Unit,
) {
    Text(
        "Valor comercial y pauta de mantención",
        style = AppTypography.labelSmall.copy(fontWeight = FontWeight.Bold),
        color = PrimaryIndigo,
    )
    if (marketValue == null && maintenancePlan == null) {
        Text(
            "Aún no tienes valores comerciales ni pauta de mantención.",
            style = AppTypography.bodySmall,
            color = TextSecondary,
        )
    }
    marketValue?.let { value ->
        VehicleDocumentsFormat.range(value.minClp, value.maxClp)?.let { range ->
            Text(
                range,
                style = AppTypography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                color = TextPrimary,
            )
        }
        if (value.notes.isNotBlank()) {
            Text(value.notes, style = AppTypography.bodySmall, color = TextSecondary)
        }
        if (value.asOfIso.isNotBlank()) {
            Text(
                "Datos al ${value.asOfIso}",
                style = AppTypography.labelSmall,
                color = TextSecondary,
            )
        }
        SourceLinks(value.sources)
        Text(originLabel(value.origin), style = AppTypography.labelSmall, color = TextSecondary)
    }
    maintenancePlan?.let { plan ->
        Text(
            "Pauta de mantención",
            style = AppTypography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = TextPrimary,
        )
        plan.items.forEach { item ->
            Text(
                "• ${planItemText(item)}",
                style = AppTypography.bodySmall,
                color = TextPrimary,
            )
        }
        if (plan.notes.isNotBlank()) {
            Text(plan.notes, style = AppTypography.bodySmall, color = TextSecondary)
        }
        if (plan.asOfIso.isNotBlank()) {
            Text(
                "Datos al ${plan.asOfIso}",
                style = AppTypography.labelSmall,
                color = TextSecondary,
            )
        }
        SourceLinks(plan.sources)
        Text(originLabel(plan.origin), style = AppTypography.labelSmall, color = TextSecondary)
    }
    Text(
        "Valores referenciales encontrados en internet; verifica las fuentes.",
        style = AppTypography.labelSmall,
        color = TextSecondary,
    )
    if (message != null) {
        Text(message, style = AppTypography.labelSmall, color = StatusError)
    }
    Button(
        onClick = onResearch,
        enabled = !researchRunning,
        shape = AppShapes.button,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = PrimaryIndigo,
            contentColor = MaterialTheme.colorScheme.onPrimary,
        ),
    ) {
        Text(
            if (researchRunning) "Buscando…" else "Buscar con el agente",
            style = AppTypography.bodySmall,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReportBlock(
    onOpenAutofact: () -> Unit,
    onOpenAlertaVehiculo: () -> Unit,
    onPasteReport: () -> Unit,
) {
    Text(
        "Informe por patente (pago por tu cuenta)",
        style = AppTypography.labelSmall.copy(fontWeight = FontWeight.Bold),
        color = PrimaryIndigo,
    )
    Text(
        "Si quieres el historial completo de tu auto, compra el informe directamente " +
            "al proveedor. IDUPI no cobra ni guarda tus datos de pago.",
        style = AppTypography.bodySmall,
        color = TextSecondary,
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
    ) {
        OutlinedButton(
            onClick = onOpenAutofact,
            shape = AppShapes.button,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text("Abrir Autofact", style = AppTypography.bodySmall)
        }
        OutlinedButton(
            onClick = onOpenAlertaVehiculo,
            shape = AppShapes.button,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text("Abrir Alerta Vehículo", style = AppTypography.bodySmall)
        }
        OutlinedButton(
            onClick = onPasteReport,
            shape = AppShapes.button,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text("Pegar informe", style = AppTypography.bodySmall)
        }
    }
}

@Composable
private fun SourceLinks(sources: List<String>) {
    val context = LocalContext.current
    if (sources.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.xxs)) {
        sources.forEach { url ->
            Text(
                url,
                style = AppTypography.labelSmall,
                color = PrimaryIndigo,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { openUrl(context, url) },
            )
        }
    }
}

@Composable
private fun DocumentRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(
            text = label,
            style = AppTypography.bodySmall,
            color = TextSecondary,
            modifier = Modifier.weight(0.9f),
        )
        Text(
            text = value,
            style = AppTypography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
            color = TextPrimary,
            modifier = Modifier.weight(1.6f),
        )
    }
}

private fun originLabel(origin: VehicleDataOrigin): String = when (origin) {
    VehicleDataOrigin.MANUAL -> "Ingresado a mano"
    VehicleDataOrigin.AGENT -> "Buscado por el agente"
    VehicleDataOrigin.REPORT -> "Extraído de un informe"
}

private fun planItemText(item: VehicleMaintenancePlanItem): String {
    val head = listOfNotNull(
        item.km?.takeIf { it > 0 }?.let { "${VehicleMaintenancePolicy.formatKm(it)} km" },
        item.months?.takeIf { it > 0 }?.let { "$it ${if (it == 1) "mes" else "meses"}" },
    ).joinToString(" / ")
    return when {
        head.isEmpty() -> item.items
        item.items.isBlank() -> head
        else -> "$head: ${item.items}"
    }
}

@Composable
private fun VehiclePermitDialog(
    initial: VehiclePermitInfo?,
    currentYear: Int,
    onSave: (VehiclePermitInfo) -> Unit,
    onDismiss: () -> Unit,
) {
    var yearText by remember { mutableStateOf((initial?.year ?: currentYear).toString()) }
    var tasacionText by remember { mutableStateOf(initial?.tasacionFiscalClp?.toString().orEmpty()) }
    var permisoText by remember {
        mutableStateOf(
            initial?.permisoClp
                ?.takeUnless { initial.permisoComputed }
                ?.toString()
                .orEmpty(),
        )
    }
    var siiCode by remember { mutableStateOf(initial?.siiCode.orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SlateCard,
        title = {
            Text(
                "Permiso de circulación",
                style = AppTypography.titleMedium,
                color = TextPrimary,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
            ) {
                OutlinedTextField(
                    value = yearText,
                    onValueChange = { yearText = it.digitsOnly().take(4) },
                    label = { Text("Año") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = tasacionText,
                    onValueChange = { tasacionText = it.digitsOnly().take(12) },
                    label = { Text("Tasación fiscal (CLP)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = permisoText,
                    onValueChange = { permisoText = it.digitsOnly().take(12) },
                    label = { Text("Permiso pagado (opcional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = siiCode,
                    onValueChange = { siiCode = it.take(24) },
                    label = { Text("Código SII (opcional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "Si dejas el permiso en blanco, lo calculo con la UTM de enero del año.",
                    style = AppTypography.labelSmall,
                    color = TextSecondary,
                )
                error?.let {
                    Text(it, style = AppTypography.bodySmall, color = StatusError)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val result = validatePermit(
                        yearText = yearText,
                        tasacionText = tasacionText,
                        permisoText = permisoText,
                        siiCode = siiCode,
                        nowMillis = System.currentTimeMillis(),
                    )
                    val permit = result.permit
                    if (permit == null) {
                        error = result.error
                    } else {
                        onSave(permit)
                    }
                },
            ) {
                Text("Guardar", color = PrimaryIndigo)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancelar", color = TextSecondary)
            }
        },
    )
}

private data class PermitValidation(
    val permit: VehiclePermitInfo? = null,
    val error: String? = null,
)

private fun validatePermit(
    yearText: String,
    tasacionText: String,
    permisoText: String,
    siiCode: String,
    nowMillis: Long,
): PermitValidation {
    val year = yearText.toIntOrNull()
    if (year == null || year !in 1900..2100) {
        return PermitValidation(error = "Escribe un año válido.")
    }
    val tasacion = tasacionText.toLongOrNull()
    if (tasacion == null || tasacion <= 0L) {
        return PermitValidation(error = "Escribe la tasación fiscal.")
    }
    val typedPermiso = permisoText.toLongOrNull()
    val utmJanuary = PermitCirculationPolicy.utmJanuary(year)
    val permiso = when {
        typedPermiso != null && typedPermiso > 0L -> typedPermiso
        utmJanuary == null ->
            return PermitValidation(
                error = "No tengo la UTM de enero de $year. Escribe el permiso que pagaste.",
            )

        else -> PermitCirculationPolicy.compute(
            tasacionClp = tasacion,
            utmClp = utmJanuary,
        )
    }
    return PermitValidation(
        permit = VehiclePermitInfo(
            year = year,
            tasacionFiscalClp = tasacion,
            permisoClp = permiso,
            permisoComputed = typedPermiso == null || typedPermiso <= 0L,
            siiCode = siiCode.trim(),
            updatedAtMillis = nowMillis,
        ),
    )
}

@Composable
private fun VehicleResearchPreviewDialog(
    result: VehicleResearchResult,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SlateCard,
        title = {
            Text("Datos encontrados", style = AppTypography.titleMedium, color = TextPrimary)
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
            ) {
                result.marketValue?.let { value ->
                    Text(
                        "Valor comercial",
                        style = AppTypography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = PrimaryIndigo,
                    )
                    VehicleDocumentsFormat.range(value.minClp, value.maxClp)?.let { range ->
                        Text(
                            range,
                            style = AppTypography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = TextPrimary,
                        )
                    }
                    if (value.notes.isNotBlank()) {
                        Text(value.notes, style = AppTypography.bodySmall, color = TextSecondary)
                    }
                    SourceLinks(value.sources)
                }
                result.maintenancePlan?.let { plan ->
                    Text(
                        "Pauta de mantención",
                        style = AppTypography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = PrimaryIndigo,
                    )
                    plan.items.forEach { item ->
                        Text(
                            "• ${planItemText(item)}",
                            style = AppTypography.bodySmall,
                            color = TextPrimary,
                        )
                    }
                }
                Text(
                    "Valores referenciales encontrados en internet; verifica las fuentes.",
                    style = AppTypography.labelSmall,
                    color = TextSecondary,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onSave) {
                Text("Guardar", color = PrimaryIndigo)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Descartar", color = TextSecondary)
            }
        },
    )
}

@Composable
private fun VehicleReportDialog(
    vehicle: VehicleProfile,
    currentYear: Int,
    onApply: (VehicleReportApplyPlan) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var reportText by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var extraction by remember { mutableStateOf<VehicleReportExtraction?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var applyPermit by remember { mutableStateOf(false) }
    var applyOdometer by remember { mutableStateOf(false) }
    var applySpec by remember { mutableStateOf(false) }
    var replaceSpec by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SlateCard,
        title = {
            Text("Pegar informe", style = AppTypography.titleMedium, color = TextPrimary)
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
            ) {
                OutlinedTextField(
                    value = reportText,
                    onValueChange = { reportText = it.take(VehicleResearchPolicy.MAX_REPORT_CHARS) },
                    label = { Text("Texto del informe") },
                    minLines = 4,
                    maxLines = 8,
                    enabled = !running && extraction == null,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "El texto solo va a tu agente en el PC; no se guarda en el teléfono.",
                    style = AppTypography.labelSmall,
                    color = TextSecondary,
                )
                if (running) {
                    Text(
                        "El agente está leyendo el informe…",
                        style = AppTypography.bodySmall,
                        color = TextSecondary,
                    )
                }
                message?.let {
                    Text(it, style = AppTypography.bodySmall, color = StatusError)
                }
                extraction?.let { parsed ->
                    ReportPreview(
                        extraction = parsed,
                        vehicle = vehicle,
                        applyPermit = applyPermit,
                        applyOdometer = applyOdometer,
                        applySpec = applySpec,
                        replaceSpec = replaceSpec,
                        onApplyPermitChange = { applyPermit = it },
                        onApplyOdometerChange = { applyOdometer = it },
                        onApplySpecChange = { applySpec = it },
                        onReplaceSpecChange = { replaceSpec = it },
                    )
                }
            }
        },
        confirmButton = {
            if (extraction == null) {
                TextButton(
                    onClick = {
                        if (!running) {
                            if (reportText.isBlank()) {
                                message = "Pega el texto del informe."
                            } else {
                                message = null
                                scope.launch {
                                    running = true
                                    val turn = withContext(Dispatchers.IO) {
                                        CarAssistantCoordinator.askResearchTurn(
                                            context = context,
                                            prompt = VehicleResearchPolicy.buildReportPrompt(reportText),
                                            budgetMs = VehicleResearchPolicy.BUDGET_MS,
                                        )
                                    }
                                    val parsed = if (turn.outcome == VehicleResearchOutcome.OK) {
                                        VehicleResearchPolicy.parseReport(turn.text)
                                    } else {
                                        null
                                    }
                                    if (parsed == null) {
                                        message = when (turn.outcome) {
                                            VehicleResearchOutcome.UNREACHABLE ->
                                                PC_UNREACHABLE_MESSAGE

                                            else -> REPORT_INVALID_MESSAGE
                                        }
                                    } else {
                                        extraction = parsed
                                        applyPermit = VehicleReportApplyPolicy
                                            .permitApplies(parsed, vehicle)
                                        applyOdometer = VehicleReportApplyPolicy
                                            .odometerApplies(parsed, vehicle)
                                        applySpec = parsed.spec.isNotEmpty()
                                    }
                                    running = false
                                }
                            }
                        }
                    },
                ) {
                    Text(
                        if (running) "Extrayendo…" else "Extraer con el agente",
                        color = if (running) TextSecondary else PrimaryIndigo,
                    )
                }
            } else {
                TextButton(
                    onClick = {
                        extraction?.let { parsed ->
                            onApply(
                                VehicleReportApplyPolicy.build(
                                    vehicle = vehicle,
                                    extraction = parsed,
                                    applyPermit = applyPermit,
                                    applyOdometer = applyOdometer,
                                    applySpec = applySpec,
                                    replaceSpecValues = replaceSpec,
                                    nowMillis = System.currentTimeMillis(),
                                    currentYear = currentYear,
                                ),
                            )
                        }
                    },
                ) {
                    Text("Aplicar", color = PrimaryIndigo)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(if (extraction == null) "Cancelar" else "Volver", color = TextSecondary)
            }
        },
    )
}

@Composable
private fun ReportPreview(
    extraction: VehicleReportExtraction,
    vehicle: VehicleProfile,
    applyPermit: Boolean,
    applyOdometer: Boolean,
    applySpec: Boolean,
    replaceSpec: Boolean,
    onApplyPermitChange: (Boolean) -> Unit,
    onApplyOdometerChange: (Boolean) -> Unit,
    onApplySpecChange: (Boolean) -> Unit,
    onReplaceSpecChange: (Boolean) -> Unit,
) {
    val permitAvailable = VehicleReportApplyPolicy.permitApplies(extraction, vehicle)
    val odometerAvailable = VehicleReportApplyPolicy.odometerApplies(extraction, vehicle)
    val specAvailable = extraction.spec.isNotEmpty()

    Text(
        "Datos encontrados",
        style = AppTypography.labelSmall.copy(fontWeight = FontWeight.Bold),
        color = PrimaryIndigo,
    )
    if (!permitAvailable && !odometerAvailable && !specAvailable &&
        extraction.revisionTecnica.isBlank()
    ) {
        Text(
            "El informe no trajo datos que IDUPI pueda aplicar.",
            style = AppTypography.bodySmall,
            color = TextSecondary,
        )
    }
    if (permitAvailable) {
        CheckRow(
            label = "Permiso de circulación (tasación y permiso)",
            checked = applyPermit,
            onCheckedChange = onApplyPermitChange,
        )
        extraction.tasacionFiscalClp?.let {
            PreviewRow("Tasación fiscal", VehicleDocumentsFormat.clp(it))
        }
        extraction.permisoClp?.let {
            PreviewRow("Permiso", VehicleDocumentsFormat.clp(it))
        }
        extraction.year?.let { PreviewRow("Año", it.toString()) }
    }
    if (extraction.revisionTecnica.isNotBlank()) {
        PreviewRow("Revisión técnica", extraction.revisionTecnica)
    }
    if (odometerAvailable) {
        CheckRow(
            label = "Odómetro: ${VehicleMaintenancePolicy.formatKm(requireNotNull(extraction.odometerKm))} km",
            checked = applyOdometer,
            onCheckedChange = onApplyOdometerChange,
        )
    }
    if (specAvailable) {
        CheckRow(
            label = "Ficha técnica (${extraction.spec.size} datos)",
            checked = applySpec,
            onCheckedChange = onApplySpecChange,
        )
        extraction.spec.forEach { (key, value) ->
            PreviewRow("• ${key.label}", value)
        }
        if (applySpec) {
            CheckRow(
                label = "Reemplazar los datos que ya existen",
                checked = replaceSpec,
                onCheckedChange = onReplaceSpecChange,
            )
        }
    }
}

@Composable
private fun CheckRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        Text(label, style = AppTypography.bodySmall, color = TextPrimary)
    }
}

@Composable
private fun PreviewRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(
            text = label,
            style = AppTypography.bodySmall,
            color = TextSecondary,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = AppTypography.bodySmall.copy(fontWeight = FontWeight.Medium),
            color = TextPrimary,
            modifier = Modifier.weight(1.4f),
        )
    }
}

private fun String.digitsOnly(): String = filter { it.isDigit() }

private fun openUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
}

/**
 * Opens the paid report app the owner bought. Android 11+ needs the
 * `<queries>` entry declared in the manifest for this package lookup to work;
 * when the app is missing the Play Store page opens instead.
 */
private fun openAlertaVehiculo(context: Context) {
    val launch = context.packageManager.getLaunchIntentForPackage(ALERTA_VEHICULO_PACKAGE)
    if (launch == null) {
        openUrl(context, ALERTA_VEHICULO_STORE_URL)
        return
    }
    runCatching {
        context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure {
        openUrl(context, ALERTA_VEHICULO_STORE_URL)
    }
}
