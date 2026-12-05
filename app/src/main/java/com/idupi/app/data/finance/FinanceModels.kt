package com.idupi.app.data.finance

import kotlinx.serialization.Serializable

/**
 * What a captured bank notification represents (finance ledger T1).
 *
 * Transfers are kept apart from income/expenses on purpose: a transfer between
 * the owner's own accounts is neither a salary nor a purchase, so the screen
 * lists it but the monthly totals ignore it.
 */
@Serializable
enum class FinanceTransactionKind {
    INCOME,
    EXPENSE,
    TRANSFER_IN,
    TRANSFER_OUT,
    CARD_PURCHASE,
}

/**
 * Deterministic expense categories (finance ledger T1). The label is the
 * owner-facing copy (neutral Spanish); the enum name is what the ledger stores,
 * so renaming a label never rewrites history.
 */
@Serializable
enum class FinanceCategory(val label: String) {
    SUPERMARKET("Supermercado"),
    TRANSPORT("Transporte"),
    FOOD("Comida"),
    SUBSCRIPTIONS("Suscripciones"),
    AI_SOFTWARE("IA y software"),
    HEALTH("Salud"),
    HOME("Hogar"),
    OTHER("Otros"),
}

/** One movement in the on-phone ledger. */
@Serializable
data class FinanceTransaction(
    val id: String,
    val kind: FinanceTransactionKind = FinanceTransactionKind.EXPENSE,
    val amountClp: Long = 0L,
    /** Merchant or counterparty as shown by the bank; empty when unknown. */
    val merchant: String = "",
    val category: FinanceCategory = FinanceCategory.OTHER,
    val packageName: String = "",
    val sourceLabel: String = "",
    val postedAtMillis: Long = 0L,
    /** Only the last four digits are ever stored. */
    val cardLast4: String = "",
    val manual: Boolean = false,
)

/**
 * A notification as the listener sees it, reduced to plain values so the
 * parser runs on the JVM without Android classes.
 */
data class FinanceNotification(
    val packageName: String,
    val title: String = "",
    val text: String = "",
    val postedAtMillis: Long = 0L,
)

/** A transaction recognized in a notification before it is stored. */
data class ParsedFinanceTransaction(
    val kind: FinanceTransactionKind,
    val amountClp: Long,
    val merchant: String = "",
    val cardLast4: String = "",
    val postedAtMillis: Long = 0L,
    val packageName: String = "",
    val sourceLabel: String = "",
)

/**
 * The whole on-phone ledger. [merchantCategories] maps a normalized merchant
 * name to a [FinanceCategory] name: the owner's "siempre clasificar X como …"
 * choice, applied to every movement with that merchant.
 *
 * Every field has a default so a file written by an older build still loads.
 */
@Serializable
data class FinanceLedger(
    val version: Int = CURRENT_VERSION,
    val transactions: List<FinanceTransaction> = emptyList(),
    val merchantCategories: Map<String, String> = emptyMap(),
) {
    companion object {
        const val CURRENT_VERSION = 1
    }
}

/** One line of the month's insight card. */
data class FinanceInsight(
    val id: String,
    val text: String,
)

/** Income/expense totals for one month. */
data class FinanceMonthSummary(
    val incomeClp: Long = 0L,
    val expensesClp: Long = 0L,
) {
    val balanceClp: Long get() = incomeClp - expensesClp
}
