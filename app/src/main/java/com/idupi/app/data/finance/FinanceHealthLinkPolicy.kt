package com.idupi.app.data.finance

/**
 * The seam between the ledger and Salud (finance ledger T7).
 *
 * The finance module only knows about money; the health module owns diet
 * advice. This interface is intentionally tiny and pure so the later wiring in
 * Salud can ask "how much did eating out cost this week" without importing the
 * ledger internals. Wiring into Salud happens in a later task.
 */
interface FinanceHealthLinkPolicy {
    /**
     * A one-line message about food spending in `[weekStartMillis, nowMillis]`,
     * or null when there was none. The caller owns the week boundaries (usually
     * Monday 00:00 in the device zone).
     */
    fun weekMessage(
        transactions: List<FinanceTransaction>,
        weekStartMillis: Long,
        nowMillis: Long,
    ): String?
}

/** Default implementation over the `Comida` category. */
object FoodFinanceHealthLinkPolicy : FinanceHealthLinkPolicy {

    override fun weekMessage(
        transactions: List<FinanceTransaction>,
        weekStartMillis: Long,
        nowMillis: Long,
    ): String? {
        if (nowMillis < weekStartMillis) return null
        val total = transactions
            .filter {
                it.category == FinanceCategory.FOOD &&
                    it.postedAtMillis in weekStartMillis..nowMillis
            }
            .sumOf { it.amountClp }
        if (total <= 0) return null
        return "Gastaste ${FinanceFormat.clp(total)} en comida esta semana."
    }
}
