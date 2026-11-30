package com.idupi.app.data.inbox

import java.util.Locale

/**
 * Normalizes conversation and sender names parsed from Android notifications so
 * repeated messages from the same person or group always collapse into one
 * stack (e.g. WhatsApp appending "\u200EGroup (3 mensajes)" or LinkedIn setting
 * `conversationTitle = "2 mensajes nuevos"`).
 */
object InboxConversationNormalizer {

    /** Unicode directional/invisible formatting marks prepended by messaging apps. */
    private val BIDI_MARKS = Regex("[\u200E\u200F\u202A-\u202E\u2066-\u2069\uFEFF]")
    private val SPECIAL_SPACES = Regex("[\u00A0\u2007\u202F]")
    private val MULTI_SPACE = Regex("\\s+")

    /**
     * Trailing unread counter appended to a group or chat title once 2+
     * notifications exist, e.g. "(2 mensajes)", "(4 new messages)", "(3 sin leer)".
     * Non-count parentheticals like "(1.2.3)" or "(Oficial)" are untouched.
     */
    private val TRAILING_COUNT = Regex(
        "\\s*\\(\\s*\\d+\\+?\\s+(?:mensajes?(?:\\s+nuevos?)?|messages?(?:\\s+new)?|nuevos?\\s+mensajes?|new\\s+messages?|sin\\s+leer|unread|notificaciones?|notifications?)\\s*\\)\\s*$",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Pure aggregation counter used as a title/conversationTitle by some apps
     * (e.g. LinkedIn's "2 mensajes nuevos"). Never a real conversation name.
     */
    private val AGGREGATION_ONLY = Regex(
        "^\\s*\\d+\\+?\\s+(?:mensajes?(?:\\s+nuevos?)?|messages?(?:\\s+new)?|nuevos?\\s+mensajes?|new\\s+messages?|sin\\s+leer|unread|notificaciones?|notifications?)(?:\\s+(?:de|from|en|in)\\s+.*)?\\s*$",
        RegexOption.IGNORE_CASE,
    )

    fun cleanText(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw
            .replace(BIDI_MARKS, "")
            .replace(SPECIAL_SPACES, " ")
            .replace(MULTI_SPACE, " ")
            .trim()
    }

    fun cleanConversation(raw: String?): String {
        var value = cleanText(raw)
        while (value.isNotEmpty()) {
            val stripped = value.replace(TRAILING_COUNT, "").trim()
            if (stripped == value) break
            value = stripped
        }
        return value
    }

    fun isAggregationTitle(raw: String?): Boolean {
        val cleaned = cleanText(raw)
        return cleaned.isNotEmpty() && AGGREGATION_ONLY.matches(cleaned)
    }

    /** Case-insensitive normalized identity for grouping and closing stacks. */
    fun matchKey(app: String, conversation: String): String {
        val normalizedApp = app.trim().lowercase(Locale.ROOT)
        val normalizedConversation = cleanConversation(conversation)
            .ifEmpty { conversation.trim() }
            .lowercase(Locale.ROOT)
        return "$normalizedApp|$normalizedConversation"
    }

    /** Normalized comparison for an already-composed `app|conversation` key. */
    fun normalizeCompositeKey(conversationKey: String): String {
        val sep = conversationKey.indexOf('|')
        if (sep <= 0) return cleanConversation(conversationKey).lowercase(Locale.ROOT)
        return matchKey(conversationKey.substring(0, sep), conversationKey.substring(sep + 1))
    }
}
