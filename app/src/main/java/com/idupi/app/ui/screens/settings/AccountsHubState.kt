package com.idupi.app.ui.screens.settings

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * State of Ajustes > Cuentas (T8).
 *
 * The hub is a list of provider rows so another provider (Google, Microsoft,
 * ...) is one entry when its integration exists; only Xiaomi is implemented
 * today. Pure functions: every label is JVM-tested without Compose.
 */
enum class AccountProviderKind(val title: String) {
    XIAOMI("Xiaomi"),
}

data class AccountHubRow(
    val provider: AccountProviderKind,
    val title: String,
    val connected: Boolean,
    val statusLabel: String,
    val deviceCount: Int,
    val keyCount: Int,
    val lastImportLabel: String?,
)

internal fun xiaomiAccountRow(
    importedDevices: Int,
    storedKeys: Int,
    lastImportAtMillis: Long?,
    zone: ZoneId = ZoneId.systemDefault(),
): AccountHubRow {
    val connected = importedDevices > 0 || storedKeys > 0
    return AccountHubRow(
        provider = AccountProviderKind.XIAOMI,
        title = AccountProviderKind.XIAOMI.title,
        connected = connected,
        statusLabel = if (connected) "Conectada" else "No conectada",
        deviceCount = importedDevices,
        keyCount = storedKeys,
        lastImportLabel = lastImportAtMillis?.let { formatImportDate(it, zone) },
    )
}

/** Every provider the hub can show. Xiaomi is the only one wired today. */
internal fun accountsHubRows(
    importedDevices: Int,
    storedKeys: Int,
    lastImportAtMillis: Long?,
    zone: ZoneId = ZoneId.systemDefault(),
): List<AccountHubRow> = listOf(
    xiaomiAccountRow(importedDevices, storedKeys, lastImportAtMillis, zone),
)

/** Hub row summary on the Ajustes list: the account that is actually linked. */
internal fun accountsHubSummary(rows: List<AccountHubRow>): String {
    val connected = rows.filter { it.connected }
    if (connected.isEmpty()) return "Ninguna cuenta conectada"
    return connected.joinToString(" · ") { row ->
        "${row.title} conectada · ${deviceCountPhrase(row.deviceCount)}"
    }
}

/** Main line inside one provider card: devices, then BLE keys when present. */
internal fun accountRowDetail(row: AccountHubRow): String {
    val parts = mutableListOf<String>()
    parts += when (row.deviceCount) {
        0 -> "Sin dispositivos importados"
        1 -> "1 dispositivo importado"
        else -> "${row.deviceCount} dispositivos importados"
    }
    if (row.keyCount == 1) parts += "1 llave BLE"
    if (row.keyCount > 1) parts += "${row.keyCount} llaves BLE"
    return parts.joinToString(" · ")
}

internal fun formatImportDate(millis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    importDateFormatter.withZone(zone).format(Instant.ofEpochMilli(millis))

private fun deviceCountPhrase(count: Int): String = when (count) {
    0 -> "sin dispositivos"
    1 -> "1 dispositivo"
    else -> "$count dispositivos"
}

internal val importDateFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.forLanguageTag("es"))
