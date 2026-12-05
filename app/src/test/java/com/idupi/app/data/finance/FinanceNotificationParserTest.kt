package com.idupi.app.data.finance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Realistic Spanish fixtures for every bank in the allowlist (finance ledger
 * S1). Patterns are generic on purpose: where a bank's exact wording is not
 * known, the fixture uses a plain verb + amount that any of them can send.
 */
class FinanceNotificationParserTest {

    private val postedAt = 1_766_000_000_000L

    private fun parse(
        packageName: String,
        title: String,
        text: String,
    ): ParsedFinanceTransaction? =
        FinanceNotificationParser.parse(
            FinanceNotification(
                packageName = packageName,
                title = title,
                text = text,
                postedAtMillis = postedAt,
            ),
        )

    @Test
    fun `Banco Falabella salary deposit is income`() {
        val result = parse(
            "cl.bancofalabella.mobile",
            "Banco Falabella",
            "Se abonó tu sueldo de $1.250.000 en tu cuenta.",
        )
        assertNotNull(result)
        assertEquals(FinanceTransactionKind.INCOME, result!!.kind)
        assertEquals(1_250_000L, result.amountClp)
        assertEquals(postedAt, result.postedAtMillis)
        assertEquals("Banco Falabella", result.sourceLabel)
    }

    @Test
    fun `BancoEstado incoming transfer keeps the counterparty`() {
        val result = parse(
            "cl.bancoestado.android",
            "BancoEstado",
            "Recibiste una transferencia de $45.000 de Juan Pérez.",
        )
        assertNotNull(result)
        assertEquals(FinanceTransactionKind.TRANSFER_IN, result!!.kind)
        assertEquals(45_000L, result.amountClp)
        assertEquals("Juan Pérez", result.merchant)
        assertEquals("", result.cardLast4)
    }

    @Test
    fun `Banco de Chile outgoing transfer keeps the counterparty`() {
        val result = parse(
            "cl.bancochile.mi.bancochile",
            "Banco de Chile",
            "Transferencia realizada: $50.000 a María Soto.",
        )
        assertNotNull(result)
        assertEquals(FinanceTransactionKind.TRANSFER_OUT, result!!.kind)
        assertEquals(50_000L, result.amountClp)
        assertEquals("María Soto", result.merchant)
    }

    @Test
    fun `Santander card purchase keeps merchant and last four digits`() {
        val result = parse(
            "cl.santander.santanderchile",
            "Santander",
            "Compra con tarjeta terminada en 4321 por $12.990 en Jumbo.",
        )
        assertNotNull(result)
        assertEquals(FinanceTransactionKind.CARD_PURCHASE, result!!.kind)
        assertEquals(12_990L, result.amountClp)
        assertEquals("Jumbo", result.merchant)
        assertEquals("4321", result.cardLast4)
    }

    @Test
    fun `BCI card purchase accepts a spaced amount and masked card`() {
        val result = parse(
            "cl.bci.bci",
            "BCI",
            "Pagaste $ 5.000 en Uber con tu tarjeta **** 9876.",
        )
        assertNotNull(result)
        assertEquals(FinanceTransactionKind.CARD_PURCHASE, result!!.kind)
        assertEquals(5_000L, result.amountClp)
        assertEquals("Uber", result.merchant)
        assertEquals("9876", result.cardLast4)
    }

    @Test
    fun `Scotiabank international card charge is a card purchase`() {
        val result = parse(
            "cl.scotiabank.mobile",
            "Scotiabank",
            "Cargo por compra internacional CLP 9.990.",
        )
        assertNotNull(result)
        assertEquals(FinanceTransactionKind.CARD_PURCHASE, result!!.kind)
        assertEquals(9_990L, result.amountClp)
        assertEquals("", result.merchant)
    }

    @Test
    fun `Mercado Pago transfer uses a CLP amount with symbol`() {
        val result = parse(
            "com.mercadopago.wallet",
            "Mercado Pago",
            "Te transfirió $15.000",
        )
        assertNotNull(result)
        assertEquals(FinanceTransactionKind.TRANSFER_IN, result!!.kind)
        assertEquals(15_000L, result.amountClp)
    }

    @Test
    fun `Tenpo payment is an expense`() {
        val result = parse(
            "com.tenpo.app",
            "Tenpo",
            "Pagaste $8.500 en PedidosYa.",
        )
        assertNotNull(result)
        assertEquals(FinanceTransactionKind.EXPENSE, result!!.kind)
        assertEquals(8_500L, result.amountClp)
        assertEquals("PedidosYa", result.merchant)
    }

    @Test
    fun `MACH purchase is an expense`() {
        val result = parse(
            "cl.mach.app",
            "MACH",
            "Compra realizada por $3.200 en Starbucks.",
        )
        assertNotNull(result)
        assertEquals(FinanceTransactionKind.EXPENSE, result!!.kind)
        assertEquals(3_200L, result.amountClp)
        assertEquals("Starbucks", result.merchant)
    }

    @Test
    fun `an unknown package is ignored even with transaction text`() {
        assertNull(
            parse(
                "com.whatsapp",
                "WhatsApp",
                "Recibiste una transferencia de $45.000 de Juan Pérez.",
            ),
        )
    }

    @Test
    fun `a discount promotion is not a transaction`() {
        assertNull(
            parse(
                "cl.bancofalabella.mobile",
                "Banco Falabella",
                "Aprovecha: paga $5.000 y obtén 30% de descuento en tu tarjeta.",
            ),
        )
    }

    @Test
    fun `a loyalty offer with an amount is not a transaction`() {
        assertNull(
            parse(
                "cl.bancofalabella.mobile",
                "Banco Falabella",
                "Compra con tu tarjeta y gana $10.000 en puntos.",
            ),
        )
    }

    @Test
    fun `a credit offer is not a transaction`() {
        assertNull(
            parse(
                "cl.bancofalabella.mobile",
                "Banco Falabella",
                "Cotiza tu crédito de consumo y recibe hasta $5.000.000.",
            ),
        )
    }

    @Test
    fun `a notification without an amount is ignored`() {
        assertNull(
            parse(
                "cl.bancoestado.android",
                "BancoEstado",
                "Transferencia recibida. Revisa tu cuenta para más detalles.",
            ),
        )
    }

    @Test
    fun `a notification without a transaction verb is ignored`() {
        assertNull(
            parse(
                "cl.bancoestado.android",
                "BancoEstado",
                "Tu saldo disponible es $500.000.",
            ),
        )
    }

    @Test
    fun `the full card number is reduced to its last four digits`() {
        val result = parse(
            "cl.bci.bci",
            "BCI",
            "Compra con tarjeta terminada en 1234567890123456 por $1.000.",
        )
        assertNotNull(result)
        assertEquals("3456", result!!.cardLast4)
    }

    @Test
    fun `a title and a text are both considered`() {
        val result = parse(
            "cl.bancoestado.android",
            "Compra con tarjeta terminada en 1111",
            "en Líder por $22.500",
        )
        assertNotNull(result)
        assertEquals(FinanceTransactionKind.CARD_PURCHASE, result!!.kind)
        assertEquals(22_500L, result.amountClp)
        assertEquals("1111", result.cardLast4)
        assertEquals("Líder", result.merchant)
    }

    @Test
    fun `CLP amounts accept every documented shape`() {
        assertEquals(1_234_567L, FinanceAmountParser.parse("Abono de $1.234.567"))
        assertEquals(12_990L, FinanceAmountParser.parse("Compra por CLP 12.990"))
        assertEquals(5_000L, FinanceAmountParser.parse("Pago de $ 5.000"))
        assertEquals(12_990L, FinanceAmountParser.parse("Pago por $12.990"))
        assertEquals(1_234_567L, FinanceAmountParser.parse("Cargo de $1.234.567,00"))
        assertEquals(999L, FinanceAmountParser.parse("Compra de $ 999"))
        assertEquals(12_990L, FinanceAmountParser.parse("Transferencia por 12.990 CLP"))
        assertNull(FinanceAmountParser.parse("Sin monto"))
        assertNull(FinanceAmountParser.parse("Compra de $0"))
    }
}
