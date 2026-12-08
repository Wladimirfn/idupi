package com.idupi.app.data.finance

import java.text.Normalizer
import java.util.Locale

/**
 * Deterministic merchant → category mapping (finance ledger T1).
 *
 * The rules are ordered: the first category with a matching keyword wins, so
 * "Uber Eats" lands in Comida (checked before Transporte) while "Uber" alone
 * stays in Transporte. An owner override ("siempre clasificar X como …") always
 * wins over the built-in rules.
 */
object FinanceCategoryPolicy {

    fun classify(
        merchant: String,
        kind: FinanceTransactionKind,
        overrides: Map<String, String> = emptyMap(),
    ): FinanceCategory {
        val key = normalize(merchant)
        if (key.isNotEmpty()) {
            overrides[key]
                ?.let { stored -> FinanceCategory.entries.firstOrNull { it.name == stored } }
                ?.let { return it }
        }
        if (kind != FinanceTransactionKind.EXPENSE && kind != FinanceTransactionKind.CARD_PURCHASE) {
            return FinanceCategory.OTHER
        }
        if (key.isEmpty()) return FinanceCategory.OTHER
        return RULES.firstOrNull { (_, patterns) -> patterns.any { it.containsMatchIn(key) } }?.first
            ?: FinanceCategory.OTHER
    }

    /** Key used to persist an owner override for [merchant]. */
    fun normalize(merchant: String): String {
        val decomposed = Normalizer.normalize(merchant, Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("\\p{M}+"), "")
            .replace('\u00A0', ' ')
            .lowercase(Locale.ROOT)
            .trim()
            .replace(Regex("\\s+"), " ")
    }

    private fun term(value: String): Regex =
        Regex("(?<![\\p{L}\\p{N}])${Regex.escape(value)}(?![\\p{L}\\p{N}])")

    private val RULES: List<Pair<FinanceCategory, List<Regex>>> = listOf(
        // Comida before Transporte: "Uber Eats" must not fall into "Uber".
        FinanceCategory.FOOD to listOf(
            "rappi", "pedidosya", "pedidos ya", "uber eats", "mcdonald", "burger king",
            "kfc", "subway", "dominos", "pizza", "sushi", "starbucks", "cafe",
            "restaurant", "restoran", "comida", "panaderia", "heladeria", "taco",
            "juan maestro", "dunkin", "papa johns",
        ).map(::term),
        FinanceCategory.SUPERMARKET to listOf(
            "jumbo", "lider", "santa isabel", "tottus", "unimarc", "acuenta",
            "mayorista", "supermercado", "supermercados", "alvi", "central mayorista",
        ).map(::term),
        FinanceCategory.AI_SOFTWARE to listOf(
            "anthropic", "openai", "claude", "chatgpt", "cursor", "github", "copilot",
            "perplexity", "midjourney", "notion", "figma", "jetbrains", "vercel",
        ).map(::term),
        FinanceCategory.SUBSCRIPTIONS to listOf(
            "netflix", "spotify", "disney", "max", "hbo", "paramount", "prime video",
            "youtube premium", "apple music", "crunchyroll", "deezer",
        ).map(::term),
        FinanceCategory.HEALTH to listOf(
            "cruz verde", "salcobrand", "ahumada", "farmacia", "farmacias", "clinica",
            "hospital", "isapre", "fonasa", "dental", "doctor", "medico",
        ).map(::term),
        FinanceCategory.HOME to listOf(
            "enel", "aguas andinas", "metrogas", "abastible", "vtr", "movistar",
            "entel", "claro", "wom", "gtd", "arriendo", "condominio", "gasto comun",
            "sodimac", "easy", "ikea", "hogar",
        ).map(::term),
        FinanceCategory.TRANSPORT to listOf(
            "uber", "cabify", "didi", "metro", "bip", "red movilidad", "taxi",
            "copec", "shell", "petrobras", "enex", "estacionamiento", "peaje",
        ).map(::term),
    )
}
