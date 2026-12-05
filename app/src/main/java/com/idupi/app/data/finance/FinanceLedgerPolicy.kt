package com.idupi.app.data.finance

import kotlin.math.abs

/** Expense category total for the month's bar list. */
data class FinanceCategoryTotal(
    val category: FinanceCategory,
    val amountClp: Long,
    /** 0f..1f over the month's largest category, for the bar width. */
    val fraction: Float,
)

/**
 * Deterministic ledger rules (finance ledger T1/T2), kept free of Android and
 * persistence so they are unit-tested directly.
 */
object FinanceLedgerPolicy {

    /**
     * A bank can post the same movement twice (a re-post or a retry after a
     * failed delivery). Package + amount + a two-minute window is the agreed
     * dedupe key; manual entries are never folded.
     */
    const val DEDUP_WINDOW_MS = 2 * 60 * 1000L

    fun isDuplicate(
        existing: List<FinanceTransaction>,
        incoming: ParsedFinanceTransaction,
        windowMillis: Long = DEDUP_WINDOW_MS,
    ): Boolean = existing.any { transaction ->
        !transaction.manual &&
            transaction.packageName == incoming.packageName &&
            transaction.amountClp == incoming.amountClp &&
            abs(transaction.postedAtMillis - incoming.postedAtMillis) <= windowMillis
    }

    /**
     * Income counts salary-like movements; expenses count purchases and card
     * charges. Transfers are movements between accounts and are listed but left
     * out of the totals, so an internal move never looks like spending.
     */
    fun summary(transactions: List<FinanceTransaction>): FinanceMonthSummary {
        var income = 0L
        var expenses = 0L
        for (transaction in transactions) {
            when (transaction.kind) {
                FinanceTransactionKind.INCOME -> income += transaction.amountClp
                FinanceTransactionKind.EXPENSE,
                FinanceTransactionKind.CARD_PURCHASE -> expenses += transaction.amountClp
                FinanceTransactionKind.TRANSFER_IN,
                FinanceTransactionKind.TRANSFER_OUT -> Unit
            }
        }
        return FinanceMonthSummary(incomeClp = income, expensesClp = expenses)
    }

    /** Expenses grouped by category, largest first, with a bar fraction. */
    fun categoryTotals(transactions: List<FinanceTransaction>): List<FinanceCategoryTotal> {
        val totals = LinkedHashMap<FinanceCategory, Long>()
        for (transaction in transactions) {
            if (transaction.kind != FinanceTransactionKind.EXPENSE &&
                transaction.kind != FinanceTransactionKind.CARD_PURCHASE
            ) {
                continue
            }
            totals[transaction.category] =
                (totals[transaction.category] ?: 0L) + transaction.amountClp
        }
        val largest = totals.values.maxOrNull() ?: 0L
        return totals.entries
            .filter { it.value > 0 }
            .sortedWith(compareByDescending<Map.Entry<FinanceCategory, Long>> { it.value }
                .thenBy { it.key.ordinal })
            .map { (category, amount) ->
                FinanceCategoryTotal(
                    category = category,
                    amountClp = amount,
                    fraction = if (largest > 0) amount.toFloat() / largest else 0f,
                )
            }
    }

    /** Newest first, the order the screen lists movements in. */
    fun sortedForList(transactions: List<FinanceTransaction>): List<FinanceTransaction> =
        transactions.sortedWith(
            compareByDescending<FinanceTransaction> { it.postedAtMillis }
                .thenByDescending { it.id },
        )
}
