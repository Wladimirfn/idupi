package com.idupi.app.data.finance

import kotlin.math.roundToInt

/**
 * Month insights (finance ledger T1): pure rules over already-filtered months.
 *
 * [history] is ordered newest first (current month, then previous months) so
 * salary detection can look for a recurring income without the screen passing
 * dates around. Only expenses produce category insights; transfers never count
 * as spending and salaries are detected from [FinanceTransactionKind.INCOME].
 */
object FinanceInsightsPolicy {

    const val MAX_INSIGHTS = 3
    private const val MONTH_OVER_MONTH_THRESHOLD = 20
    private const val UNUSUAL_MULTIPLIER = 2.0

    data class Input(
        val current: List<FinanceTransaction>,
        /** Previous calendar month; empty when there is no comparable data. */
        val previous: List<FinanceTransaction> = emptyList(),
        /** Current month first, then older months; used for salary recurrence. */
        val history: List<List<FinanceTransaction>> = listOf(current),
    )

    fun insights(input: Input): List<FinanceInsight> {
        val income = monthlySalary(input.history) ?: currentIncome(input.current)
        val salaryInsight = shareOfIncome(input.current, income)
        val unusualInsight = unusualExpense(input.current)
        val trendInsight = monthOverMonth(input.current, input.previous)
        return listOfNotNull(salaryInsight, unusualInsight, trendInsight).take(MAX_INSIGHTS)
    }

    /**
     * Largest recurring monthly income: the amount that appears as a month's
     * biggest income in at least two different months. With a single month of
     * history it falls back to that month's largest income, so the very first
     * month still gets a useful share line.
     */
    fun monthlySalary(history: List<List<FinanceTransaction>>): Long? {
        val perMonth = history
            .map { month -> month.filter { it.kind == FinanceTransactionKind.INCOME }
                .maxOfOrNull { it.amountClp } ?: 0L }
            .filter { it > 0 }
        if (perMonth.isEmpty()) return null
        // Salaries vary a little month to month (bonuses, adjustments): group
        // by the nearest thousand pesos before counting recurrence.
        val recurring = perMonth
            .groupingBy { it / 1000 }
            .eachCount()
            .filter { it.value >= 2 }
            .entries
            .maxWithOrNull(compareBy<Map.Entry<Long, Int>> { it.value }.thenBy { it.key })
        return if (recurring != null) {
            perMonth.filter { it / 1000 == recurring.key }.maxOrNull()
        } else {
            perMonth.maxOrNull()
        }
    }

    fun currentIncome(current: List<FinanceTransaction>): Long =
        current.filter { it.kind == FinanceTransactionKind.INCOME }.sumOf { it.amountClp }

    private fun shareOfIncome(current: List<FinanceTransaction>, income: Long?): FinanceInsight? {
        if (income == null || income <= 0) return null
        val top = FinanceLedgerPolicy.categoryTotals(current).firstOrNull() ?: return null
        val percent = (top.amountClp * 100.0 / income).roundToInt()
        if (percent < 1) return null
        return FinanceInsight(
            id = "share",
            text = "Tu gasto en ${top.category.label} equivale al $percent % de tu sueldo este mes.",
        )
    }

    private fun monthOverMonth(
        current: List<FinanceTransaction>,
        previous: List<FinanceTransaction>,
    ): FinanceInsight? {
        if (previous.isEmpty()) return null
        val currentTotals = FinanceLedgerPolicy.categoryTotals(current).associate { it.category to it.amountClp }
        val previousTotals = FinanceLedgerPolicy.categoryTotals(previous).associate { it.category to it.amountClp }
        val changes = currentTotals.mapNotNull { (category, currentAmount) ->
            val previousAmount = previousTotals[category] ?: return@mapNotNull null
            if (previousAmount <= 0) return@mapNotNull null
            val change = ((currentAmount - previousAmount) * 100.0 / previousAmount).roundToInt()
            if (kotlin.math.abs(change) < MONTH_OVER_MONTH_THRESHOLD) return@mapNotNull null
            Triple(category, change, kotlin.math.abs(change))
        }
        val biggest = changes.maxByOrNull { it.third } ?: return null
        val direction = if (biggest.second > 0) "más" else "menos"
        return FinanceInsight(
            id = "trend_${biggest.first.name}",
            text = "Este mes gastaste ${kotlin.math.abs(biggest.second)} % $direction en " +
                "${biggest.first.label} que el mes pasado.",
        )
    }

    private fun unusualExpense(current: List<FinanceTransaction>): FinanceInsight? {
        val byCategory = current
            .filter {
                it.kind == FinanceTransactionKind.EXPENSE ||
                    it.kind == FinanceTransactionKind.CARD_PURCHASE
            }
            .groupBy { it.category }
        var best: Pair<FinanceTransaction, FinanceCategory>? = null
        var bestRatio = UNUSUAL_MULTIPLIER
        for ((category, transactions) in byCategory) {
            if (transactions.size < 3) continue
            val amounts = transactions.map { it.amountClp }.sorted()
            val median = medianOf(amounts) ?: continue
            if (median <= 0) continue
            for (transaction in transactions) {
                val ratio = transaction.amountClp.toDouble() / median
                if (ratio > bestRatio) {
                    bestRatio = ratio
                    best = transaction to category
                }
            }
        }
        val (transaction, category) = best ?: return null
        return FinanceInsight(
            id = "unusual_${transaction.id}",
            text = "Un gasto de ${FinanceFormat.clp(transaction.amountClp)} en ${category.label} " +
                "está muy por sobre lo habitual.",
        )
    }

    private fun medianOf(sorted: List<Long>): Double? {
        if (sorted.isEmpty()) return null
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[middle].toDouble()
        } else {
            (sorted[middle - 1] + sorted[middle]) / 2.0
        }
    }
}
