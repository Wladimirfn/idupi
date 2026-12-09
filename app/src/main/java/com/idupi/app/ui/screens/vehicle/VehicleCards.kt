package com.idupi.app.ui.screens.vehicle

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.idupi.app.data.vehicle.DriveTripSummary
import com.idupi.app.data.vehicle.IduCarHomeChip
import com.idupi.app.data.vehicle.MaintenanceRecord
import com.idupi.app.data.vehicle.MaintenanceReminder
import com.idupi.app.data.vehicle.MaintenanceStatus
import com.idupi.app.data.vehicle.VehicleMaintenancePolicy
import com.idupi.app.data.vehicle.VehicleProfile
import com.idupi.app.ui.iducar.IduCarCarDataPolicy
import com.idupi.app.ui.theme.AccentPurple
import com.idupi.app.ui.theme.AppShapes
import com.idupi.app.ui.theme.AppSpacing
import com.idupi.app.ui.theme.AppTypography
import com.idupi.app.ui.theme.PrimaryIndigo
import com.idupi.app.ui.theme.SlateCard
import com.idupi.app.ui.theme.StatusConnected
import com.idupi.app.ui.theme.StatusError
import com.idupi.app.ui.theme.StatusWorking
import com.idupi.app.ui.theme.TextPrimary
import com.idupi.app.ui.theme.TextSecondary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * R10b: the car summary card. It replaces the old IDUCar hero and shows the
 * data the owner asked for first: vehicle name, the auto-summed odometer, the
 * last drive and the next service. The old launch stays as a secondary text
 * button; maintenance alerts and settings live in their own groups below.
 */
@Composable
internal fun CarSummaryCard(
    vehicle: VehicleProfile?,
    reminders: List<MaintenanceReminder>,
    nextService: IduCarHomeChip?,
    lastTrip: DriveTripSummary?,
    /** Null in an edition without IDUCar. */
    onLaunch: (() -> Unit)?,
) {
    val worstStatus = reminders.maxOfOrNull { it.status } ?: MaintenanceStatus.OK
    val statusColor = when (worstStatus) {
        MaintenanceStatus.OK -> StatusConnected
        MaintenanceStatus.DUE_SOON -> StatusWorking
        MaintenanceStatus.OVERDUE -> StatusError
    }
    val statusLabel = when (worstStatus) {
        MaintenanceStatus.OK -> if (vehicle == null) "Listo para configurar" else "Mantenciones al día"
        MaintenanceStatus.DUE_SOON -> "${reminders.size} mantención próxima"
        MaintenanceStatus.OVERDUE -> "${reminders.count { it.status == MaintenanceStatus.OVERDUE }} mantención vencida"
    }
    val last = lastTrip?.takeIf { it.vehicleId == vehicle?.id }
    val lastDistance = last?.let { IduCarCarDataPolicy.distanceText(it.distanceKm * 1_000.0) }
    val lastDetail = last?.let {
        listOfNotNull(
            IduCarCarDataPolicy.durationText(it.durationMillis),
            formatLastTripEnd(it.endedAtMillis),
        ).joinToString(" · ")
    }

    Card(
        shape = AppShapes.card,
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, PrimaryIndigo.copy(alpha = 0.35f), AppShapes.card),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.horizontalGradient(
                        listOf(
                            PrimaryIndigo.copy(alpha = 0.22f),
                            AccentPurple.copy(alpha = 0.14f),
                            Color.Transparent,
                        )
                    )
                )
                .padding(AppSpacing.md),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(PrimaryIndigo.copy(alpha = 0.22f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Default.DirectionsCar,
                            contentDescription = null,
                            tint = PrimaryIndigo,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = vehicle?.displayTitle
                                ?: if (onLaunch != null) "IDUCar · Modo manejo" else "Tu vehículo",
                            style = AppTypography.appBarTitle,
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = vehicle?.subtitle?.takeIf { it.isNotBlank() }
                                ?: if (onLaunch != null) {
                                    "Cabina horizontal con voz IDUPI, alertas y accesos rápidos"
                                } else {
                                    "Kilometraje, documentos y mantenciones de tu auto"
                                },
                            style = AppTypography.bodySmall,
                            color = TextSecondary,
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .clip(AppShapes.pill)
                        .background(statusColor.copy(alpha = 0.16f))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(statusColor),
                    )
                    Text(text = statusLabel, style = AppTypography.labelSmall, color = statusColor)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
                ) {
                    SummaryMetric(
                        modifier = Modifier.weight(1f),
                        label = "Odómetro",
                        value = vehicle?.let {
                            "${VehicleMaintenancePolicy.formatKm(it.odometerKm)} km"
                        } ?: "—",
                        detail = "Suma automática",
                    )
                    SummaryMetric(
                        modifier = Modifier.weight(1f),
                        label = "Último viaje",
                        value = lastDistance ?: "—",
                        detail = lastDetail?.takeIf { it.isNotBlank() } ?: "Sin viajes registrados",
                    )
                    SummaryMetric(
                        modifier = Modifier.weight(1f),
                        label = "Próximo servicio",
                        value = nextService?.value ?: "Sin programar",
                        detail = nextService?.label,
                    )
                }

                if (onLaunch != null) TextButton(
                    onClick = onLaunch,
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                ) {
                    Icon(
                        Icons.Default.DirectionsCar,
                        contentDescription = null,
                        tint = PrimaryIndigo,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        "Abrir IDUCar en el teléfono",
                        style = AppTypography.bodySmall.copy(fontWeight = FontWeight.Bold),
                        color = PrimaryIndigo,
                    )
                }
            }
        }
    }
}

@Composable
private fun SummaryMetric(
    label: String,
    value: String,
    detail: String?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = AppTypography.labelSmall,
            color = TextSecondary,
            maxLines = 1,
        )
        Text(
            text = value,
            style = AppTypography.bodyLarge.copy(fontWeight = FontWeight.Bold),
            color = TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!detail.isNullOrBlank()) {
            Text(
                text = detail,
                style = AppTypography.bodySmall,
                color = TextSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun formatLastTripEnd(endedAtMillis: Long): String = if (endedAtMillis <= 0L) {
    ""
} else {
    runCatching {
        SimpleDateFormat("d MMM HH:mm", Locale.forLanguageTag("es-CL"))
            .format(Date(endedAtMillis))
    }.getOrDefault("")
}

@Composable
internal fun GarageSection(
    vehicles: List<VehicleProfile>,
    activeVehicle: VehicleProfile?,
    onSelect: (String) -> Unit,
    onAdd: () -> Unit,
    onEdit: (VehicleProfile) -> Unit,
    onUpdateOdometer: () -> Unit,
    onDelete: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
        Text("Mis vehículos", style = AppTypography.titleMedium, color = TextPrimary)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
            items(vehicles, key = { it.id }) { vehicle ->
                FilterChip(
                    selected = vehicle.id == activeVehicle?.id,
                    onClick = { onSelect(vehicle.id) },
                    label = { Text(vehicle.displayTitle, style = AppTypography.bodySmall) },
                )
            }
            item(key = "add-vehicle") {
                FilterChip(
                    selected = false,
                    onClick = onAdd,
                    leadingIcon = {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                    label = { Text("Añadir auto", style = AppTypography.bodySmall) },
                )
            }
        }

        if (activeVehicle == null) {
            Card(
                colors = CardDefaults.cardColors(containerColor = SlateCard),
                shape = AppShapes.card,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onAdd)
                        .padding(AppSpacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.md),
                ) {
                    Icon(
                        Icons.Default.Add,
                        contentDescription = null,
                        tint = PrimaryIndigo,
                        modifier = Modifier.size(28.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Agrega tu primer vehículo", style = AppTypography.bodyLarge, color = TextPrimary)
                        Text(
                            "Registra marca, modelo, kilometraje, código de radio (ej. 77S2) y Bluetooth del auto.",
                            style = AppTypography.bodySmall,
                            color = TextSecondary,
                        )
                    }
                }
            }
        } else {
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
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(activeVehicle.displayTitle, style = AppTypography.titleMedium, color = TextPrimary)
                            if (activeVehicle.subtitle.isNotBlank()) {
                                Text(activeVehicle.subtitle, style = AppTypography.bodySmall, color = TextSecondary)
                            }
                        }
                        IconButton(onClick = { onEdit(activeVehicle) }) {
                            Icon(Icons.Default.Edit, contentDescription = "Editar", tint = TextSecondary)
                        }
                        IconButton(onClick = { onDelete(activeVehicle.id) }) {
                            Icon(
                                Icons.Default.DeleteOutline,
                                contentDescription = "Eliminar",
                                tint = StatusError.copy(alpha = 0.85f),
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = onUpdateOdometer,
                            shape = AppShapes.button,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Default.Speed, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                "${VehicleMaintenancePolicy.formatKm(activeVehicle.odometerKm)} km",
                                style = AppTypography.bodySmall,
                            )
                        }
                        if (activeVehicle.headUnitCode.isNotBlank()) {
                            Text(
                                "Sistema: ${activeVehicle.headUnitCode}",
                                style = AppTypography.bodySmall,
                                color = TextSecondary,
                            )
                        }
                    }

                    if (activeVehicle.bluetoothName.isNotBlank()) {
                        Text(
                            "Bluetooth vinculado: ${activeVehicle.bluetoothName}",
                            style = AppTypography.bodySmall,
                            color = PrimaryIndigo,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun MaintenanceRemindersBanner(reminders: List<MaintenanceReminder>) {
    val hasOverdue = reminders.any { it.status == MaintenanceStatus.OVERDUE }
    val accent = if (hasOverdue) StatusError else StatusWorking
    Card(
        colors = CardDefaults.cardColors(containerColor = accent.copy(alpha = 0.14f)),
        shape = AppShapes.card,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, accent.copy(alpha = 0.45f), AppShapes.card),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AppSpacing.md),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Default.Warning, contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
                Text(
                    if (hasOverdue) "Mantenciones vencidas" else "Mantenciones próximas",
                    style = AppTypography.titleSmall,
                    color = accent,
                )
            }
            reminders.forEach { reminder ->
                Text(
                    "• ${reminder.record.title}: ${reminder.reason}",
                    style = AppTypography.bodySmall,
                    color = TextPrimary,
                )
            }
        }
    }
}

@Composable
internal fun MaintenanceRecordCard(
    record: MaintenanceRecord,
    onDelete: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AppSpacing.md),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(PrimaryIndigo.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Default.Build, contentDescription = null, tint = PrimaryIndigo, modifier = Modifier.size(18.dp))
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(record.title, style = AppTypography.bodyLarge, color = TextPrimary)
                val meta = listOfNotNull(
                    record.category.label,
                    record.dateIso.takeIf { it.isNotBlank() },
                    record.odometerKm?.let { "${VehicleMaintenancePolicy.formatKm(it)} km" },
                    record.costText.takeIf { it.isNotBlank() },
                ).joinToString(" · ")
                Text(meta, style = AppTypography.bodySmall, color = TextSecondary)
                if (record.nextDueKm != null || record.nextDueDateIso.isNotBlank()) {
                    val nextText = listOfNotNull(
                        record.nextDueKm?.let { "Próxima: ${VehicleMaintenancePolicy.formatKm(it)} km" },
                        record.nextDueDateIso.takeIf { it.isNotBlank() }?.let { "Fecha: $it" },
                    ).joinToString(" · ")
                    Text(nextText, style = AppTypography.labelSmall, color = PrimaryIndigo)
                }
                if (record.notes.isNotBlank()) {
                    Text(record.notes, style = AppTypography.bodySmall, color = TextSecondary)
                }
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.Default.DeleteOutline,
                    contentDescription = "Eliminar registro",
                    tint = TextSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
