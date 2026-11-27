package com.idupi.app.data.inbox

/**
 * Maps the server's `conversationKey` to the key this process registered for a
 * reply action or a content intent (alerts-actions T2).
 *
 * The app keys both registries with [inboxConversationKey]:
 * `"<app>|<conversation>"`. The server stores the same item as separate `app`
 * and `conversation` fields and may expose the key in any of these shapes:
 *
 * - the app's own `"app|conversation"` (exact, or padded with spaces);
 * - the server's digest key `"app\u0000conversation"`;
 * - a bare conversation name when only one live conversation has it;
 * - a notification key (StatusBarNotification `key`), resolved by the caller
 *   through [InboxSession] before falling back here.
 *
 * [resolve] only returns a key that is present in `liveKeys`, so a stale,
 * unknown or ambiguous value can never select the wrong conversation.
 */
object InboxConversationKeys {

    fun resolve(raw: String?, liveKeys: Set<String>): String? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        if (value in liveKeys) return value

        split(value)?.let { (app, conversation) ->
            val candidate = inboxConversationKey(app, conversation)
            if (candidate in liveKeys) return candidate
        }

        // A bare conversation name is only safe when exactly one live key has
        // that suffix; two apps with the same chat name stay ambiguous.
        val matches = liveKeys.filter { key ->
            val separator = key.indexOf('|')
            separator > 0 && key.substring(separator + 1) == value
        }
        return matches.singleOrNull()
    }

    /**
     * Splits a composite server key into `app` and `conversation`. Accepts the
     * app's `"app|conversation"` and the server's `"app\u0000conversation"`.
     * A notification key (several `|` segments) is not a conversation key.
     */
    fun split(raw: String?): Pair<String, String>? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        val separator = when {
            '\u0000' in value -> '\u0000'
            value.count { it == '|' } == 1 -> '|'
            else -> return null
        }
        val parts = value.split(separator, limit = 2)
        if (parts.size != 2) return null
        val app = parts[0].trim()
        val conversation = parts[1].trim()
        if (app.isEmpty() || conversation.isEmpty()) return null
        return app to conversation
    }
}
