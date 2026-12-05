package com.idupi.app.ui.iducar

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.idupi.app.data.vehicle.DriveTripSummary
import com.idupi.app.data.vehicle.IduCarHomeStatus
import com.idupi.app.data.vehicle.IduCarSignal
import com.idupi.app.data.vehicle.IduCarSignalBus
import com.idupi.app.data.vehicle.IduCarSignalReading
import com.idupi.app.data.vehicle.IduCarSignalSource
import com.idupi.app.data.vehicle.MaintenanceRecord
import com.idupi.app.data.vehicle.VehicleMaintenancePolicy
import com.idupi.app.data.vehicle.VehicleProfile
import com.idupi.app.data.vehicle.VehicleSpecKey
import com.idupi.app.data.vehicle.obd.ObdErrorKind
import com.idupi.app.data.vehicle.obd.ObdState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/**
 * A3 read-only "Detalle del auto" panel. It lists every bus signal with value,
 * unit, source and freshness, plus the OBD state. A4 extends it through
 * [extraSections] with DTC, readiness and trips.
 */
@Composable
internal fun IduCarAutoDetailPanel(
    modifier: Modifier = Modifier,
    bus: IduCarSignalBus,
    palette: CockpitPalette,
    compact: Boolean,
    obdEnabled: Boolean,
    obdState: ObdState?,
    onBack: () -> Unit,
    extraSections: (@Composable () -> Unit)? = null,
) {
    val snapshot by bus.snapshot.collectAsState()
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000L)
            nowMillis = System.currentTimeMillis()
        }
    }
    DisposableEffect(bus) {
        IduCarSignal.entries.forEach { bus.want(it) }
        onDispose { IduCarSignal.entries.forEach { bus.unwant(it) } }
    }

    val readings = IduCarSignal.entries.associateWith { snapshot.fresh(it, nowMillis) }
    val speed = snapshot.fresh(IduCarSignal.SPEED_KMH, nowMillis)
    val rpm = snapshot.fresh(IduCarSignal.RPM, nowMillis)
    val coolant = snapshot.fresh(IduCarSignal.COOLANT_C, nowMillis)
    val voltage = snapshot.fresh(IduCarSignal.VOLTAGE_V, nowMillis)

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(if (compact) 8.dp else 12.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Detalle del auto",
                color = palette.textPrimary,
                fontSize = if (compact) 17.sp else 20.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = onBack,
                shape = RoundedCornerShape(IduCarTokens.chipRadius),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            ) {
                Text("Volver", fontSize = 11.sp)
            }
        }

        Text(
            text = obdDetailLine(obdEnabled, obdState),
            color = palette.textSecondary,
            fontSize = 11.sp,
        )

        if (compact) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DetailGaugeCard(Modifier.weight(1f), speed, IduCarSignal.SPEED_KMH, "km/h", 200f, palette)
                DetailGaugeCard(Modifier.weight(1f), rpm, IduCarSignal.RPM, "rpm", 8_000f, palette)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DetailGaugeCard(Modifier.weight(1f), coolant, IduCarSignal.COOLANT_C, "°C", 130f, palette)
                DetailGaugeCard(Modifier.weight(1f), voltage, IduCarSignal.VOLTAGE_V, "V", 16f, palette)
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DetailGaugeCard(Modifier.weight(1f), speed, IduCarSignal.SPEED_KMH, "km/h", 200f, palette)
                DetailGaugeCard(Modifier.weight(1f), rpm, IduCarSignal.RPM, "rpm", 8_000f, palette)
                DetailGaugeCard(Modifier.weight(1f), coolant, IduCarSignal.COOLANT_C, "°C", 130f, palette)
                DetailGaugeCard(Modifier.weight(1f), voltage, IduCarSignal.VOLTAGE_V, "V", 16f, palette)
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(IduCarTokens.chipRadius))
                .background(palette.surface)
                .border(1.dp, palette.border, RoundedCornerShape(IduCarTokens.chipRadius))
                .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            IduCarSignal.entries.forEach { signal ->
                val reading = readings[signal]
                SignalRow(
                    signal = signal,
                    reading = reading,
                    nowMillis = nowMillis,
                    palette = palette,
                )
            }
        }

        extraSections?.invoke()
    }
}

/**
 * R10a: read-only vehicle data shown by the cockpit detail tab, opened by
 * tapping the speed / car-data pile. It reuses the same odometer, trip,
 * maintenance and next-service data the pile shows, plus the last drive
 * committed by R10b's odometer policy.
 */
@Composable
internal fun IduCarVehicleDataSection(
    palette: CockpitPalette,
    compact: Boolean,
    vehicle: VehicleProfile,
    records: List<MaintenanceRecord>,
    lastTrip: DriveTripSummary?,
    todayIso: String,
    trip: IduCarTripState,
) {
    val nextService = remember(vehicle, records, todayIso) {
        IduCarHomeStatus.nextServiceChip(vehicle, records, todayIso)
    }
    val reminders = remember(vehicle, records, todayIso) {
        VehicleMaintenancePolicy.computeReminders(vehicle, records, todayIso)
    }
    val tripDuration = trip.startElapsedMs?.let { start ->
        (android.os.SystemClock.elapsedRealtime() - start).coerceAtLeast(0L)
    }
    val currentTrip = listOfNotNull(
        IduCarCarDataPolicy.distanceText(trip.distanceMeters.takeIf { trip.startElapsedMs != null }),
        IduCarCarDataPolicy.durationText(tripDuration),
    ).joinToString(" · ").ifBlank { "—" }
    val last = lastTrip?.takeIf { it.vehicleId == vehicle.id }
    val lastTripText = last?.let {
        listOfNotNull(
            IduCarCarDataPolicy.distanceText(it.distanceKm * 1_000.0),
            IduCarCarDataPolicy.durationText(it.durationMillis),
            formatTripEnd(it.endedAtMillis),
        ).joinToString(" · ")
    } ?: "Sin viajes registrados"
    val serviceText = nextService?.let { "${it.label} · ${it.value}" } ?: "Sin programar"
    val alertsText = if (reminders.isEmpty()) {
        "Sin alertas abiertas"
    } else {
        val detail = reminders.take(3).joinToString("; ") { "${it.record.title} (${it.reason})" }
        "${reminders.size} abiertas: $detail"
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "Vehículo",
            color = palette.textPrimary,
            fontSize = if (compact) 13.sp else 14.sp,
            fontWeight = FontWeight.Bold,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(IduCarTokens.chipRadius))
                .background(palette.surface)
                .border(1.dp, palette.border, RoundedCornerShape(IduCarTokens.chipRadius))
                .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            VehicleDataRow(
                label = "Odómetro",
                value = "${VehicleMaintenancePolicy.formatKm(vehicle.odometerKm)} km",
                palette = palette,
            )
            VehicleDataRow(label = "Viaje actual", value = currentTrip, palette = palette)
            VehicleDataRow(label = "Último viaje", value = lastTripText, palette = palette)
            VehicleDataRow(label = "Próximo servicio", value = serviceText, palette = palette)
            VehicleDataRow(label = "Mantenciones", value = alertsText, palette = palette)
            SpecSheetRows(vehicle = vehicle, palette = palette)
        }
    }
}

@Composable
private fun VehicleDataRow(
    label: String,
    value: String,
    palette: CockpitPalette,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            color = palette.textSecondary,
            fontSize = 11.sp,
            modifier = Modifier.weight(0.9f),
        )
        Text(
            text = value,
            color = palette.textPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1.6f),
        )
    }
}

/** R10e: the spec figures the cockpit shows, only when a sheet is stored. */
@Composable
private fun SpecSheetRows(
    vehicle: VehicleProfile,
    palette: CockpitPalette,
) {
    val sheet = vehicle.specs
    if (sheet == null || sheet.isEmpty) return
    val engine = listOf(
        sheet.value(VehicleSpecKey.ENGINE_TYPE),
        sheet.value(VehicleSpecKey.DISPLACEMENT),
    ).filter { it.isNotBlank() }.joinToString(" ")
    if (engine.isNotBlank()) {
        VehicleDataRow(label = "Motor", value = engine, palette = palette)
    }
    listOf(
        "Potencia" to sheet.value(VehicleSpecKey.MAX_POWER),
        "Transmisión" to sheet.value(VehicleSpecKey.TRANSMISSION_TYPE),
        "Neumáticos" to sheet.value(VehicleSpecKey.TIRES),
        "Estanque" to sheet.value(VehicleSpecKey.FUEL_TANK),
    ).filter { it.second.isNotBlank() }.forEach { (label, value) ->
        VehicleDataRow(label = label, value = value, palette = palette)
    }
}

private fun formatTripEnd(endedAtMillis: Long): String = runCatching {
    SimpleDateFormat("d MMM HH:mm", Locale.forLanguageTag("es-CL"))
        .format(Date(endedAtMillis))
}.getOrDefault("")

@Composable
private fun DetailGaugeCard(
    modifier: Modifier,
    reading: IduCarSignalReading?,
    signal: IduCarSignal,
    unit: String,
    maxValue: Float,
    palette: CockpitPalette,
) {
    Box(
        modifier = modifier
            .height(64.dp)
            .clip(RoundedCornerShape(IduCarTokens.chipRadius))
            .background(palette.surface)
            .border(1.dp, palette.border, RoundedCornerShape(IduCarTokens.chipRadius))
            .padding(horizontal = 6.dp, vertical = 4.dp),
    ) {
        IduCarGauge(
            value = reading?.value,
            maxValue = maxValue,
            label = signalLabel(signal),
            unit = unit,
            palette = palette,
            tag = reading?.let { sourceLabel(it.source) },
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun SignalRow(
    signal: IduCarSignal,
    reading: IduCarSignalReading?,
    nowMillis: Long,
    palette: CockpitPalette,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = signalLabel(signal),
            color = palette.textPrimary,
            fontSize = 11.sp,
            modifier = Modifier.weight(1.1f),
        )
        Text(
            text = reading?.let { "${signalValue(signal, it.value)} ${signalUnit(signal)}" } ?: "—",
            color = palette.textPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1.2f),
        )
        Text(
            text = reading?.let { sourceLabel(it.source) } ?: "—",
            color = palette.textSecondary,
            fontSize = 10.sp,
            modifier = Modifier.width(44.dp),
        )
        Text(
            text = freshness(reading, nowMillis),
            color = if (reading?.isFresh(nowMillis) == true) {
                palette.textSecondary
            } else {
                palette.warning
            },
            fontSize = 10.sp,
            modifier = Modifier.width(64.dp),
        )
    }
    HorizontalDivider(color = palette.border.copy(alpha = 0.5f))
}

private fun obdDetailLine(enabled: Boolean, state: ObdState?): String = when {
    !enabled -> "OBD: deshabilitado en el teléfono."
    state == null || state is ObdState.Off -> "OBD: desconectado."
    state is ObdState.Connecting -> "OBD: conectando…"
    state is ObdState.On -> {
        val protocol = state.protocol.removePrefix("A").ifBlank { "?" }
        "OBD: conectado · ${state.adapterVersion} · protocolo $protocol"
    }
    state is ObdState.Error -> "OBD: ${obdErrorHint(state.kind)}"
    else -> "OBD: desconectado."
}

private fun obdErrorHint(kind: ObdErrorKind): String = when (kind) {
    ObdErrorKind.BLUETOOTH_OFF -> "Bluetooth apagado."
    ObdErrorKind.NO_PERMISSION -> "Falta el permiso de Bluetooth."
    ObdErrorKind.NOT_PAIRED -> "Adaptador no emparejado."
    ObdErrorKind.ADAPTER_UNREACHABLE -> "No se pudo conectar."
    ObdErrorKind.ADAPTER_SILENT -> "El adaptador no responde."
    ObdErrorKind.CAR_SILENT -> "El auto no responde."
    ObdErrorKind.CONNECTION_LOST -> "Se perdió la conexión."
}

private fun signalLabel(signal: IduCarSignal): String = when (signal) {
    IduCarSignal.SPEED_KMH -> "Velocidad"
    IduCarSignal.RPM -> "RPM"
    IduCarSignal.COOLANT_C -> "Refrigerante"
    IduCarSignal.VOLTAGE_V -> "Batería"
    IduCarSignal.THROTTLE_PCT -> "Acelerador"
}

private fun signalUnit(signal: IduCarSignal): String = when (signal) {
    IduCarSignal.SPEED_KMH -> "km/h"
    IduCarSignal.RPM -> "rpm"
    IduCarSignal.COOLANT_C -> "°C"
    IduCarSignal.VOLTAGE_V -> "V"
    IduCarSignal.THROTTLE_PCT -> "%"
}

private fun signalValue(signal: IduCarSignal, value: Float): String = when (signal) {
    IduCarSignal.VOLTAGE_V -> String.format(Locale.US, "%.1f", value)
    else -> value.roundToInt().toString()
}

private fun sourceLabel(source: IduCarSignalSource): String = when (source) {
    IduCarSignalSource.GPS -> "GPS"
    IduCarSignalSource.OBD -> "OBD"
    IduCarSignalSource.CAR -> "AUTO"
}

private fun freshness(reading: IduCarSignalReading?, nowMillis: Long): String {
    if (reading == null) return "sin datos"
    val age = (nowMillis - reading.atMillis).coerceAtLeast(0L)
    return when {
        !reading.isFresh(nowMillis) -> "sin datos"
        age < 1_500L -> "ahora"
        else -> "hace ${age / 1_000L}s"
    }
}
