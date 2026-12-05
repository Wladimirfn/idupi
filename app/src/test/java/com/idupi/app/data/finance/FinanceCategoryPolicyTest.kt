package com.idupi.app.data.finance

import org.junit.Assert.assertEquals
import org.junit.Test

class FinanceCategoryPolicyTest {

    private fun classify(merchant: String, kind: FinanceTransactionKind = FinanceTransactionKind.EXPENSE) =
        FinanceCategoryPolicy.classify(merchant, kind)

    @Test
    fun `supermarkets map to supermarket`() {
        assertEquals(FinanceCategory.SUPERMARKET, classify("Jumbo"))
        assertEquals(FinanceCategory.SUPERMARKET, classify("Líder Express"))
        assertEquals(FinanceCategory.SUPERMARKET, classify("Santa Isabel"))
    }

    @Test
    fun `labels are normalized before matching`() {
        assertEquals(FinanceCategory.SUPERMARKET, classify("  LÍDER  "))
        assertEquals(FinanceCategory.FOOD, classify("McDonald's"))
        assertEquals(FinanceCategory.HEALTH, classify("Cruz Verde"))
    }

    @Test
    fun `AI and software merchants are recognized`() {
        assertEquals(FinanceCategory.AI_SOFTWARE, classify("Anthropic"))
        assertEquals(FinanceCategory.AI_SOFTWARE, classify("OpenAI"))
        assertEquals(FinanceCategory.AI_SOFTWARE, classify("Claude.ai"))
        assertEquals(FinanceCategory.AI_SOFTWARE, classify("ChatGPT Plus"))
        assertEquals(FinanceCategory.AI_SOFTWARE, classify("Cursor"))
        assertEquals(FinanceCategory.AI_SOFTWARE, classify("GitHub"))
    }

    @Test
    fun `fast food wins over transport`() {
        assertEquals(FinanceCategory.FOOD, classify("Uber Eats"))
        assertEquals(FinanceCategory.TRANSPORT, classify("Uber"))
        assertEquals(FinanceCategory.TRANSPORT, classify("Cabify"))
    }

    @Test
    fun `subscriptions, health and home are recognized`() {
        assertEquals(FinanceCategory.SUBSCRIPTIONS, classify("Netflix"))
        assertEquals(FinanceCategory.SUBSCRIPTIONS, classify("Spotify"))
        assertEquals(FinanceCategory.HEALTH, classify("Farmacias Ahumada"))
        assertEquals(FinanceCategory.HOME, classify("Enel"))
        assertEquals(FinanceCategory.HOME, classify("Aguas Andinas"))
    }

    @Test
    fun `an unknown merchant is other`() {
        assertEquals(FinanceCategory.OTHER, classify("Tienda Local 42"))
        assertEquals(FinanceCategory.OTHER, classify(""))
    }

    @Test
    fun `the owner override wins over every rule`() {
        val overrides = mapOf("jumbo" to FinanceCategory.FOOD.name)
        assertEquals(
            FinanceCategory.FOOD,
            FinanceCategoryPolicy.classify("Jumbo", FinanceTransactionKind.EXPENSE, overrides),
        )
        assertEquals("jumbo", FinanceCategoryPolicy.normalize("  JUMBO "))
    }

    @Test
    fun `income and transfers do not get expense categories`() {
        assertEquals(
            FinanceCategory.OTHER,
            FinanceCategoryPolicy.classify("Jumbo", FinanceTransactionKind.INCOME),
        )
        assertEquals(
            FinanceCategory.OTHER,
            FinanceCategoryPolicy.classify("Uber", FinanceTransactionKind.TRANSFER_OUT),
        )
    }
}
