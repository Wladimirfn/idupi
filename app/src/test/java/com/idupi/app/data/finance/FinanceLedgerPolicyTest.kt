package com.idupi.app.data.finance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FinanceLedgerPolicyTest {

    private val now = 1_766_000_000_000L

    private fun transaction(
        id: String,
        amount: Long,
        kind: FinanceTransactionKind = FinanceTransactionKind.EXPENSE,
        packageName: String = "cl.bancoestado.android",
        postedAt: Long = now,
        category: FinanceCategory = FinanceCategory.OTHER,
        manual: Boolean = false,
    ) = FinanceTransaction(
        id = id,
        kind = kind,
        amountClp = amount,
        category = category,
        packageName = packageName,
        postedAtMillis = postedAt,
        manual = manual,
    )

    private fun parsed(amount: Long, packageName: String = "cl.bancoestado.android", postedAt: Long = now) =
        ParsedFinanceTransaction(
            kind = FinanceTransactionKind.EXPENSE,
            amountClp = amount,
            packageName = packageName,
            postedAtMillis = postedAt,
        )

    @Test
    fun `same package and amount inside two minutes is a duplicate`() {
        val existing = listOf(transaction("a", 12_990, postedAt = now))
        assertTrue(FinanceLedgerPolicy.isDuplicate(existing, parsed(12_990, postedAt = now + 119_000)))
        assertFalse(FinanceLedgerPolicy.isDuplicate(existing, parsed(12_990, postedAt = now + 121_000)))
        assertFalse(FinanceLedgerPolicy.isDuplicate(existing, parsed(13_000, postedAt = now)))
        assertFalse(
            FinanceLedgerPolicy.isDuplicate(
                existing,
                parsed(12_990, packageName = "cl.bci.bci", postedAt = now),
            ),
        )
    }

    @Test
    fun `manual entries never swallow a real capture`() {
        val existing = listOf(transaction("a", 12_990, manual = true))
        assertFalse(FinanceLedgerPolicy.isDuplicate(existing, parsed(12_990)))
    }

    @Test
    fun `summary excludes transfers and balances income minus expenses`() {
        val summary = FinanceLedgerPolicy.summary(
            listOf(
                transaction("a", 1_200_000, kind = FinanceTransactionKind.INCOME),
                transaction("b", 12_990, kind = FinanceTransactionKind.EXPENSE),
                transaction("c", 5_000, kind = FinanceTransactionKind.CARD_PURCHASE),
                transaction("d", 50_000, kind = FinanceTransactionKind.TRANSFER_OUT),
                transaction("e", 30_000, kind = FinanceTransactionKind.TRANSFER_IN),
            ),
        )
        assertEquals(1_200_000L, summary.incomeClp)
        assertEquals(17_990L, summary.expensesClp)
        assertEquals(1_182_010L, summary.balanceClp)
    }

    @Test
    fun `category totals ignore transfers and sort by amount`() {
        val totals = FinanceLedgerPolicy.categoryTotals(
            listOf(
                transaction("a", 10_000, category = FinanceCategory.SUPERMARKET),
                transaction("b", 30_000, kind = FinanceTransactionKind.CARD_PURCHASE, category = FinanceCategory.FOOD),
                transaction("c", 5_000, category = FinanceCategory.SUPERMARKET),
                transaction("d", 99_000, kind = FinanceTransactionKind.TRANSFER_OUT, category = FinanceCategory.FOOD),
            ),
        )
        assertEquals(listOf(FinanceCategory.FOOD, FinanceCategory.SUPERMARKET), totals.map { it.category })
        assertEquals(30_000L, totals[0].amountClp)
        assertEquals(1f, totals[0].fraction)
        assertEquals(15_000L, totals[1].amountClp)
        assertEquals(0.5f, totals[1].fraction)
    }
}
