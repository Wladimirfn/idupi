package com.idupi.app.data.finance

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Ledger persistence and repository contract (finance ledger S2/S3).
 *
 * The file-backed tests are how "survives an app restart" is pinned without an
 * Android Context: a second repository over the same file must see the same
 * movements.
 */
class FinanceLedgerRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val now = 1_766_000_000_000L

    private fun parsed(
        amount: Long,
        packageName: String = "cl.bancoestado.android",
        merchant: String = "",
        postedAt: Long = now,
        kind: FinanceTransactionKind = FinanceTransactionKind.EXPENSE,
    ) = ParsedFinanceTransaction(
        kind = kind,
        amountClp = amount,
        merchant = merchant,
        postedAtMillis = postedAt,
        packageName = packageName,
        sourceLabel = "BancoEstado",
    )

    private fun file(): File = File(tempFolder.root, "finance-ledger.json")

    @Test
    fun `a capture is stored with its category and survives a restart`() = runTest {
        val repository = FinanceLedgerRepository(
            storage = FileFinanceLedgerStorage(file()),
            clock = { now },
            idFactory = { "t1" },
        )

        val stored = repository.addCapture(parsed(12_990, merchant = "Jumbo"))

        assertNotNull(stored)
        assertEquals(FinanceCategory.SUPERMARKET, stored!!.category)
        val reopened = FinanceLedgerRepository(FileFinanceLedgerStorage(file()))
        val transaction = reopened.snapshot().transactions.single()
        assertEquals("t1", transaction.id)
        assertEquals(12_990L, transaction.amountClp)
        assertEquals("Jumbo", transaction.merchant)
        assertEquals(FinanceCategory.SUPERMARKET, transaction.category)
    }

    @Test
    fun `the same capture inside two minutes is dropped`() = runTest {
        val repository = FinanceLedgerRepository(
            storage = FileFinanceLedgerStorage(file()),
            clock = { now },
            idFactory = { "t${System.nanoTime()}" },
        )

        assertNotNull(repository.addCapture(parsed(12_990)))
        assertNull(repository.addCapture(parsed(12_990, postedAt = now + 60_000)))
        assertEquals(1, repository.snapshot().transactions.size)

        assertNotNull(repository.addCapture(parsed(12_990, postedAt = now + 121_000)))
        assertEquals(2, repository.snapshot().transactions.size)
    }

    @Test
    fun `a per-merchant override applies to every stored movement`() = runTest {
        var nextId = 0
        val repository = FinanceLedgerRepository(
            storage = FileFinanceLedgerStorage(file()),
            clock = { now },
            idFactory = { "t${nextId++}" },
        )
        val first = repository.addCapture(parsed(10_000, merchant = "Jumbo", postedAt = now))!!
        val second = repository.addCapture(parsed(20_000, merchant = "Jumbo", postedAt = now + 300_000))!!

        assertTrue(
            repository.updateCategory(first.id, FinanceCategory.FOOD, applyToMerchant = true),
        )

        val snapshot = repository.snapshot()
        assertEquals(FinanceCategory.FOOD, snapshot.transactions.first { it.id == first.id }.category)
        assertEquals(FinanceCategory.FOOD, snapshot.transactions.first { it.id == second.id }.category)
        assertEquals("FOOD", snapshot.merchantCategories["jumbo"])

        // The override also wins for a future capture from the same merchant.
        val third = repository.addCapture(parsed(5_000, merchant = "JUMBO", postedAt = now + 600_000))!!
        assertEquals(FinanceCategory.FOOD, third.category)
    }

    @Test
    fun `amount correction and delete work on one movement`() = runTest {
        val repository = FinanceLedgerRepository(
            storage = FileFinanceLedgerStorage(file()),
            clock = { now },
            idFactory = { "t1" },
        )
        repository.addCapture(parsed(12_990, merchant = "Jumbo"))

        assertTrue(repository.updateAmount("t1", 13_990))
        assertEquals(13_990L, repository.snapshot().transactions.single().amountClp)
        assertFalse(repository.updateAmount("t1", 0))

        assertTrue(repository.delete("t1"))
        assertTrue(repository.snapshot().transactions.isEmpty())
        assertFalse(repository.delete("missing"))
    }

    @Test
    fun `a manual movement is stored but never deduplicated`() = runTest {
        var nextId = 0
        val repository = FinanceLedgerRepository(
            storage = FileFinanceLedgerStorage(file()),
            clock = { now },
            idFactory = { "m${nextId++}" },
        )

        val manual = repository.addManual(
            kind = FinanceTransactionKind.INCOME,
            amountClp = 500_000,
            merchant = "Sueldo",
            postedAtMillis = now,
        )
        assertNotNull(manual)
        assertTrue(manual!!.manual)
        assertEquals(FinanceCategory.OTHER, manual.category)
        assertNull(repository.addManual(FinanceTransactionKind.EXPENSE, 0, "Nada"))

        val manualCategory = repository.addManual(
            kind = FinanceTransactionKind.EXPENSE,
            amountClp = 7_000,
            merchant = "Café",
            category = FinanceCategory.FOOD,
        )
        assertEquals(FinanceCategory.FOOD, manualCategory!!.category)
        assertEquals(2, repository.snapshot().transactions.size)
    }

    @Test
    fun `an empty or corrupt file reads as an empty ledger`() = runTest {
        assertTrue(FileFinanceLedgerStorage(file()).read().transactions.isEmpty())

        file().writeText("{not json")
        assertTrue(FileFinanceLedgerStorage(file()).read().transactions.isEmpty())
    }

    @Test
    fun `a file written by an older build still loads with defaults`() = runTest {
        file().writeText(
            """
            {
              "transactions": [
                {"id": "legacy-1", "kind": "CARD_PURCHASE", "amountClp": 12990}
              ]
            }
            """.trimIndent(),
        )

        val ledger = FileFinanceLedgerStorage(file()).read()

        val transaction = ledger.transactions.single()
        assertEquals("legacy-1", transaction.id)
        assertEquals(FinanceTransactionKind.CARD_PURCHASE, transaction.kind)
        assertEquals(12_990L, transaction.amountClp)
        assertEquals("", transaction.merchant)
        assertEquals(FinanceCategory.OTHER, transaction.category)
        assertEquals(0L, transaction.postedAtMillis)
        assertEquals("", transaction.cardLast4)
        assertFalse(transaction.manual)
        assertTrue(ledger.merchantCategories.isEmpty())
    }
}
