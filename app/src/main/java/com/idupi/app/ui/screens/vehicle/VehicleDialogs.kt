package com.idupi.app.ui.screens.vehicle

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.idupi.app.data.vehicle.CarQuickApp
import com.idupi.app.data.vehicle.MaintenanceCategory
import com.idupi.app.data.vehicle.VehicleMaintenancePolicy
import com.idupi.app.data.vehicle.VehicleProfile
import com.idupi.app.ui.theme.AppSpacing
import com.idupi.app.ui.theme.AppTypography
import com.idupi.app.ui.theme.PrimaryIndigo
import com.idupi.app.ui.theme.SlateCard
import com.idupi.app.ui.theme.TextPrimary
import com.idupi.app.ui.theme.TextSecondary

@Composable
internal fun VehicleEditorDialog(
    initial: VehicleProfile?,
    bondedBluetoothNames: List<String>,
    onDismiss: () -> Unit,
    onSave: (
        name: String,
        brand: String,
        model: String,
        year: Int?,
        plate: String,
        odometerKm: Int,
        headUnitCode: String,
        bluetoothName: String,
    ) -> Unit,
) {
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var brand by remember { mutableStateOf(initial?.brand.orEmpty()) }
    var model by remember { mutableStateOf(initial?.model.orEmpty()) }
    var yearText by remember { mutableStateOf(initial?.year?.toString().orEmpty()) }
    var plate by remember { mutableStateOf(initial?.plate.orEmpty()) }
    var kmText by remember { mutableStateOf(initial?.odometerKm?.takeIf { it > 0 }?.toString().orEmpty()) }
    var headUnit by remember { mutableStateOf(initial?.headUnitCode.orEmpty()) }
    var btName by remember { mutableStateOf(initial?.bluetoothName.orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SlateCard,
        title = {
            Text(
                if (initial == null) "Añadir vehículo" else "Editar vehículo",
                style = AppTypography.appBarTitle,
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
                    value = name,
                    onValueChange = { name = it.take(40) },
                    label = { Text("Nombre (ej. Mi Suzuki)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
                    OutlinedTextField(
                        value = brand,
                        onValueChange = { brand = it.take(30) },
                        label = { Text("Marca") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = model,
                        onValueChange = { model = it.take(30) },
                        label = { Text("Modelo") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
                    OutlinedTextField(
                        value = yearText,
                        onValueChange = { yearText = it.filter(Char::isDigit).take(4) },
                        label = { Text("Año") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = plate,
                        onValueChange = { plate = it.take(12).uppercase() },
                        label = { Text("Patente") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
                    OutlinedTextField(
                        value = kmText,
                        onValueChange = { kmText = it.filter(Char::isDigit).take(7) },
                        label = { Text("Kilometraje actual") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = headUnit,
                        onValueChange = { headUnit = it.take(24) },
                        label = { Text("Radio (ej. 77S2)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                OutlinedTextField(
                    value = btName,
                    onValueChange = { btName = it.take(48) },
                    label = { Text("Bluetooth del auto (opcional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (bondedBluetoothNames.isNotEmpty()) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(bondedBluetoothNames) { deviceName ->
                            FilterChip(
                                selected = btName.equals(deviceName, ignoreCase = true),
                                onClick = { btName = deviceName },
                                label = { Text(deviceName, style = AppTypography.labelSmall) },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val safeName = name.trim().ifBlank {
                        listOf(brand, model).filter { it.isNotBlank() }.joinToString(" ").ifBlank { "Mi vehículo" }
                    }
                    onSave(
                        safeName,
                        brand.trim(),
                        model.trim(),
                        yearText.toIntOrNull(),
                        plate.trim(),
                        kmText.toIntOrNull() ?: 0,
                        headUnit.trim(),
                        btName.trim(),
                    )
                },
                enabled = name.isNotBlank() || brand.isNotBlank() || model.isNotBlank(),
            ) {
                Text("Guardar", color = PrimaryIndigo)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar", color = TextSecondary) }
        },
    )
}

@Composable
internal fun OdometerDialog(
    currentKm: Int,
    vehicleName: String,
    onDismiss: () -> Unit,
    onSave: (Int) -> Unit,
) {
    var kmText by remember { mutableStateOf(if (currentKm > 0) currentKm.toString() else "") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SlateCard,
        title = { Text("Kilometraje · $vehicleName", style = AppTypography.appBarTitle, color = TextPrimary) },
        text = {
            OutlinedTextField(
                value = kmText,
                onValueChange = { kmText = it.filter(Char::isDigit).take(7) },
                label = { Text("Kilómetros actuales") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                onClick = { kmText.toIntOrNull()?.let(onSave) },
                enabled = kmText.toIntOrNull() != null,
            ) {
                Text("Actualizar", color = PrimaryIndigo)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar", color = TextSecondary) }
        },
    )
}

@Composable
internal fun AddMaintenanceDialog(
    defaultOdometerKm: Int,
    todayIso: String,
    onDismiss: () -> Unit,
    onSave: (
        category: MaintenanceCategory,
        title: String,
        dateIso: String,
        odometerKm: Int?,
        costText: String,
        notes: String,
        nextDueKm: Int?,
        nextDueDateIso: String,
    ) -> Unit,
) {
    var category by remember { mutableStateOf(MaintenanceCategory.OIL_CHANGE) }
    var title by remember { mutableStateOf(MaintenanceCategory.OIL_CHANGE.label) }
    var dateIso by remember { mutableStateOf(todayIso) }
    var kmText by remember { mutableStateOf(defaultOdometerKm.takeIf { it > 0 }?.toString().orEmpty()) }
    var costText by remember { mutableStateOf("") }
    var nextKmText by remember { mutableStateOf("") }
    var nextDateIso by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SlateCard,
        title = { Text("Registrar mantención", style = AppTypography.appBarTitle, color = TextPrimary) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
            ) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(MaintenanceCategory.entries) { item ->
                        FilterChip(
                            selected = category == item,
                            onClick = {
                                val prevDefault = category.label
                                category = item
                                if (title.isBlank() || title == prevDefault) title = item.label
                            },
                            label = { Text(item.label, style = AppTypography.labelSmall) },
                        )
                    }
                }
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it.take(60) },
                    label = { Text("Descripción") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
                    OutlinedTextField(
                        value = dateIso,
                        onValueChange = { dateIso = it.take(10) },
                        label = { Text("Fecha (AAAA-MM-DD)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = kmText,
                        onValueChange = { kmText = it.filter(Char::isDigit).take(7) },
                        label = { Text("Km") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                OutlinedTextField(
                    value = costText,
                    onValueChange = { costText = it.take(24) },
                    label = { Text("Costo (opcional, ej. $65.000)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
                    OutlinedTextField(
                        value = nextKmText,
                        onValueChange = { nextKmText = it.filter(Char::isDigit).take(7) },
                        label = { Text("Próxima a los km") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = nextDateIso,
                        onValueChange = { nextDateIso = it.take(10) },
                        label = { Text("Próx. fecha") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it.take(200) },
                    label = { Text("Taller o notas (opcional)") },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(
                        category,
                        title.trim().ifBlank { category.label },
                        dateIso.trim().ifBlank { todayIso },
                        kmText.toIntOrNull(),
                        costText.trim(),
                        notes.trim(),
                        nextKmText.toIntOrNull(),
                        nextDateIso.trim(),
                    )
                },
            ) {
                Text("Guardar", color = PrimaryIndigo)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar", color = TextSecondary) }
        },
    )
}

@Composable
internal fun QuickAppsPickerDialog(
    installedApps: List<CarQuickApp>,
    selectedPackages: Set<String>,
    onToggle: (CarQuickApp) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(installedApps, query) {
        val needle = query.trim()
        if (needle.isEmpty()) installedApps
        else installedApps.filter {
            it.label.contains(needle, ignoreCase = true) ||
                it.packageName.contains(needle, ignoreCase = true)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SlateCard,
        title = {
            Text(
                "Apps rápidas en IDUCar (máx. ${VehicleMaintenancePolicy.MAX_QUICK_APPS})",
                style = AppTypography.titleMedium,
                color = TextPrimary,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it.take(40) },
                    label = { Text("Buscar app (Waze, Maps, Spotify…)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                ) {
                    items(filtered, key = { it.packageName }) { app ->
                        val checked = app.packageName in selectedPackages
                        val canToggle = checked || selectedPackages.size < VehicleMaintenancePolicy.MAX_QUICK_APPS
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = canToggle) { onToggle(app) }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { if (canToggle) onToggle(app) },
                                enabled = canToggle,
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    app.label,
                                    style = AppTypography.bodyLarge,
                                    color = if (canToggle) TextPrimary else TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    app.packageName,
                                    style = AppTypography.labelSmall,
                                    color = TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Listo", color = PrimaryIndigo) }
        },
    )
}
