package com.idupi.app.ui.screens.vehicle

import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.idupi.app.data.vehicle.VehicleProfile
import com.idupi.app.data.vehicle.VehicleSpecCatalog
import com.idupi.app.data.vehicle.VehicleSpecCatalogEntry
import com.idupi.app.data.vehicle.VehicleSpecKey
import com.idupi.app.data.vehicle.VehicleSpecSection
import com.idupi.app.data.vehicle.VehicleSpecSheet
import com.idupi.app.data.vehicle.VehicleSpecSource
import com.idupi.app.ui.theme.AppShapes
import com.idupi.app.ui.theme.AppSpacing
import com.idupi.app.ui.theme.AppTypography
import com.idupi.app.ui.theme.PrimaryIndigo
import com.idupi.app.ui.theme.SlateCard
import com.idupi.app.ui.theme.StatusError
import com.idupi.app.ui.theme.TextPrimary
import com.idupi.app.ui.theme.TextSecondary

/**
 * R10e: the owner's "Ficha técnica" card. With no sheet it offers the catalog
 * and a manual editor; with a sheet it shows the version, the key facts an
 * owner checks most often, every section behind the collapsible pattern used
 * by the IDUCar settings, and the edit/version/remove actions.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VehicleSpecSheetCard(
    vehicle: VehicleProfile,
    onSetSheet: (VehicleSpecSheet?) -> Unit,
) {
    val sheet = vehicle.specs
    var showCatalog by remember { mutableStateOf(false) }
    var showEditor by remember { mutableStateOf(false) }
    var showRemove by remember { mutableStateOf(false) }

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
                "Ficha técnica",
                style = AppTypography.titleMedium,
                color = TextPrimary,
            )
            if (sheet == null || sheet.isEmpty) {
                Text(
                    "Aún no tienes la ficha técnica de este auto.",
                    style = AppTypography.bodySmall,
                    color = TextSecondary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
                ) {
                    Button(
                        onClick = { showCatalog = true },
                        shape = AppShapes.button,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PrimaryIndigo,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                    ) {
                        Text("Cargar del catálogo", style = AppTypography.bodySmall)
                    }
                    OutlinedButton(
                        onClick = { showEditor = true },
                        shape = AppShapes.button,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text("Completar a mano", style = AppTypography.bodySmall)
                    }
                }
            } else {
                SpecSheetBody(sheet)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.xxs),
                ) {
                    TextButton(onClick = { showEditor = true }) {
                        Text("Editar", color = PrimaryIndigo)
                    }
                    TextButton(onClick = { showCatalog = true }) {
                        Text("Cambiar versión", color = PrimaryIndigo)
                    }
                    TextButton(onClick = { showRemove = true }) {
                        Text("Quitar ficha", color = StatusError)
                    }
                }
            }
        }
    }

    if (showCatalog) {
        VehicleSpecCatalogDialog(
            brand = vehicle.brand,
            model = vehicle.model,
            onSelect = { entry ->
                onSetSheet(entry.sheet)
                showCatalog = false
            },
            onDismiss = { showCatalog = false },
        )
    }
    if (showEditor) {
        VehicleSpecEditDialog(
            initial = sheet,
            onSave = { edited ->
                onSetSheet(edited)
                showEditor = false
            },
            onDismiss = { showEditor = false },
        )
    }
    if (showRemove) {
        VehicleSpecRemoveDialog(
            vehicleName = vehicle.displayTitle,
            onConfirm = {
                onSetSheet(null)
                showRemove = false
            },
            onDismiss = { showRemove = false },
        )
    }
}

@Composable
private fun SpecSheetBody(sheet: VehicleSpecSheet) {
    if (sheet.versionLabel.isNotBlank()) {
        Text(
            sheet.versionLabel,
            style = AppTypography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
            color = TextPrimary,
        )
    }
    Text(
        if (sheet.source == VehicleSpecSource.CATALOG) {
            "Datos del catálogo"
        } else {
            "Datos ingresados a mano"
        },
        style = AppTypography.labelSmall,
        color = TextSecondary,
    )
    SpecKeyFacts(sheet)
    val sections = sheet.bySection()
    if (sections.isNotEmpty()) {
        CollapsibleSettingSection(title = "Todos los datos") {
            sections.forEach { (section, rows) ->
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.xxs)) {
                    Text(
                        section.label,
                        style = AppTypography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = PrimaryIndigo,
                    )
                    rows.forEach { (key, value) ->
                        SpecRow(label = key.label, value = value)
                    }
                }
            }
        }
    }
}

/** The five figures an owner checks most often, rendered as compact pills. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpecKeyFacts(sheet: VehicleSpecSheet) {
    val facts = remember(sheet) { keyFacts(sheet) }
    if (facts.isEmpty()) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        facts.forEach { (label, value) ->
            Text(
                text = "$label · $value",
                style = AppTypography.labelSmall.copy(fontWeight = FontWeight.Medium),
                color = TextPrimary,
                modifier = Modifier
                    .clip(AppShapes.pill)
                    .background(PrimaryIndigo.copy(alpha = 0.14f))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}

private fun keyFacts(sheet: VehicleSpecSheet): List<Pair<String, String>> = buildList {
    val motor = listOf(
        sheet.value(VehicleSpecKey.ENGINE_TYPE),
        sheet.value(VehicleSpecKey.DISPLACEMENT),
    ).filter { it.isNotEmpty() }.joinToString(" ")
    if (motor.isNotEmpty()) add("Motor" to motor)
    sheet.value(VehicleSpecKey.MAX_POWER)
        .takeIf { it.isNotEmpty() }?.let { add("Potencia" to it) }
    sheet.value(VehicleSpecKey.TRANSMISSION_TYPE)
        .takeIf { it.isNotEmpty() }?.let { add("Transmisión" to it) }
    sheet.value(VehicleSpecKey.TIRES)
        .takeIf { it.isNotEmpty() }?.let { add("Neumáticos" to it) }
    sheet.value(VehicleSpecKey.FUEL_TANK)
        .takeIf { it.isNotEmpty() }?.let { add("Estanque" to it) }
}

@Composable
private fun SpecRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
    ) {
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

/**
 * R10e: lists every bundled catalog version, the ones matching the vehicle's
 * brand and model first, then the rest. Selecting an entry stores its sheet
 * with the CATALOG source and the "Brand Model Version" label.
 */
@Composable
internal fun VehicleSpecCatalogDialog(
    brand: String,
    model: String,
    onSelect: (VehicleSpecCatalogEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    val matching = remember(brand, model) { VehicleSpecCatalog.matching(brand, model) }
    val ordered = remember(matching) {
        matching + (VehicleSpecCatalog.entries() - matching.toSet())
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SlateCard,
        title = {
            Text(
                "Cargar del catálogo",
                style = AppTypography.titleMedium,
                color = TextPrimary,
            )
        },
        text = {
            if (ordered.isEmpty()) {
                Text(
                    "Todavía no hay fichas de catálogo. Completa la ficha a mano.",
                    style = AppTypography.bodySmall,
                    color = TextSecondary,
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp),
                ) {
                    items(ordered, key = { it.id }) { entry ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(entry) }
                                .padding(vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(AppSpacing.xxs),
                        ) {
                            Text(
                                "${entry.brand} ${entry.model} ${entry.version}",
                                style = AppTypography.bodyLarge,
                                color = TextPrimary,
                            )
                            Text(
                                entry.years,
                                style = AppTypography.labelSmall,
                                color = TextSecondary,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancelar", color = TextSecondary)
            }
        },
    )
}

/**
 * R10e: scrollable editor grouped by section, one field per key prefilled from
 * [initial], plus the free-form version label.
 *
 * Source rule: saving keeps [VehicleSpecSource.CATALOG] only when the sheet
 * came from the catalog and neither the version label nor any value changed;
 * every other save marks the sheet as [VehicleSpecSource.MANUAL].
 */
@Composable
internal fun VehicleSpecEditDialog(
    initial: VehicleSpecSheet?,
    onSave: (VehicleSpecSheet) -> Unit,
    onDismiss: () -> Unit,
) {
    var versionLabel by remember { mutableStateOf(initial?.versionLabel.orEmpty()) }
    val values = remember(initial) {
        mutableStateMapOf<VehicleSpecKey, String>().apply {
            VehicleSpecKey.entries.forEach { key -> put(key, initial?.value(key).orEmpty()) }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SlateCard,
        title = {
            Text(
                "Editar ficha técnica",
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
                    value = versionLabel,
                    onValueChange = { versionLabel = it.take(60) },
                    label = { Text("Versión (ej. Suzuki Celerio 5MT GL)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                VehicleSpecSection.entries.forEach { section ->
                    Text(
                        section.label,
                        style = AppTypography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = PrimaryIndigo,
                    )
                    VehicleSpecKey.entries
                        .filter { it.section == section }
                        .forEach { key ->
                            OutlinedTextField(
                                value = values[key].orEmpty(),
                                onValueChange = { values[key] = it.take(48) },
                                label = { Text(key.label) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val edited = VehicleSpecSheet(
                        versionLabel = versionLabel.trim(),
                        source = resolveSource(initial, versionLabel, values),
                        values = values
                            .mapValues { (_, text) -> text.trim() }
                            .filterValues { it.isNotEmpty() },
                    )
                    onSave(edited)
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

private fun resolveSource(
    initial: VehicleSpecSheet?,
    versionLabel: String,
    values: Map<VehicleSpecKey, String>,
): VehicleSpecSource {
    val original = initial ?: return VehicleSpecSource.MANUAL
    if (original.source != VehicleSpecSource.CATALOG) return VehicleSpecSource.MANUAL
    val untouched = original.versionLabel.trim() == versionLabel.trim() &&
        VehicleSpecKey.entries.all { key ->
            original.value(key) == values[key].orEmpty().trim()
        }
    return if (untouched) VehicleSpecSource.CATALOG else VehicleSpecSource.MANUAL
}

@Composable
private fun VehicleSpecRemoveDialog(
    vehicleName: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SlateCard,
        title = {
            Text(
                "Quitar ficha técnica",
                style = AppTypography.titleMedium,
                color = TextPrimary,
            )
        },
        text = {
            Text(
                "Se quitará la ficha técnica de $vehicleName. Podrás cargarla otra vez " +
                    "desde el catálogo o completarla a mano.",
                style = AppTypography.bodySmall,
                color = TextSecondary,
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("Quitar ficha", color = StatusError)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancelar", color = TextSecondary)
            }
        },
    )
}
