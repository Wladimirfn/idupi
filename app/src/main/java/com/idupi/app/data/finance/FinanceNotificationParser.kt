package com.idupi.app.data.finance

import com.idupi.app.data.inbox.InboxPromotionPolicy
import com.idupi.app.data.inbox.PromotionProbe
import java.text.Normalizer
import java.util.Locale

/**
 * Pure finance-notification parser (finance ledger T1).
 *
 * A notification is a transaction only when the package belongs to
 * [FinanceAppRegistry], the text is not a promotion, it carries a CLP amount and
 * one recognizable transaction phrase. Everything else is ignored, so a bank's
 * marketing push never becomes a movement.
 *
 * Wording is deliberately generic (verb + amount + merchant) instead of
 * pretending to know each bank's exact template: banks change copy often, and a
 * false positive in a ledger is worse than a missed line the owner can add by
 * hand.
 *
 * Privacy: this object only returns values; it never logs text, amounts,
 * merchants or card digits.
 */
object FinanceNotificationParser {

    fun parse(notification: FinanceNotification): ParsedFinanceTransaction? {
        val app = FinanceAppRegistry.appFor(notification.packageName) ?: return null
        val raw = listOf(notification.title, notification.text)
            .filter { it.isNotBlank() }
            .joinToString("\n")
        if (raw.isBlank()) return null

        val folded = FinanceText.fold(raw)
        if ((isPromotion(notification, app) || matches(OFFER_SIGNALS, folded)) &&
            !hasCompletedSignal(folded)
        ) {
            return null
        }

        val amount = FinanceAmountParser.parse(raw) ?: return null
        val kind = kindOf(folded) ?: return null
        val merchant = FinanceMerchantExtractor.extract(notification.text, kind)
        val cardLast4 = FinanceCardExtractor.extract(raw)

        return ParsedFinanceTransaction(
            kind = kind,
            amountClp = amount,
            merchant = merchant,
            cardLast4 = cardLast4,
            postedAtMillis = notification.postedAtMillis,
            packageName = notification.packageName,
            sourceLabel = app.label,
        )
    }

    /**
     * Reuses the inbox promotion detector: the bank is a business sender, so
     * an offer, a discount or a "cotiza tu crédito" push is recognized before it
     * can look like a charge.
     */
    private fun isPromotion(notification: FinanceNotification, app: FinanceApp): Boolean =
        InboxPromotionPolicy.isPromotion(
            PromotionProbe(
                text = listOf(notification.title, notification.text)
                    .filter { it.isNotBlank() }
                    .joinToString(" "),
                sender = app.label,
                conversation = notification.title,
                app = notification.packageName,
                packageName = notification.packageName,
            ),
        )

    /**
     * Phrases that only appear once a movement already happened. A promotion
     * that happens to contain one of these is still a real charge; everything
     * else flagged as a promotion is dropped.
     */
    private fun hasCompletedSignal(folded: String): Boolean =
        COMPLETED_SIGNALS.any { it.containsMatchIn(folded) }

    private fun kindOf(folded: String): FinanceTransactionKind? = when {
        matches(TRANSFER_OUT_SIGNALS, folded) -> FinanceTransactionKind.TRANSFER_OUT
        matches(SALARY_SIGNALS, folded) -> FinanceTransactionKind.INCOME
        matches(TRANSFER_IN_SIGNALS, folded) -> FinanceTransactionKind.TRANSFER_IN
        FinanceCardExtractor.extract(folded).isNotEmpty() && matches(PURCHASE_SIGNALS, folded) ->
            FinanceTransactionKind.CARD_PURCHASE
        matches(CARD_SIGNALS, folded) -> FinanceTransactionKind.CARD_PURCHASE
        matches(INCOME_SIGNALS, folded) -> FinanceTransactionKind.INCOME
        matches(EXPENSE_SIGNALS, folded) -> FinanceTransactionKind.EXPENSE
        else -> null
    }

    private fun matches(patterns: List<Regex>, folded: String): Boolean =
        patterns.any { it.containsMatchIn(folded) }

    private fun term(value: String): Regex =
        Regex("(?<![\\p{L}\\p{N}])${Regex.escape(value)}(?![\\p{L}\\p{N}])")

    // Outgoing transfers are checked first so a "transferencia realizada a X"
    // never reads as an incoming "transferencia de X".
    private val TRANSFER_OUT_SIGNALS = listOf(
        "transferiste", "transferencia realizada", "transferencia enviada",
        "enviaste", "giro", "giro realizado",
    ).map(::term)

    private val SALARY_SIGNALS = listOf(
        "sueldo", "remuneracion", "pago de sueldo", "abono de sueldo",
        "deposito de sueldo", "deposito de remuneracion", "haber",
    ).map(::term)

    private val TRANSFER_IN_SIGNALS = listOf(
        "transferencia recibida", "recibiste una transferencia", "recibiste",
        "te transfirio", "te transfirieron", "te depositaron",
        "deposito recibido", "deposito detectado", "se deposito",
        "abono por transferencia", "transferencia de",
    ).map(::term)

    private val PURCHASE_SIGNALS = listOf(
        "compra", "compra realizada", "compraste", "pagaste", "pago", "cargo",
        "consumo", "cancelaste",
    ).map(::term)

    private val CARD_SIGNALS = listOf(
        "compra con tarjeta", "compra internacional", "compra en cuotas",
        "consumo con tarjeta", "cargo en tu tarjeta", "compra con tu tarjeta",
    ).map(::term)

    private val INCOME_SIGNALS = listOf(
        "se abono", "abono de", "abono por", "deposito de", "deposito por",
        "ingreso por", "te pagaron", "recibiste un pago",
    ).map(::term)

    private val EXPENSE_SIGNALS = listOf(
        "compra", "compra realizada", "compraste", "pagaste", "pago de",
        "pago en", "pago por", "cargo de", "cargo por", "consumo en",
        "consumo de", "consumo por", "cancelaste",
    ).map(::term)

    private val COMPLETED_SIGNALS = listOf(
        "pagaste", "se abono", "se deposito", "recibiste", "transferiste",
        "transferencia recibida", "transferencia realizada",
        "transferencia enviada", "te transfirio", "te depositaron",
        "compra realizada", "compra con tarjeta", "consumo con tarjeta",
        "cargo en tu cuenta", "enviaste",
    ).map(::term)

    /**
     * Loyalty/marketing phrasing the inbox detector may not flag on its own
     * ("compra con tu tarjeta y gana puntos"): still an offer, never a movement.
     */
    private val OFFER_SIGNALS = listOf(
        "gana", "ganate", "obten", "recibe hasta", "en puntos", "puntos",
        "millas", "cashback", "bonificacion", "premio",
    ).map(::term)
}

/**
 * CLP amount parsing (finance ledger T1).
 *
 * Accepts the shapes Chilean bank notifications actually use: `$1.234.567`,
 * `CLP 12.990`, `$ 5.000`, `$12.990` and `12.990 CLP`. Chilean pesos have no
 * cents in practice, so a decimal part is truncated instead of rounded.
 */
object FinanceAmountParser {

    private val CURRENCY_AMOUNT = Regex(
        """(?:CLP|\$)\s*([0-9][0-9.,]*)""",
        RegexOption.IGNORE_CASE,
    )

    private val AMOUNT_CURRENCY = Regex(
        """([0-9]{1,3}(?:[.,][0-9]{3})+)\s*(?:CLP|pesos)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** The first sane amount in [raw], or null when there is none. */
    fun parse(raw: String): Long? {
        for (match in CURRENCY_AMOUNT.findAll(raw)) {
            parseToken(match.groupValues[1])?.let { return it }
        }
        for (match in AMOUNT_CURRENCY.findAll(raw)) {
            parseToken(match.groupValues[1])?.let { return it }
        }
        return null
    }

    /**
     * Parses one numeric token: `.` or `,` groups of three are thousands,
     * a final separator with one or two digits is a decimal part. Values
     * outside 1..999.999.999 are rejected as notification noise.
     */
    internal fun parseToken(token: String): Long? {
        val cleaned = token.trim().trimEnd('.', ',').replace(" ", "")
        if (cleaned.isEmpty() || cleaned.any { !it.isDigit() && it != '.' && it != ',' }) return null
        val lastDot = cleaned.lastIndexOf('.')
        val lastComma = cleaned.lastIndexOf(',')
        val normalized = when {
            lastDot >= 0 && lastComma >= 0 -> {
                val decimal = if (lastDot > lastComma) '.' else ','
                val thousands = if (decimal == '.') ',' else '.'
                cleaned.substringBeforeLast(decimal)
                    .replace(thousands.toString(), "")
                    .replace(decimal.toString(), "")
            }
            lastDot >= 0 -> integerPart(cleaned, '.')
            lastComma >= 0 -> integerPart(cleaned, ',')
            else -> cleaned
        }
        return normalized.toLongOrNull()?.takeIf { it in 1..MAX_CLP }
    }

    private fun integerPart(value: String, separator: Char): String {
        val parts = value.split(separator)
        // 1.234.567 is grouping; 12990,50 is a decimal part.
        return if (parts.size > 2 || parts.last().length == 3) {
            parts.joinToString("")
        } else {
            parts.first()
        }
    }

    private const val MAX_CLP = 999_999_999L
}

/** Merchant/counterparty extraction, conservative on purpose. */
internal object FinanceMerchantExtractor {

    fun extract(text: String, kind: FinanceTransactionKind): String {
        if (text.isBlank()) return ""
        val patterns = when (kind) {
            FinanceTransactionKind.TRANSFER_IN -> TRANSFER_IN_PATTERNS
            FinanceTransactionKind.TRANSFER_OUT -> TRANSFER_OUT_PATTERNS
            FinanceTransactionKind.INCOME -> emptyList()
            else -> PURCHASE_PATTERNS
        }
        for (pattern in patterns) {
            for (match in pattern.findAll(text)) {
                val raw = match.groupValues.getOrNull(1) ?: continue
                val cleaned = clean(raw)
                if (cleaned.isNotEmpty()) return cleaned
            }
        }
        return ""
    }

    private fun clean(raw: String): String {
        // Pad so a marker at the end of the capture ("Líder por") still matches
        // its surrounding spaces.
        var value = " ${raw.trim()} "
        for (marker in CUT_MARKERS) {
            val index = value.indexOf(marker, ignoreCase = true)
            if (index > 0) value = value.substring(0, index)
        }
        value = value.trim().trim(':', '-', ' ', '.', ',')
        if (value.length < 2) return ""
        if (value.any { it.isDigit() }) return ""
        if (value.lowercase(Locale.ROOT) in NOT_MERCHANTS) return ""
        return value.take(MAX_MERCHANT_LENGTH).trim()
    }

    private val PURCHASE_PATTERNS = listOf(
        Regex("""(?:comercio|establecimiento)\s*:?\s*([^\n,.;$]{2,48})""", RegexOption.IGNORE_CASE),
        // "en Jumbo", "en Uber": the capital letter avoids English "in"/"on"
        // and lowercase filler; the clean step still drops account words.
        Regex("""\ben\s+([A-ZÁÉÍÓÚÑ][^\n,.;$]{2,48})"""),
        Regex(
            """\b(?:compra(?:\s+realizada)?|compra\s+con\s+tarjeta|pagaste|pago|consumo)\s+(?:en|a)\s+([^\n,.;$]{2,48})""",
            RegexOption.IGNORE_CASE,
        ),
        Regex(
            """\b(?:compra(?:\s+realizada)?|pagaste|pago|consumo)[^\n$]{0,32}?\b(?:en|a)\s+([^\n,.;$]{2,48})""",
            RegexOption.IGNORE_CASE,
        ),
    )

    private val TRANSFER_IN_PATTERNS = listOf(
        Regex(
            """(?:transferencia\s+(?:recibida\s+)?de|recibiste\s+(?:una\s+transferencia\s+)?de|te\s+transfirio)\s+([^\n,.;$]{2,48})""",
            RegexOption.IGNORE_CASE,
        ),
        Regex("""\bde\s+([A-ZÁÉÍÓÚÑ][^\n,.;$]{2,48})"""),
    )

    private val TRANSFER_OUT_PATTERNS = listOf(
        Regex(
            """(?:transferiste|transferencia\s+realizada|transferencia\s+enviada|enviaste)[^\n]{0,32}?\ba\s+([^\n,.;$]{2,48})""",
            RegexOption.IGNORE_CASE,
        ),
    )

    private val CUT_MARKERS = listOf(
        " con ", " usando ", " por ", " tarjeta", " t/c", " cuenta", " y ", ",", ".", ";",
    )

    private val NOT_MERCHANTS = setOf(
        "tu tarjeta", "tu cuenta", "la tarjeta", "el comercio", "tu sueldo",
        "cuenta", "cuentarut", "cuenta corriente", "mi cuenta", "tarjeta",
        "tu", "la", "el",
    )

    private const val MAX_MERCHANT_LENGTH = 48
}

/** Last-four card digits; the full number is never kept. */
internal object FinanceCardExtractor {

    private val PATTERNS = listOf(
        Regex(
            """(?:terminada|terminado|ending)\s+en\s+(?:la\s+)?(?:tarjeta\s+)?(\d{4,19})""",
            RegexOption.IGNORE_CASE,
        ),
        Regex("""\*{2,}\s*(\d{4,19})\b"""),
        Regex(
            """(?:tarjeta|t/c|tc)\s*(?:n[°ºro.]*\s*)?\*{0,4}\s*(\d{4,19})\b""",
            RegexOption.IGNORE_CASE,
        ),
    )

    fun extract(text: String): String {
        if (text.isBlank()) return ""
        for (pattern in PATTERNS) {
            val digits = pattern.find(text)?.groupValues?.getOrNull(1) ?: continue
            if (digits.length >= 4) return digits.takeLast(4)
        }
        return ""
    }
}

/**
 * Lowercase, accent-free text so "Depósito" matches "deposito" regardless of
 * how a bank capitalizes its notification.
 */
internal object FinanceText {
    fun fold(raw: String): String {
        val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("\\p{M}+"), "")
            .replace('\u00A0', ' ')
            .lowercase(Locale.ROOT)
            .trim()
    }
}
