package com.idupi.app.data.finance

import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale

/** Owner-facing formatting for the ledger (finance ledger T1). */
object FinanceFormat {

    private val MONTHS = listOf(
        "Enero", "Febrero", "Marzo", "Abril", "Mayo", "Junio",
        "Julio", "Agosto", "Septiembre", "Octubre", "Noviembre", "Diciembre",
    )

    private val SHORT_MONTHS = MONTHS.map { it.take(3).lowercase(Locale.ROOT) }

    /** `$1.234.567`: Chilean thousands separator, no decimals. */
    fun clp(amount: Long): String {
        val absolute = if (amount == Long.MIN_VALUE) Long.MAX_VALUE else kotlin.math.abs(amount)
        val digits = absolute.toString()
        val grouped = digits.reversed().chunked(3).joinToString(".").reversed()
        return "$$grouped"
    }

    /** `+$250.000` for money in, `-$12.990` for money out. */
    fun signedClp(kind: FinanceTransactionKind, amount: Long): String {
        val sign = when (kind) {
            FinanceTransactionKind.INCOME, FinanceTransactionKind.TRANSFER_IN -> "+"
            else -> "-"
        }
        return sign + clp(amount)
    }

    /** `Diciembre 2026`. */
    fun monthLabel(month: FinanceMonth): String =
        "${MONTHS[month.month - 1]} ${month.year}"

    /** `12 dic` for a transaction row. */
    fun dayLabel(postedAtMillis: Long, zone: ZoneId): String {
        val date = Instant.ofEpochMilli(postedAtMillis).atZone(zone).toLocalDate()
        return "${date.dayOfMonth} ${SHORT_MONTHS[date.monthValue - 1]}"
    }
}

/**
 * One calendar month in the device's zone (finance ledger T4). Kept as plain
 * values so the ViewModel and the policies agree on what "this month" means.
 */
data class FinanceMonth(
    val year: Int,
    val month: Int,
) {
    init {
        require(month in 1..12) { "month must be 1..12" }
    }

    fun shift(months: Long): FinanceMonth {
        val shifted = yearMonth.plusMonths(months)
        return FinanceMonth(shifted.year, shifted.monthValue)
    }

    fun contains(epochMillis: Long, zone: ZoneId): Boolean =
        Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate().let {
            it.year == year && it.monthValue == month
        }

    fun startMillis(zone: ZoneId): Long =
        yearMonth.atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()

    fun endExclusiveMillis(zone: ZoneId): Long =
        yearMonth.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()

    fun label(): String = FinanceFormat.monthLabel(this)

    private val yearMonth: YearMonth get() = YearMonth.of(year, month)

    companion object {
        fun of(epochMillis: Long, zone: ZoneId): FinanceMonth {
            val date = Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate()
            return FinanceMonth(date.year, date.monthValue)
        }

        fun current(zone: ZoneId, nowMillis: Long): FinanceMonth = of(nowMillis, zone)
    }
}
