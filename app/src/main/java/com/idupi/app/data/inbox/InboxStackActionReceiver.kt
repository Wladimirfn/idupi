package com.idupi.app.data.inbox

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.idupi.app.data.IduPiClientProvider
import com.idupi.app.domain.model.InboxItemState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Handles the actions of the one-per-conversation inbox notification
 * (notification-flow T2).
 *
 * - "Responder" sends the ready suggestion embedded in the notification
 *   through the captured quick-reply action, closes the whole conversation on
 *   the server (`handled`, exactly like `sendGroupSuggestion`) and removes the
 *   notification. If the reply action is gone, the notification stays for the
 *   owner to answer in the app.
 * - "Resumir ahora" (groups) runs the existing conversation digest route.
 *
 * Intents are explicit PendingIntents targeting this unexported receiver. Logs
 * carry the app id and outcome only, never message text or names.
 */
class InboxStackActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            ACTION_REPLY -> reply(context.applicationContext, intent)
            ACTION_DIGEST -> requestDigest(context.applicationContext, intent)
            else -> Unit
        }
    }

    private fun reply(context: Context, intent: Intent) {
        val conversationKey = intent.getStringExtra(EXTRA_CONVERSATION_KEY).orEmpty()
        val text = intent.getStringExtra(EXTRA_TEXT).orEmpty()
        if (conversationKey.isBlank() || text.isBlank()) return
        val app = intent.getStringExtra(EXTRA_APP).orEmpty()
        val conversation = intent.getStringExtra(EXTRA_CONVERSATION).orEmpty()

        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                IduPiClientProvider.configureFromStorage(context)
                if (!ReplyActionRegistry.send(context, conversationKey, text)) {
                    Log.i(TAG, "stack reply not delivered app=$app")
                    return@launch
                }
                // The message is out: stop reminding and clear the shade entry.
                InboxSession.removeConversation(conversationKey)
                InboxAlertHost.removeConversation(conversationKey)
                InboxConversationClosures.publish(conversationKey)
                InboxNotifier(context).cancelConversation(conversationKey)
                if (app.isNotBlank() && conversation.isNotBlank()) {
                    try {
                        IduPiClientProvider.client.setInboxConversationState(
                            app,
                            conversation,
                            InboxItemState.HANDLED
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        Log.w(TAG, "stack state update failed app=$app")
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "stack reply failed app=$app: ${error.javaClass.simpleName}")
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun requestDigest(context: Context, intent: Intent) {
        val app = intent.getStringExtra(EXTRA_APP).orEmpty()
        val conversation = intent.getStringExtra(EXTRA_CONVERSATION).orEmpty()
        if (app.isBlank() || conversation.isBlank()) return

        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                IduPiClientProvider.configureFromStorage(context)
                IduPiClientProvider.client.requestInboxDigest(app, conversation)
                Log.i(TAG, "digest requested app=$app")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "digest request failed app=$app: ${error.javaClass.simpleName}")
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "InboxStackAction"

        const val ACTION_REPLY = "com.idupi.app.action.INBOX_STACK_REPLY"
        const val ACTION_DIGEST = "com.idupi.app.action.INBOX_STACK_DIGEST"

        const val EXTRA_CONVERSATION_KEY = "com.idupi.app.extra.INBOX_CONVERSATION_KEY"
        const val EXTRA_APP = "com.idupi.app.extra.INBOX_APP"
        const val EXTRA_CONVERSATION = "com.idupi.app.extra.INBOX_CONVERSATION"
        const val EXTRA_TEXT = "com.idupi.app.extra.INBOX_SUGGESTED_REPLY"
    }
}
