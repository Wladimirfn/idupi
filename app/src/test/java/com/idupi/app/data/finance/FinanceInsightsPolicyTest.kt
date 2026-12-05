package com.idupi.app.data.finance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FinanceInsightsPolicyTest {

    private fun expense(
        id: String,
        amount: Long,
        category: FinanceCategory,
        postedAt: Long = 1_766_000_000_000L,
        merchant: String = "",
    ) = FinanceTransaction(
        id = id,
        kind = FinanceTransactionKind.EXPENSE,
        amountClp = amount,
        category = category,
        merchant = merchant,
        postedAtMillis = postedAt,
    )

    private fun income(id: String, amount: Long, postedAt: Long = 1_766_000_000_000L) =
        FinanceTransaction(
            id = id,
            kind = FinanceTransactionKind.INCOME,
            amountClp = amount,
            postedAtMillis = postedAt,
        )

    @Test
    fun `salary is the largest recurring monthly income`() {
        val history = listOf(
            listOf(income("a", 1_250_000)),
            listOf(income("b", 1_250_000), income("c", 80_000)),
            listOf(income("d", 1_248_000)),
        )
        assertEquals(1_250_000L, FinanceInsightsPolicy.monthlySalary(history))
    }

    @Test
    fun `with a single month the largest income is used`() {
        val history = listOf(listOf(income("a", 900_000), income("b", 50_000)))
        assertEquals(900_000L, FinanceInsightsPolicy.monthlySalary(history))
    }

    @Test
    fun `no income means no salary`() {
        assertNull(FinanceInsightsPolicy.monthlySalary(listOf(listOf(expense("a", 100, FinanceCategory.FOOD)))))
    }

    @Test
    fun `the top category share is stated against the salary`() {
        val current = listOf(
            income("salary", 1_000_000),
            expense("ai", 700_000, FinanceCategory.AI_SOFTWARE, merchant = "Anthropic"),
        )
        val insights = FinanceInsightsPolicy.insights(
            FinanceInsightsPolicy.Input(current = current, history = listOf(current)),
        )
        assertEquals(
            "Tu gasto en IA y software equivale al 70 % de tu sueldo este mes.",
            insights.first().text,
        )
    }

    @Test
    fun `month over month reports the biggest category change`() {
        val previous = listOf(expense("p1", 10_000, FinanceCategory.FOOD))
        val current = listOf(expense("c1", 13_000, FinanceCategory.FOOD))
        val insights = FinanceInsightsPolicy.insights(
            FinanceInsightsPolicy.Input(current = current, previous = previous),
        )
        assertTrue(
            insights.any {
                it.text == "Este mes gastaste 30 % más en Comida que el mes pasado."
            },
        )
    }

    @Test
    fun `a category expense above twice its median is unusual`() {
        val current = listOf(
            expense("a", 8_000, FinanceCategory.FOOD),
            expense("b", 10_000, FinanceCategory.FOOD),
            expense("c", 25_000, FinanceCategory.FOOD),
        )
        val insights = FinanceInsightsPolicy.insights(
            FinanceInsightsPolicy.Input(current = current),
        )
        assertEquals(
            "Un gasto de $25.000 en Comida está muy por sobre lo habitual.",
            insights.first().text,
        )
    }

    @Test
    fun `a normal expense is not unusual`() {
        val current = listOf(
            expense("a", 8_000, FinanceCategory.FOOD),
            expense("b", 10_000, FinanceCategory.FOOD),
            expense("c", 12_000, FinanceCategory.FOOD),
        )
        assertTrue(FinanceInsightsPolicy.insights(FinanceInsightsPolicy.Input(current)).isEmpty())
    }

    @Test
    fun `the screen gets at most three insights`() {
        val previous = listOf(
            expense("p1", 10_000, FinanceCategory.FOOD),
            expense("p2", 10_000, FinanceCategory.SUPERMARKET),
        )
        val current = listOf(
            income("salary", 1_000_000),
            expense("a", 400_000, FinanceCategory.FOOD),
            expense("b", 90_000, FinanceCategory.FOOD),
            expense("c", 20_000, FinanceCategory.FOOD),
            expense("d", 50_000, FinanceCategory.SUPERMARKET),
        )
        val insights = FinanceInsightsPolicy.insights(
            FinanceInsightsPolicy.Input(current = current, previous = previous),
        )
        assertTrue(insights.isNotEmpty())
        assertTrue(insights.size <= FinanceInsightsPolicy.MAX_INSIGHTS)
    }
}

class FinanceHealthLinkPolicyTest {

    private val weekStart = 1_766_000_000_000L
    private val now = weekStart + 3 * 24 * 60 * 60 * 1000L

    private fun transaction(amount: Long, category: FinanceCategory, postedAt: Long) =
        FinanceTransaction(
            id = "t$amount",
            kind = FinanceTransactionKind.EXPENSE,
            amountClp = amount,
            category = category,
            postedAtMillis = postedAt,
        )

    @Test
    fun `food spending this week becomes one line`() {
        val message = FoodFinanceHealthLinkPolicy.weekMessage(
            transactions = listOf(
                transaction(15_000, FinanceCategory.FOOD, weekStart + 1_000),
                transaction(10_000, FinanceCategory.FOOD, now - 1_000),
            ),
            weekStartMillis = weekStart,
            nowMillis = now,
        )
        assertEquals("Gastaste $25.000 en comida esta semana.", message)
    }

    @Test
    fun `other categories and other weeks are ignored`() {
        val message = FoodFinanceHealthLinkPolicy.weekMessage(
            transactions = listOf(
                transaction(15_000, FinanceCategory.SUPERMARKET, now - 1_000),
                transaction(9_000, FinanceCategory.FOOD, weekStart - 1_000),
            ),
            weekStartMillis = weekStart,
            nowMillis = now,
        )
        assertNull(message)
    }
}

class FinanceCapturePolicyTest {

    private val settings = com.idupi.app.domain.model.FinanceSettings(enabled = true)

    @Test
    fun `an allowlisted app is captured when the switch is on`() {
        assertTrue(FinanceCapturePolicy.shouldCapture(settings, "cl.bancofalabella.mobile"))
        assertTrue(FinanceCapturePolicy.shouldCapture(settings, "com.mercadopago.wallet"))
    }

    @Test
    fun `the master switch is off by default`() {
        assertFalse(
            FinanceCapturePolicy.shouldCapture(
                com.idupi.app.domain.model.FinanceSettings(),
                "cl.bancofalabella.mobile",
            ),
        )
    }

    @Test
    fun `unknown packages and disabled apps are ignored`() {
        assertFalse(FinanceCapturePolicy.shouldCapture(settings, "com.whatsapp"))
        assertFalse(
            FinanceCapturePolicy.shouldCapture(
                settings.copy(disabledApps = setOf("banco_falabella")),
                "cl.bancofalabella.mobile",
            ),
        )
    }
}
