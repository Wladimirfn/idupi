package com.idupi.app.data.finance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class FinanceFormatTest {

    @Test
    fun `CLP formatting uses Chilean thousands separators`() {
        assertEquals("$0", FinanceFormat.clp(0))
        assertEquals("$999", FinanceFormat.clp(999))
        assertEquals("$5.000", FinanceFormat.clp(5_000))
        assertEquals("$1.234.567", FinanceFormat.clp(1_234_567))
    }

    @Test
    fun `signed amounts show the direction`() {
        assertEquals("+$250.000", FinanceFormat.signedClp(FinanceTransactionKind.INCOME, 250_000))
        assertEquals("+$15.000", FinanceFormat.signedClp(FinanceTransactionKind.TRANSFER_IN, 15_000))
        assertEquals("-$12.990", FinanceFormat.signedClp(FinanceTransactionKind.CARD_PURCHASE, 12_990))
        assertEquals("-$5.000", FinanceFormat.signedClp(FinanceTransactionKind.TRANSFER_OUT, 5_000))
    }

    @Test
    fun `months shift across the year boundary`() {
        val december = FinanceMonth(2026, 12)
        assertEquals(FinanceMonth(2027, 1), december.shift(1))
        assertEquals(FinanceMonth(2026, 11), december.shift(-1))
        assertEquals("Diciembre 2026", december.label())
    }

    @Test
    fun `month membership uses the device zone`() {
        val zone = ZoneId.of("America/Santiago")
        val month = FinanceMonth(2026, 12)
        val start = month.startMillis(zone)
        assertEquals(month, FinanceMonth.of(start, zone))
        assertTrue(month.contains(start + 1_000, zone))
        assertFalse(month.contains(month.shift(1).startMillis(zone), zone))
    }
}
