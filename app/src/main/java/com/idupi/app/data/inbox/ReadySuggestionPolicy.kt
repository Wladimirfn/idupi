package com.idupi.app.data.inbox

import com.idupi.app.data.phone.bubble.SuggestionEligibility
import com.idupi.app.domain.model.InboxApp
import com.idupi.app.domain.model.InboxItem
import com.idupi.app.domain.model.InboxItemStatus

/**
 * Which item supplies the suggested reply after the owner opens a conversation
 * (follow-up to T9 and T7b).
 *
 * The bubble row, the Alertas card and the self-open path used to read
 * `stackSuggestedReply` from the item at hand. That item can be an older or
 * superseded member while the conversation's newest READY analysis carries the
 * reply, so all three callers ask this one rule instead: the newest READY,
 * non-superseded item of that conversation with an eligible, non-blank stack
 * suggestion. Mail and promotions never arm the bubble.
 */
object ReadySuggestionPolicy {

    fun newest(items: List<InboxItem>, app: String, conversation: String): InboxItem? =
        items.asSequence()
            .filter { it.app == app && it.conversation == conversation }
            .filter { it.status == InboxItemStatus.READY && !it.isSuperseded }
            .filter(::isEligible)
            .maxByOrNull(InboxConversationGroups::newestMillis)

    /** Same eligibility the bubble has always used: reply, not promotion, not mail. */
    fun isEligible(item: InboxItem): Boolean =
        SuggestionEligibility.eligible(
            suggestedReply = item.stackSuggestedReply,
            promotion = item.promotion,
            isMail = isMail(item),
        )

    private fun isMail(item: InboxItem): Boolean =
        (InboxApp.fromId(item.app) ?: InboxApp.fromPackageName(item.packageName))?.isMail == true
}
