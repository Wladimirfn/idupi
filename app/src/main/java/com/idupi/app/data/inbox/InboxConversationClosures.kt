package com.idupi.app.data.inbox

import com.idupi.app.domain.model.InboxItem
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Process-wide "this conversation was handled" signal (notification-flow T8).
 *
 * Abrir/Responder from any surface closes the whole stack. Alertas and the
 * bubble each own their state, so the surface that performed the action
 * publishes the `app|conversation` key and both remove it immediately instead
 * of waiting for the next poll. The replay window covers a surface created a
 * moment after the action.
 */
object InboxConversationClosures {

    private val _events = MutableSharedFlow<String>(
        replay = 32,
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    val events: SharedFlow<String> = _events.asSharedFlow()

    fun publish(conversationKey: String) {
        if (conversationKey.isNotBlank()) _events.tryEmit(conversationKey)
    }
}

/** Pure rules for closing a whole conversation stack. */
object InboxClosePolicy {

    fun conversationKey(item: InboxItem): String =
        inboxConversationKey(item.app, item.conversation)

    fun itemsToClose(items: List<InboxItem>, conversationKey: String): List<InboxItem> {
        val target = InboxConversationNormalizer.normalizeCompositeKey(conversationKey)
        return items.filter {
            it.state == com.idupi.app.domain.model.InboxItemState.OPEN &&
                InboxConversationNormalizer.matchKey(it.app, it.conversation) == target
        }
    }

    fun remaining(items: List<InboxItem>, conversationKey: String): List<InboxItem> {
        val target = InboxConversationNormalizer.normalizeCompositeKey(conversationKey)
        return items.filterNot {
            InboxConversationNormalizer.matchKey(it.app, it.conversation) == target
        }
    }
}
