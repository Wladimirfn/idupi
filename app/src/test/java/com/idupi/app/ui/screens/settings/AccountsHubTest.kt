package com.idupi.app.ui.screens.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/**
 * Ajustes > Cuentas hub state (T8): provider row, connection status, imported
 * counts and the last import label. Xiaomi is the only provider implemented;
 * the list shape is what leaves room for another provider later.
 */
class AccountsHubTest {

    private val zone = ZoneId.of("UTC")
    private val importAt = Instant.parse("2026-11-27T21:30:00Z").toEpochMilli()

    @Test
    fun `xiaomi row without imported data is not connected`() {
        val row = xiaomiAccountRow(0, 0, null, zone)

        assertFalse(row.connected)
        assertEquals("No conectada", row.statusLabel)
        assertEquals(0, row.deviceCount)
        assertEquals(0, row.keyCount)
        assertNull(row.lastImportLabel)
    }

    @Test
    fun `imported devices or keys make the account connected`() {
        val withDevices = xiaomiAccountRow(2, 0, importAt, zone)
        assertTrue(withDevices.connected)
        assertEquals("Conectada", withDevices.statusLabel)
        assertEquals(2, withDevices.deviceCount)
        assertEquals("27 nov 2026, 21:30", withDevices.lastImportLabel)

        assertTrue(xiaomiAccountRow(0, 1, null, zone).connected)
    }

    @Test
    fun `hub lists xiaomi as a provider row with its counts`() {
        val rows = accountsHubRows(2, 1, importAt, zone)

        assertEquals(1, rows.size)
        assertEquals(AccountProviderKind.XIAOMI, rows.first().provider)
        assertEquals("Xiaomi", rows.first().title)
        assertEquals("2 dispositivos importados · 1 llave BLE", accountRowDetail(rows.first()))
        assertEquals("Xiaomi conectada · 2 dispositivos", accountsHubSummary(rows))
    }

    @Test
    fun `empty hub summary is honest`() {
        assertEquals(
            "Ninguna cuenta conectada",
            accountsHubSummary(accountsHubRows(0, 0, null, zone)),
        )
        assertEquals("Sin dispositivos importados", accountRowDetail(xiaomiAccountRow(0, 0, null, zone)))
    }
}
