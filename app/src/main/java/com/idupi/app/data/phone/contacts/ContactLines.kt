package com.idupi.app.data.phone.contacts

import java.util.Locale

/**
 * The exact `contacts` result lines (agent direct actions T3):
 * `name<TAB>score<TAB>sources<TAB>phone(0|1)`.
 *
 * Pure so the contract format is pinned by a JVM test; the executor only
 * feeds it the scored matches.
 */
object ContactLines {

    fun render(matches: List<ContactMatch>): String = matches.joinToString("\n") { match ->
        val sources = listOf(ContactMatcher.SOURCE_CONTACTS, ContactMatcher.SOURCE_CHATS)
            .filter { it in match.sources }
            .joinToString(",")
        val score = String.format(Locale.ROOT, "%.2f", match.score)
        "${match.name}\t$score\t$sources\t${if (match.hasPhone) 1 else 0}"
    }
}
