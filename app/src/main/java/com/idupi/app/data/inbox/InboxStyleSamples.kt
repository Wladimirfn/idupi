package com.idupi.app.data.inbox

import android.content.Context
import com.idupi.app.data.IduPiClientProvider
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Owner style samples (notification-flow T10): the lines the owner writes are
 * posted to the PC so suggested replies can match their voice per conversation.
 *
 * Sending is best effort and never blocks the caller: a lost sample only makes
 * the style less precise. The text is never logged.
 */
object InboxStyleSamples {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Fire-and-forget sample, e.g. a reply or a composed message. */
    fun record(
        context: Context,
        app: String,
        conversation: String,
        text: String,
        source: String,
    ) {
        val body = text.trim()
        if (app.isBlank() || conversation.isBlank() || body.isEmpty()) return
        val appContext = context.applicationContext
        scope.launch {
            runCatching {
                sendNow(
                    context = appContext,
                    app = app,
                    conversation = conversation,
                    text = body,
                    sentAt = Instant.now().toString(),
                    source = source,
                )
            }
        }
    }

    /** A message sent through IDUPI (quick reply, agent reply, auto-reply). */
    fun recordReply(context: Context, conversationKey: String, text: String) {
        val (app, conversation) = InboxConversationKeys.split(conversationKey) ?: return
        record(context, app, conversation, text, SOURCE_REPLY)
    }

    /** Suspend form used by the capture path when it already has the text. */
    suspend fun sendNow(
        context: Context,
        app: String,
        conversation: String,
        text: String,
        sentAt: String,
        source: String,
    ): Boolean = runCatching {
        if (app.isBlank() || conversation.isBlank() || text.isBlank()) return@runCatching false
        IduPiClientProvider.configureFromStorage(context)
        IduPiClientProvider.client.postInboxStyleSample(
            app = app,
            conversation = conversation,
            text = text,
            sentAt = sentAt,
            source = source,
        )
        true
    }.getOrDefault(false)

    const val SOURCE_NOTIFICATION = "notification"
    const val SOURCE_COMPOSE = "compose"
    const val SOURCE_REPLY = "reply"
}
